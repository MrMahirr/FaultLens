#!/usr/bin/env bash
# One-time server setup, run by an administrator from a directory that also holds
# faultlens-deploy.sh and nginx-faultlens.conf (deploy/server/README.md):
#   sudo bash setup.sh
# Repeatable: what exists is kept. The nginx of the host is reloaded, never restarted, and its
# configuration is restored if anything goes wrong after it was written.
# The variables below can be overridden to try the script elsewhere.
set -euo pipefail
umask 077

ROOT=${FAULTLENS_ROOT:-/opt/faultlens}
DEPLOY_USER=${DEPLOY_USER:-deploy}
STAGED_ENV=${STAGED_ENV:-/home/deploy/faultlens-setup/.env}
REPO_URL=${REPO_URL:-https://github.com/MrMahirr/FaultLens.git}
NGINX_CONF=${NGINX_CONF:-/opt/hashmark/nginx/nginx.conf}
NGINX_CONTAINER=${NGINX_CONTAINER:-hashmark_nginx}
LETSENCRYPT=${LETSENCRYPT:-/etc/letsencrypt}
CLOUDFLARE_INI=${CLOUDFLARE_INI:-/root/.cloudflare.ini}
CERTBOT=${CERTBOT:-certbot}
HTTPS_PORT=${HTTPS_PORT:-443}
DOMAIN=faultlens.yunusemremahir.com.tr
SOURCE=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)

die() { echo "setup: ERROR: $*" >&2; exit 1; }
step() { echo "== $*"; }

work=""
tester=""
backup=""
unverified=0   # 1: the live nginx.conf was written and is not confirmed yet

cleanup() {
  set +e # also after a dropped terminal: the restore must run to its end
  if ((unverified)); then
    echo "setup: restoring $NGINX_CONF from $backup" >&2
    if cat "$backup" >"$NGINX_CONF" && docker exec "$NGINX_CONTAINER" nginx -t &&
      docker exec "$NGINX_CONTAINER" nginx -s reload; then
      echo "setup: the previous nginx configuration is active again" >&2
    else
      echo "setup: RESTORE FAILED: check $NGINX_CONF against $backup before nginx restarts" >&2
    fi
  fi
  [[ -z $tester ]] || docker rm -f "$tester" >/dev/null 2>&1 || true
  [[ -z $work ]] || rm -rf -- "$work"
}
trap cleanup EXIT
trap 'exit 1' HUP INT TERM

nginx_exec() { docker exec "$NGINX_CONTAINER" "$@"; }
as_deploy() { sudo -u "$DEPLOY_USER" -H -- "$@"; }

# HTTP status of https://<host>/ answered on this machine; 000: no answer.
status_of() {
  curl -sk -o /dev/null -m 10 -w '%{http_code}' --resolve "$1:$HTTPS_PORT:127.0.0.1" "https://$1:$HTTPS_PORT/" || true
}

# True when the FaultLens server block answers (only it sends this header, also on 502).
faultlens_answers() {
  curl -skI -m 10 --resolve "$DOMAIN:$HTTPS_PORT:127.0.0.1" "https://$DOMAIN:$HTTPS_PORT/" |
    grep -i '^cross-origin-opener-policy:' >/dev/null
}

# ---- checks, before anything changes -------------------------------------------------------------
[[ $EUID -eq 0 ]] || die "run it with sudo: sudo bash setup.sh"
for tool in docker git python3 curl sudo; do
  command -v "$tool" >/dev/null || die "$tool is not installed"
done
group=$(id -gn "$DEPLOY_USER" 2>/dev/null) || die "user $DEPLOY_USER does not exist"
for file in faultlens-deploy.sh nginx-faultlens.conf; do
  [[ -f $SOURCE/$file ]] || die "$SOURCE/$file is missing: copy it next to setup.sh"
done
[[ -f $ROOT/.env || -f $STAGED_ENV ]] || die "no .env: put the filled .env.example at $STAGED_ENV"
[[ -f $NGINX_CONF ]] || die "$NGINX_CONF does not exist"
[[ $(docker inspect -f '{{.State.Running}}' "$NGINX_CONTAINER" 2>/dev/null) == true ]] ||
  die "the container $NGINX_CONTAINER is not running"
