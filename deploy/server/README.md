# FaultLens on the shared server

`https://faultlens.yunusemremahir.com.tr` serves UI, API (`/api/v1`), WebSocket (`/ws`) and OTLP
(`/v1/logs`) from one origin, through Cloudflare and the nginx of the Hashmark project
(`hashmark_nginx`), which owns ports 80/443. The server only pulls images from GHCR.

| File | On the server |
|---|---|
| `docker-compose.yml` | used from `/opt/faultlens/repo` at the deployed tag |
| `.env.example` | filled in, ends up as `/opt/faultlens/.env` |
| `faultlens-deploy.sh` | installed as `/opt/faultlens/bin/faultlens-deploy` |
| `nginx-faultlens.conf` | inserted into `/opt/hashmark/nginx/nginx.conf` |
| `setup.sh` | run once, as `sudo bash setup.sh` |

A release on `master` runs `release.yml`: tag `vX.Y.Z`, images, then `deploy.yml`, which sends
`deploy X.Y.Z` over SSH. The script validates the tag, pulls, dumps the database, starts, and returns
to the previous version if backend or frontend do not become healthy.

`v1.0.0` and `v1.1.0` cannot be deployed: their tags have no `deploy/server/` and their UI was built
for `localhost`. **Do steps 1-4 before merging these files to `master`**, so that the first release
after the merge deploys by itself. The merge needs a `feat:` or `fix:` commit, otherwise nothing is
released.

On the server, `/opt` belongs to root and `deploy` is in the docker group and has `sudo` with a
password. Only `setup.sh`, `certbot` and editing `nginx.conf` need `sudo`.

## 1. GitHub

In this order:

1. Settings > Environments > `production`: limit the deployment branches to `master`. Add secrets
   only after that, or a workflow of any branch could read them.
2. Settings > Secrets and variables > Actions > **Variables** (repository, baked into the UI image):
   - `NEXT_PUBLIC_API_URL` = `https://faultlens.yunusemremahir.com.tr/api/v1`
   - `NEXT_PUBLIC_WS_URL` = `wss://faultlens.yunusemremahir.com.tr/ws`
3. The packages `faultlens-backend` and `faultlens-frontend` must be public.

## 2. DNS

Cloudflare: an `A` record `faultlens` to the server, proxied; SSL/TLS mode "Full (strict)". No `AAAA`
record: the containers would not see Cloudflare's address for IPv6 connections.

## 3. SSH key

On your machine:

```bash
ssh-keygen -t ed25519 -N '' -C faultlens-deploy -f faultlens-deploy
```

Append the public key to `~deploy/.ssh/authorized_keys` as one line:

```
restrict,command="/opt/faultlens/bin/faultlens-deploy" ssh-ed25519 AAAA... faultlens-deploy
```

Secrets of the `production` environment:

- `PROD_SSH_KEY`: the content of the private key file `faultlens-deploy`.
- `PROD_HOST`: `deploy@<server address>`. The address of the server, not the proxied domain.
- `PROD_KNOWN_HOSTS`: output of `ssh-keyscan -t ed25519 <server address>`; compare its fingerprint
  with `ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub` on the server.

Keep the private key file until the check in step 4.

## 4. Server

Copy the files with your own access (the deploy key can only deploy):

```bash
cd deploy/server
ssh deploy@<server> 'install -d -m 700 faultlens-setup'
scp setup.sh faultlens-deploy.sh nginx-faultlens.conf deploy@<server>:faultlens-setup/
scp .env.example deploy@<server>:faultlens-setup/.env
```

On the server, as `deploy`:

```bash
cd ~/faultlens-setup
chmod 600 .env
nano .env                  # the required values, see the comments
sudo bash setup.sh         # asks for the password of deploy
```

`setup.sh` can be run again; it keeps what exists and stops at the first problem. It

- creates `/opt/faultlens`, moves `.env` there and clones the repository,
- installs the deploy script,
- obtains the certificate if it is missing,
- inserts the nginx blocks: tests a copy first, keeps a backup, rewrites the file in place, reloads
  `hashmark_nginx` (never restarts it), checks that the other sites answer as before and restores the
  backup if anything fails.

Then check the key and remove the private key file, on your machine:

```bash
ssh -i faultlens-deploy -o IdentitiesOnly=yes deploy@<server> status
rm faultlens-deploy faultlens-deploy.pub
```

`status` answers `version: none` before the first deployment, and the site answers 502.

`TRUSTED_PROXIES` defaults to `172.18.0.0/16`; compare with
`docker network inspect hashmark-network`. `172.30.0.0/24` must be unused. Every container on
`hashmark-network` can reach backend and frontend directly and is trusted for `X-Forwarded-For`.

The installed deploy script is a copy: it does not change itself during a deployment. Install it
again after `faultlens-deploy.sh` changes
(`install -m 755 faultlens-deploy.sh /opt/faultlens/bin/faultlens-deploy`). Do not edit files in the
clone; the script refuses a dirty one.

## Certificate

