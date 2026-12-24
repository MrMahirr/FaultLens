#!/usr/bin/env bash
# Server side of the FaultLens deployment. Installed as /opt/faultlens/bin/faultlens-deploy and forced
# as the only command of the GitHub key (deploy/server/README.md):
#   restrict,command="/opt/faultlens/bin/faultlens-deploy" ssh-ed25519 AAAA... faultlens-deploy
#
# Requests (SSH_ORIGINAL_COMMAND, or the arguments when run by hand):
#   deploy X.Y.Z   run release vX.Y.Z, a tag on origin/master
#   status         recorded version and container health
#
# lock -> validate -> check out the tag -> pull -> pg_dump -> up -> health -> previous version on failure.
# The output ends up in the public GitHub Actions log: no `set -x`, no .env values, no container logs.
# docker compose quotes pieces of .env in its warnings and errors, so its output stays on the server.
set -euo pipefail
umask 077
export LC_ALL=C GIT_TERMINAL_PROMPT=0

ROOT=/opt/faultlens
PROJECT=faultlens
NETWORK=hashmark-network
IMAGE_PREFIX=ghcr.io/mrmahirr/faultlens
REPO="$ROOT/repo"
ENV_FILE="$ROOT/.env"
STATE="$ROOT/current-version"
BACKUPS="$ROOT/backups"
LOGS="$ROOT/logs"
SERVICES=(postgres redis kafka backend frontend db-backup)
KEEP_DUMPS=20
KEEP_LOGS=100
STEP_TIMEOUT=900     # one docker compose command
HEALTH_TIMEOUT=420   # backend and frontend after "up"

die() { echo "ERROR: $*" >&2; exit 1; }

SEMVER='(0|[1-9][0-9]{0,4})\.(0|[1-9][0-9]{0,4})\.(0|[1-9][0-9]{0,4})'

# The whole request has to match, so nothing is split, globbed or echoed back.
request=${SSH_ORIGINAL_COMMAND:-$*}
if [[ $request == status ]]; then
  action=status
elif [[ $request =~ ^deploy\ ($SEMVER)$ ]]; then
  action=deploy
  VERSION=${BASH_REMATCH[1]}
else
  die "unknown request (allowed: 'deploy X.Y.Z', 'status')"
fi

current_version() {
  local v=""
  [[ -f $STATE ]] && read -r v <"$STATE"
  [[ $v =~ ^$SEMVER$ ]] && echo "$v"
  return 0
}

container_of() {
  docker ps -aq --filter "label=com.docker.compose.project=$PROJECT" \
    --filter "label=com.docker.compose.service=faultlens-$1" \
    --filter "label=com.docker.compose.oneoff=False" | head -n 1
}

# "running/healthy <image>", or "missing"
state_of() {
  local id
  id=$(container_of "$1")
  [[ -n $id ]] || { echo missing; return 0; }
  docker inspect -f '{{.State.Status}}{{if .State.Health}}/{{.State.Health.Status}}{{end}} {{.Config.Image}}' "$id"
}

print_status() {
  local v name
  v=$(current_version)
  echo "version: ${v:-none}"
  for name in "${SERVICES[@]}"; do
    echo "faultlens-$name: $(state_of "$name")"
  done
}

if [[ $action == status ]]; then
  print_status
  exit 0
fi

app_healthy() {
  local name
  for name in backend frontend; do
    [[ $(state_of "$name") == "running/healthy $IMAGE_PREFIX-$name:$1" ]] || return 1
  done
}

all_healthy() {
  local name
  app_healthy "$1" || return 1
  for name in postgres redis kafka db-backup; do
    [[ $(state_of "$name") == running/healthy\ * ]] || return 1
  done
}

wait_healthy() {
  local deadline=$((SECONDS + HEALTH_TIMEOUT))
  while ((SECONDS < deadline)); do
    app_healthy "$1" && return 0
    sleep 5
  done
  return 1
}

# Every compose call goes through here; nothing of its output reaches the client.
compose() {
  local version=$1
  shift
  FAULTLENS_VERSION=$version timeout "$STEP_TIMEOUT" docker compose -p "$PROJECT" \
    --env-file "$ENV_FILE" -f "$REPO/deploy/server/docker-compose.yml" "$@" >>"$COMPOSE_LOG" 2>&1
}

# umask 022: the containers read the two mounted scripts as another user.
checkout() {
  (umask 022 && git -C "$REPO" checkout -q --detach "$1") &&
    chmod a+r "$REPO/deploy/postgres/01-app-role.sh" "$REPO/deploy/backup/pg-backup.sh"
}

start() {
  compose "$1" up -d --remove-orphans &&
    # A changed pg-backup.sh does not recreate the container by itself.
    compose "$1" up -d --no-deps --force-recreate faultlens-db-backup &&
    wait_healthy "$1"
}

keep_newest() { # directory pattern count
  find "$1" -maxdepth 1 -type f -name "$2" | sort -r | tail -n +$(($3 + 1)) | xargs -r -d '\n' rm -f --
}

# Only version tags of the two FaultLens images; nothing global is pruned.
remove_old_images() {
  local name tag
  for name in backend frontend; do
    while read -r tag; do
      [[ $tag =~ ^$SEMVER$ && $tag != "$1" && $tag != "$2" ]] || continue
      docker image rm "$IMAGE_PREFIX-$name:$tag" >/dev/null 2>&1 || true
    done < <(docker images --format '{{.Tag}}' "$IMAGE_PREFIX-$name")
  done
}