mounted=$(docker inspect -f '{{range .Mounts}}{{if eq .Destination "/etc/nginx/nginx.conf"}}{{.Source}}{{end}}{{end}}' "$NGINX_CONTAINER")
[[ $mounted == "$NGINX_CONF" ]] || die "$NGINX_CONTAINER does not mount $NGINX_CONF as its nginx.conf"
# A file replaced by mv or an editor after the container started is not the one the container reads.
[[ $(nginx_exec stat -c %i /etc/nginx/nginx.conf) == "$(stat -c %i "$NGINX_CONF")" ]] ||
  die "$NGINX_CONTAINER still sees an older nginx.conf (the file was replaced, not rewritten); fix that first"
nginx_exec nginx -t >/dev/null 2>&1 || die "the current nginx configuration already fails 'nginx -t'"

# ---- files ---------------------------------------------------------------------------------------
step "directories in $ROOT"
install -d -o "$DEPLOY_USER" -g "$group" -m 755 "$ROOT" "$ROOT/bin"

step "$ROOT/.env"
if [[ -f $ROOT/.env ]]; then
  echo "exists, kept"
  [[ ! -f $STAGED_ENV ]] || echo "note: $STAGED_ENV was not used; it holds secrets, delete it"
else
  install -o "$DEPLOY_USER" -g "$group" -m 600 "$STAGED_ENV" "$ROOT/.env"
  rm -f -- "$STAGED_ENV"
  echo "moved from $STAGED_ENV"
fi

step "$ROOT/repo"
if [[ -d $ROOT/repo/.git ]]; then
  echo "exists, kept"
else
  [[ ! -e $ROOT/repo ]] || die "$ROOT/repo exists but is not a git clone"
  # umask 022: the containers read files of the clone as other users.
  (cd "$ROOT" && umask 022 && as_deploy git clone -q "$REPO_URL" "$ROOT/repo") || die "git clone failed"
  echo "cloned"
fi

step "$ROOT/bin/faultlens-deploy"
install -o "$DEPLOY_USER" -g "$group" -m 0755 "$SOURCE/faultlens-deploy.sh" "$ROOT/bin/faultlens-deploy"

# ---- certificate: nginx refuses the block without it ---------------------------------------------
step "certificate of $DOMAIN"
have_certificate() { [[ -s $LETSENCRYPT/live/$DOMAIN/fullchain.pem && -s $LETSENCRYPT/live/$DOMAIN/privkey.pem ]]; }
if have_certificate; then
  echo "exists, kept"
else
  command -v "$CERTBOT" >/dev/null || die "$CERTBOT is not installed"
  [[ -f $CLOUDFLARE_INI ]] || die "$CLOUDFLARE_INI is missing"
  "$CERTBOT" certonly --dns-cloudflare --dns-cloudflare-credentials "$CLOUDFLARE_INI" \
    -d "$DOMAIN" --non-interactive || die "certbot failed; nginx was not changed"
  have_certificate || die "certbot succeeded but $LETSENCRYPT/live/$DOMAIN has no certificate; nginx was not changed"
fi

# ---- nginx ---------------------------------------------------------------------------------------
step "nginx"
# The sites that must answer the same before and after: every plain host name of the configuration.
hosts=${CHECK_HOSTS:-$(sed 's/#.*//' "$NGINX_CONF" |
  { grep -oE '(^|[;{[:space:]])server_name[[:space:]][^;]*' || true; } |
  sed 's/.*server_name//' | tr -s ' \t' '\n' |
  { grep -E '^[A-Za-z0-9-]+(\.[A-Za-z0-9-]+)*\.[A-Za-z]{2,}$' || true; } |
  { grep -vxF "$DOMAIN" || true; } | sort -u)}
[[ -n $hosts ]] || die "no server_name found in $NGINX_CONF: set CHECK_HOSTS to the sites to check"
for project in hashmark trivexa; do
  grep -qi "$project" <<<"$hosts" || echo "warning: no '$project' host to check in $NGINX_CONF; check that site by hand"
done
declare -A before
for host in $hosts; do
  before[$host]=$(status_of "$host")
  [[ ${before[$host]} != 000 ]] || die "https://$host does not answer even before any change"
done

work=$(mktemp -d)
if grep -q '^# BEGIN FaultLens' "$NGINX_CONF"; then
  grep -q '^# END FaultLens' "$NGINX_CONF" || die "$NGINX_CONF has the BEGIN but not the END marker of FaultLens"
  if sed -n '/^# BEGIN FaultLens/,/^# END FaultLens/p' "$NGINX_CONF" | cmp -s - "$SOURCE/nginx-faultlens.conf"; then
    echo "blocks already present"
  else
    echo "note: the FaultLens blocks in $NGINX_CONF differ from nginx-faultlens.conf; left as they are"
  fi
  nginx_exec nginx -s reload || die "nginx did not take the reload signal"