`setup.sh` runs this, the way the server issues its other certificates (certbot with the
`dns-cloudflare` plugin):

```bash
sudo certbot certonly --dns-cloudflare --dns-cloudflare-credentials /root/.cloudflare.ini \
  -d faultlens.yunusemremahir.com.tr
```

`certbot.timer` renews it, and the existing deploy hook `reload-hashmark-nginx.sh` reloads nginx. No
hook of its own is needed.

## Changing the nginx blocks

`setup.sh` inserts the blocks once and does not update them. `/opt/hashmark/nginx/nginx.conf` is
`root:root 644` and mounted as a single file: `mv`, `sed -i` and editors that replace the file leave
the container with the old one, so write it with `tee`. Copying the Hashmark repository's
`nginx.conf` over it removes the FaultLens blocks (run `setup.sh` again then). Cloudflare's address
ranges are written into the blocks; update them from https://www.cloudflare.com/ips/ when they change.

Edit a copy, test it in the container, then write it; the backup goes back if the test fails:

```bash
cd /opt/hashmark/nginx
backup=nginx.conf.bak-faultlens-$(date +%Y%m%d-%H%M%S)
sudo cp -p nginx.conf "$backup"
cp nginx.conf /tmp/nginx.conf.new
nano /tmp/nginx.conf.new          # between "# BEGIN FaultLens" and "# END FaultLens"
docker cp /tmp/nginx.conf.new hashmark_nginx:/etc/nginx/nginx.candidate.conf
if docker exec hashmark_nginx nginx -t -c /etc/nginx/nginx.candidate.conf; then
  sudo tee nginx.conf < /tmp/nginx.conf.new > /dev/null
  if docker exec hashmark_nginx nginx -t; then
    docker exec hashmark_nginx nginx -s reload
  else
    sudo tee nginx.conf < "$backup" > /dev/null
    echo "restored $backup"
  fi
fi
docker exec hashmark_nginx rm /etc/nginx/nginx.candidate.conf
```

## Start over after a failed first installation

The database volume keeps the passwords of the first attempt: changing `DB_PASS` or `DB_OWNER_PASS`
in `.env` afterwards makes the next deployment fail to log in.

> **This deletes all FaultLens data: database, sessions, queued lines and the daily backups.** Only
> for an installation that never succeeded (`status` answers `version: none` and no data is wanted).

```bash
cd /opt/faultlens
FAULTLENS_VERSION=0.0.0 docker compose --env-file .env -f repo/deploy/server/docker-compose.yml down -v
```

Then correct `.env` and deploy again.

## Operate

```bash
/opt/faultlens/bin/faultlens-deploy status
/opt/faultlens/bin/faultlens-deploy deploy X.Y.Z
```

- Logs of deployments, of docker compose and of failed containers: `/opt/faultlens/logs/`. The
  Actions log only gets the script's own messages.
- Other compose commands need the version:

  ```bash
  cd /opt/faultlens
  export FAULTLENS_VERSION=$(cat current-version)
  docker compose --env-file .env -f repo/deploy/server/docker-compose.yml logs -f faultlens-backend
  ```

- Changed `.env`: run the same command with `up -d` instead of `logs -f ...`.
- After recreating Redis or Kafka by hand, restart the backend too (`... restart faultlens-backend`).
- Docker log sources do not work here: there is deliberately no access to the Docker socket.
- Never `docker compose down -v` on a working installation (it deletes the database) and no
  `docker system prune` on this host.

## Rollback

Automatic when a deployment does not become healthy. By hand: Actions > **Deploy** > Run workflow
with the older version, or `faultlens-deploy deploy X.Y.Z` on the server. The database schema is not
rolled back. If the older version does not work with the newer schema, restore the dump taken before
that deployment (below) and then deploy the older version. If only the deployment failed (not the images), "Run workflow" with the same version
repeats it; if the images failed, re-run the failed jobs of the Release run.

## Restore

Dumps: before every deployment in `/opt/faultlens/backups/` (last 20), daily in the volume
`faultlens_backups` (14 days; `... exec faultlens-db-backup ls /backups`). Copy both off the server,
and keep `.env` (the encryption key) somewhere else too.

This replaces the whole database. In `/opt/faultlens`, with `FAULTLENS_VERSION` set as above:

```bash
dc() { docker compose --env-file .env -f repo/deploy/server/docker-compose.yml "$@"; }
dc stop faultlens-frontend faultlens-backend faultlens-db-backup
dc exec -T faultlens-postgres dropdb -U faultlens faultlens
dc exec -T faultlens-postgres createdb -U faultlens faultlens
dc exec -T faultlens-postgres pg_restore -U faultlens -d faultlens --exit-on-error < backups/<file>.dump
/opt/faultlens/bin/faultlens-deploy deploy X.Y.Z   # the version that fits the dump
```

The role `faultlens_app` stays in the server across this; do not use `--no-privileges`
(deploy/APP_ROLE.md). For a daily dump, copy it out first:
`dc cp faultlens-db-backup:/backups/<file>.dump backups/`.