# Kept on the server only: the Actions log of a public repository is public.
save_container_logs() {
  local name id
  for name in "${SERVICES[@]}"; do
    id=$(container_of "$name")
    [[ -n $id ]] || continue
    docker logs --tail 200 "$id" 2>&1 | grep -viE 'password|secret|token' >"$LOGS/$STAMP-$VERSION-$name.log" || true
  done
  echo "container logs saved on the server: $LOGS/$STAMP-$VERSION-*.log"
}

mkdir -p "$BACKUPS" "$LOGS"
STAMP=$(date -u +%Y%m%dT%H%M%SZ)
COMPOSE_LOG="$LOGS/$STAMP-$VERSION-compose.log"
# A dropped SSH connection must not kill a half-done deployment.
trap '' HUP PIPE
exec > >(tee -p -a "$LOGS/$STAMP-$VERSION.log") 2>&1

exec 9>"$ROOT/deploy.lock"
flock -w 1800 9 || die "another deployment has been running for 30 minutes"
echo "== $(date -u +%FT%TZ) deploy $VERSION"

[[ -f $ENV_FILE ]] || die "$ENV_FILE is missing"
docker network inspect "$NETWORK" >/dev/null 2>&1 || die "docker network $NETWORK is missing"
[[ -z $(git -C "$REPO" status --porcelain) ]] || die "$REPO has local changes"
timeout 120 git -C "$REPO" fetch -q --prune origin \
  '+refs/heads/master:refs/remotes/origin/master' '+refs/tags/*:refs/tags/*' || die "git fetch failed"
commit=$(git -C "$REPO" rev-parse -q --verify "refs/tags/v$VERSION^{commit}") || die "tag v$VERSION does not exist"
git -C "$REPO" merge-base --is-ancestor "$commit" refs/remotes/origin/master || die "tag v$VERSION is not on origin/master"
git -C "$REPO" cat-file -e "$commit:deploy/server/docker-compose.yml" 2>/dev/null ||
  die "v$VERSION predates the server deployment files"

previous=$(current_version)
if [[ $previous == "$VERSION" ]] && all_healthy "$VERSION"; then
  echo "$VERSION is already running and healthy"
  exit 0
fi

previous_ref=$(git -C "$REPO" rev-parse HEAD)
abort() {
  checkout "$previous_ref" || true
  die "$1; the running containers were not changed"
}

checkout "$commit" || abort "could not check out v$VERSION"
# A warning counts too: an unquoted "$" in .env only warns and silently changes the value.
config_log="$LOGS/$STAMP-$VERSION-config.log"
if ! COMPOSE_LOG=$config_log compose "$VERSION" config -q || [[ -s $config_log ]]; then
  abort "invalid configuration in $ENV_FILE, details on the server: $config_log"
fi
rm -f "$config_log"

# Everything is downloaded before anything changes. The release images are always pulled (a re-run
# release may have rebuilt them); the infrastructure tags are shared with other projects of this
# host, so they are only fetched when missing.
echo "pulling images; docker compose output on the server: $COMPOSE_LOG"
compose "$VERSION" pull -q faultlens-backend faultlens-frontend || abort "could not pull the images of $VERSION"
compose "$VERSION" pull -q --policy missing || abort "could not pull the infrastructure images"

dump=""
volume=$(docker volume ls -q --filter "label=com.docker.compose.project=$PROJECT" \
  --filter "label=com.docker.compose.volume=postgres18_data")
if [[ -z $volume ]]; then
  echo "first installation: no database to dump"
else
  db=$(container_of postgres)
  if [[ -z $db ]]; then
    compose "$VERSION" up -d faultlens-postgres || abort "could not start the database for the dump"
    db=$(container_of postgres)
  else
    docker start "$db" >/dev/null || abort "could not start the database for the dump"
  fi
  for _ in {1..60}; do
    docker exec "$db" pg_isready -q -h 127.0.0.1 -U faultlens && break
    sleep 2
  done
  dump="$BACKUPS/pre-$STAMP-$VERSION.dump"
  # A dump that pg_restore cannot list is not a backup.
  if ! { docker exec "$db" pg_dump -U faultlens -d faultlens -Fc >"$dump.partial" &&
    docker exec -i "$db" pg_restore --list <"$dump.partial" >/dev/null; }; then
    rm -f "$dump.partial"
    abort "pg_dump failed"
  fi
  mv "$dump.partial" "$dump"
  keep_newest "$BACKUPS" 'pre-*.dump' "$KEEP_DUMPS"
  echo "database dump: $dump"
fi
keep_newest "$LOGS" '*.log' "$KEEP_LOGS"

echo "starting $VERSION"
if start "$VERSION"; then
  printf '%s\n' "$VERSION" >"$STATE.tmp"
  mv -f "$STATE.tmp" "$STATE"
  remove_old_images "$VERSION" "$previous"
  print_status
  echo "== deployed $VERSION"
  exit 0
fi

echo "== $VERSION did not become healthy"
print_status
save_container_logs

if [[ -z $previous ]]; then
  # Nothing to return to: do not leave a crash loop on a shared host. Volumes are kept.
  compose "$VERSION" stop || true
  die "first installation of $VERSION failed; its containers are stopped"
fi
[[ $previous != "$VERSION" ]] || die "$VERSION is unhealthy; there is no other version to return to"

echo "== returning to $previous"
if checkout "refs/tags/v$previous" && start "$previous"; then
  die "deployment of $VERSION failed; $previous is running again"
fi
die "deployment of $VERSION failed AND $previous is not healthy: manual action needed${dump:+ (dump: $dump)}"