else
  ! sed 's/#.*//' "$NGINX_CONF" | grep -F "$DOMAIN" >/dev/null ||
    die "$NGINX_CONF already mentions $DOMAIN without the FaultLens markers; remove that by hand"
  # Insert before the closing brace of http {}, which need not be the last one of the file.
  python3 -I - "$NGINX_CONF" "$SOURCE/nginx-faultlens.conf" >"$work/nginx.conf" <<'PY' || die "could not edit a copy of $NGINX_CONF"
import re
import sys

read = lambda path: open(path, encoding="utf-8", errors="surrogateescape", newline="").read()
conf, block = read(sys.argv[1]), read(sys.argv[2])
token = re.compile(r'''"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'|\#[^\n]*|[{};]|\s+'''
                   r'''|(?:\$\{\w+\}|\\.|[^\s{};"'#\\])(?:\$\{\w+\}|\\.|[^\s{};\\])*''')
depth, previous, in_http, ends = 0, None, False, []
for match in token.finditer(conf):
    text = match.group()
    if text.isspace() or text.startswith("#"):
        continue
    if text == "{":
        in_http = in_http or (depth == 0 and previous == "http")
        depth += 1
    elif text == "}":
        depth -= 1
        if depth == 0 and in_http:
            ends.append(match.start())
            in_http = False
    previous = text
if depth != 0 or len(ends) != 1:
    sys.exit("no single http {} block found")
head, tail = conf[:ends[0]], conf[ends[0]:]
sys.stdout.reconfigure(encoding="utf-8", errors="surrogateescape", newline="")
sys.stdout.write(head + ("" if head.endswith("\n") else "\n") + block + tail)
PY

  # Test the candidate as the live nginx would see it: same image, mounts and networks.
  args=(create --entrypoint nginx -v "$work/nginx.conf:/etc/nginx/nginx.conf:ro")
  while IFS= read -r mount; do
    [[ -z $mount ]] || args+=(-v "$mount:ro")
  done < <(docker inspect -f '{{range .Mounts}}{{if and .Source (ne .Destination "/etc/nginx/nginx.conf")}}{{println (printf "%s:%s" .Source .Destination)}}{{end}}{{end}}' "$NGINX_CONTAINER")
  while IFS= read -r extra; do
    [[ -z $extra ]] || args+=(--add-host "$extra")
  done < <(docker inspect -f '{{range .HostConfig.ExtraHosts}}{{println .}}{{end}}' "$NGINX_CONTAINER")
  mapfile -t networks < <(docker inspect -f '{{range $name, $_ := .NetworkSettings.Networks}}{{println $name}}{{end}}' "$NGINX_CONTAINER" | sed '/^$/d')
  image=$(docker inspect -f '{{.Image}}' "$NGINX_CONTAINER")
  tester=$(docker "${args[@]}" --network "${networks[0]}" "$image" -t) || die "could not create the test container"
  for network in "${networks[@]:1}"; do
    docker network connect "$network" "$tester" || die "could not connect the test container to $network"
  done
  docker start -a "$tester" || die "the new configuration fails 'nginx -t'; $NGINX_CONF was not changed"

  backup="$NGINX_CONF.bak-faultlens-$(date +%Y%m%d-%H%M%S)"
  cp -p -- "$NGINX_CONF" "$backup"
  echo "backup: $backup"
  unverified=1
  # Rewritten in place: a new file (mv, sed -i) would not reach the single-file mount.
  cat "$work/nginx.conf" >"$NGINX_CONF"
  nginx_exec nginx -t || die "'nginx -t' fails on the written file"
  nginx_exec nginx -s reload || die "nginx did not take the reload signal"
fi

# A reload is asynchronous, and a first good answer can come from an old worker or before a rate limit
# bites: two passes in a row have to be good.
declare -A now
passes=0
for _ in {1..10}; do
  sleep 2
  ok=1
  faultlens_answers || ok=0
  for host in $hosts; do
    now[$host]=$(status_of "$host")
    [[ ${now[$host]} == "${before[$host]}" ]] || ok=0
  done
  if ((ok)); then passes=$((passes + 1)); else passes=0; fi
  ((passes < 2)) || break
done
for host in $hosts; do
  echo "https://$host: ${before[$host]} before, ${now[$host]} now"
done
((passes >= 2)) || die "after the reload a site answers differently or the FaultLens block does not answer"
unverified=0

step "done"
echo "https://$DOMAIN answers 502 until the first deployment: $ROOT/bin/faultlens-deploy deploy X.Y.Z"
