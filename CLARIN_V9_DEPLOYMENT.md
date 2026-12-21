# CLARIN-DSpace v9: deploy with Docker

How to run a v9 instance on a server, and how to move a CLARIN-DSpace 7.6.7 instance to it
([step 5](#5-upgrade-from-clarin-dspace-767)).

The v7 guide in the UFAL wiki ([Installation](https://github.com/ufal/clarin-dspace/wiki/NewInstallation))
does not work for v9. The v9 compose files in `dspace-angular/docker/` use fixed container names and ports, so
they allow only one instance per host. They ignore `INSTANCE`, `DSPACE_HOST`, `DSPACE_SSL`, `REST_URL`, `UI_URL`,
`JAVA_OPTS` and `DSPACE_*_IMAGE` from the v7 `.env`, and they do not mount `local.cfg` or `config.prod.yml`.
This guide keeps those files and adds a small overlay per instance.

## Before you start

- Docker with Compose 2.24.4 or newer. The overlay uses `!override` and `!reset` (check with
  `docker compose version`).
- A checkout of `dspace-angular` on the branch or release tag of the images. Only its `docker/` folder is used.
- One folder per instance, for example `/opt/dspace-envs/5`, with the files below.
- RAM per instance: backend 4 GB + Solr 4 GB (both tunable below) + the UI runs one Node process per
  CPU core. Plan for about 10 GB plus the UI.
- The image tag must exist for `dspace`, `dspace-solr` and `dspace-angular` of the same `DOCKER_OWNER`. A push to
  the v9 branch builds a tag with the name of the branch: `dtq-dev-93` for `dataquest`, `clarin-v9` for `ufal`.
  The old `customer-*` and `dspace-7_x` tags are v7 Tomcat images and will not start on v9.

## 1. Instance files

### `.env`

```sh
# CLARIN images. Without these two lines Compose takes the images of plain DSpace.
DOCKER_OWNER=dataquest
DSPACE_VER=dtq-dev-93

# Containers get this suffix: dspace5, dspacedb5, dspacesolr5, dspace-angular5
INSTANCE=5
COMPOSE_PROJECT_NAME=dspace-5
INSTANCE_DIR=/opt/dspace-envs/5

# Host ports for nginx. Unique per instance.
DSPACE_FE_PORT=4005
DSPACE_DOCKER_REST_PORT=8085
# Bind host ports to this interface. 127.0.0.1 when nginx is on the same machine;
# set the reachable IP when the proxy is on another host, and add the IPv4 address of that proxy
# to proxies__P__trusted__P__ipranges below. Without it DSpace ignores its X-Forwarded-* headers and login fails.
HOST_IP=127.0.0.1
# Docker network 172.25.0.0/16. Unique per instance.
DSPACE_SUBNET=172.25

DSPACE_NAME=My Repository
TIMEZONE=Europe/Prague
SOLR_HEAP=2g

# Public URLs (what the browser uses)
REST_URL=https://repo.example.org/server
UI_URL=https://repo.example.org
DSPACE_REST_SSL=true
DSPACE_REST_HOST=repo.example.org
DSPACE_REST_PORT=443
DSPACE_REST_NAMESPACE=/server
# The UI renders on the server only for requests whose Host matches this URL. Get it wrong and
# crawlers and link previews get an empty page while browsers still look fine.
DSPACE_UI_BASEURL=https://repo.example.org
```

### `docker-compose-rest.yml` (backend, database, Solr)

```yaml
networks:
  dspacenet:
    ipam:
      config: !override
        - subnet: ${DSPACE_SUBNET}.0.0/16
services:
  dspace:
    container_name: dspace${INSTANCE}
    restart: unless-stopped
    environment:
      TZ: ${TIMEZONE}
      dspace__P__name: ${DSPACE_NAME}
      dspace__P__server__P__url: ${REST_URL}
      dspace__P__ui__P__url: ${UI_URL}
      proxies__P__trusted__P__ipranges: ${DSPACE_SUBNET}.0
      # the v9 entrypoint is plain `java -jar`, it ignores JAVA_OPTS
      JAVA_TOOL_OPTIONS: -Xmx4g
    ports: !override
      - published: ${DSPACE_DOCKER_REST_PORT}
        target: 8080
        host_ip: ${HOST_IP}
    volumes:
      - ${INSTANCE_DIR}/local.cfg:/dspace/config/local.cfg
  dspacedb:
    container_name: dspacedb${INSTANCE}
    restart: unless-stopped
    environment:
      TZ: ${TIMEZONE}
    ports: !reset []
  dspacesolr:
    container_name: dspacesolr${INSTANCE}
    restart: unless-stopped
    ports: !reset []
```

The database and Solr are not published to the host. Reach the database with
`docker exec -it dspacedb5 psql -U dspace dspace`.

### `docker-compose.yml` (UI)

```yaml
services:
  dspace-angular:
    container_name: dspace-angular${INSTANCE}
    restart: unless-stopped
    # our production image is the plain tag, there is no -dist tag
    image: docker.io/${DOCKER_OWNER}/dspace-angular:${DSPACE_VER}
    ports: !override
      - published: ${DSPACE_FE_PORT}
        target: 4000
        host_ip: ${HOST_IP}
    volumes:
      - ${INSTANCE_DIR}/config.prod.yml:/app/config/config.prod.yml
```

`config.prod.yml` holds your UI settings, for example the languages. Create the file before the first start, it can
be empty.

The UI starts one Node process per CPU core, without a memory limit. To limit it, save this as
`${INSTANCE_DIR}/dspace-ui.json` and mount it at `/app/dspace-ui.json`:

```json
{
  "apps": [
    {
      "name": "dspace-ui",
      "cwd": "/app",
      "script": "dist/server/main.js",
      "instances": 4,
      "exec_mode": "cluster",
      "node_args": "--max_old_space_size=1344",
      "max_memory_restart": "2G"
    }
  ]
}
```

### `local.cfg`

Mounted as `/dspace/config/local.cfg`. Create it before the first start, otherwise Docker creates a
folder with that name. The defaults in `dspace.cfg` and `clarin-dspace.cfg` are placeholders or point
at dataquest, so set at least these per instance.

The environment of the container wins over `local.cfg`. Compose always sets `dspace.name`, `dspace.server.url`,
`dspace.ui.url`, `proxies.trusted.ipranges`, `matomo.tracker.url` and the S3 settings below, so change these in `.env`
or in the overlay.

```
# This instance
dspace.shortname = My Repository

# Mail. Without a working server, registration, password reset, request-a-copy and
# subscription-send all fail silently.
mail.server = smtp.example.org
mail.server.port = 25
mail.from.address = noreply@example.org
mail.admin = admin@example.org
# default is dspace.admin.dev@dataquest.sk
lr.help.mail = admin@example.org

# Handles. The default prefix 123456789 is fake: those handles never resolve and are hard to
# take back once cited. Use your registered prefix.
handle.prefix = YOUR_PREFIX
handle.canonical.prefix = https://hdl.handle.net/
lr.pid.community.configurations = community=*, prefix=YOUR_PREFIX, type=local, canonical_prefix=https://hdl.handle.net/, subprefix=2

# Matomo is on by default and points at a dummy host. Turn it off or set real values.
matomo.track.enabled = false

# Assetstore on local disk only. clarin-dspace.cfg turns sync on, which assumes an S3 mirror;
# without one, every new file is recorded as stored twice while only one copy exists.
sync.storage.service.enabled = false
```

Without a Shibboleth SP in front of this instance, also turn Shibboleth login off (see
[Shibboleth](#6-shibboleth)):

```
plugin.sequence.org.dspace.authenticate.AuthenticationMethod = org.dspace.authenticate.PasswordAuthentication
```

For S3 (store `1` in `bitstore.xml`) add to `.env`. S3 is off by default, and the same settings in `local.cfg` have no
effect:

```sh
S3_ENABLED=true
S3_STORAGE=1
S3_BUCKET=my-bucket
S3_SUBFOLDER=assetstore
S3_RELATIVE_PATH=true
S3_ACCESS=...
S3_SECRET=...
S3_REGION_NAME=us-east-1
S3_ENDPOINT=https://s3.example.org
```

With sync on, every file still lands in the local `assetstore` volume too. Set
`sync.storage.service.enabled = false` for S3 only. Note: when `endpoint` is set, path-style access is
forced on and cannot be turned off, so a provider that needs virtual-host style will not work.

## 2. Start

```sh
git clone -b dtq-dev-93 https://github.com/dataquest-dev/dspace-angular
cd dspace-angular
I=/opt/dspace-envs/5
DC="docker compose --env-file $I/.env -f docker/docker-compose-dist.yml -f docker/docker-compose-rest.yml -f $I/docker-compose-rest.yml -f $I/docker-compose.yml"
$DC pull
$DC up -d --no-build
```

Keep the file order. The repo's `docker/docker-compose-rest.yml` defines the network in most detail, so
it comes after `docker-compose-dist.yml`. `docker-compose-dist.yml` runs the production UI; the repo's
`docker/docker-compose.yml` is the dev one and is not used here.

The first start creates the database schema. The backend answers after a minute or two:

```sh
curl -s -o /dev/null -w "%{http_code}\n" http://127.0.0.1:8085/server/api
```

Create the first administrator. It asks for the password:

```sh
docker exec -it dspace5 /dspace/bin/dspace create-administrator -e admin@example.org -f Admin -l User -c en
```

To update a v9 instance to newer images, migrate the database first. The compose files run plain `database migrate`,
which skips a new migration when its version is lower than the last one in the database:

```sh
$DC pull
$DC stop dspace
$DC run --rm --no-deps --entrypoint /bin/bash dspace -c "/dspace/bin/dspace database migrate ignored"
$DC up -d --no-build
```

## 3. Nginx

The v7 wiki block does not work here. It uses `listen 80`, sets no `Host` header (which turns off
server-side rendering), has no upload limit and does not forward the scheme. Use a full block:

```nginx
limit_req_zone $binary_remote_addr zone=registrations:1m rate=5r/m;

server {
    listen 443 ssl;
    server_name repo.example.org;

    ssl_certificate     /etc/ssl/repo.example.org.crt;
    ssl_certificate_key /etc/ssl/repo.example.org.key;

    # clarin-dspace.cfg allows uploads up to 4 GB; the nginx default is 1 MB.
    client_max_body_size 4g;

    location / {
        # SSR renders only when Host matches DSPACE_UI_BASEURL, so pass the real host.
        proxy_set_header Host $host;
        proxy_set_header X-Real-IP $remote_addr;
        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
        proxy_set_header X-Forwarded-Proto $scheme;
        proxy_pass http://127.0.0.1:4005;
    }

    location /server/ {
        proxy_set_header Host $host;
        proxy_set_header X-Real-IP $remote_addr;
        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
        proxy_set_header X-Forwarded-Proto $scheme;
        proxy_request_buffering off;
        proxy_pass http://127.0.0.1:8085;
    }

    # Registration and password reset send an e-mail for each request.
    location = /server/api/eperson/registrations {
        limit_req zone=registrations burst=5 nodelay;
        limit_req_status 429;
        proxy_set_header Host $host;
        proxy_set_header X-Real-IP $remote_addr;
        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
        proxy_set_header X-Forwarded-Proto $scheme;
        proxy_pass http://127.0.0.1:8085;
    }

    # CMDI metadata for machines (see v7 wiki for the detail)
    if ($arg_format ~* "cmdi") {
        rewrite ^/handle/(.*)$ /server/cmdi/oai-metadata?metadataPrefix=cmdi&handle=$1? last;
    }
    if ($http_accept = "application/x-cmdi+xml") {
        rewrite ^/handle/(.*)$ /server/cmdi/oai-metadata?metadataPrefix=cmdi&handle=$1? last;
    }
}
```

Replace `4005` / `8085` with this instance's `DSPACE_FE_PORT` / `DSPACE_DOCKER_REST_PORT`. Without
`X-Forwarded-Proto` the backend thinks it is on http behind your TLS, which breaks the secure CSRF
cookie and, with a namespace, CORS.

Check SSR is on (must print `SSR on`):

```sh
code=$(curl -sS -o /tmp/ssr.html -w '%{http_code}' https://repo.example.org/) && [ "$code" = 200 ] && grep -q 'ng-server-context="ssr"' /tmp/ssr.html && echo 'SSR on'
```

## 4. Cron

The same jobs as v7, only the container name differs:

```
# /etc/cron.d/dspace-5
MAILTO=root
RUN="docker exec dspace5 /dspace/bin/dspace"
0 23 * * * root $RUN oai import
20 0 * * * root $RUN index-discovery
1 3 * * * root $RUN subscription-send -f D
2 3 * * 0 root $RUN subscription-send -f W
3 3 1 * * root $RUN subscription-send -f M
0 4 1 * * root $RUN cleanup -v
30 0 * * * root $RUN health-report -e admin@example.org
```

## 5. Upgrade from CLARIN-DSpace 7.6.7

v9 runs as a new instance next to the old one. It has its own project name, so it gets its own volumes. The steps
below only read the v7 volumes, so the way back stays open. Upgrade an older v7 to 7.6.7 first.

Try it on a copy of the data first. Write down how long each step takes, then you know the length of the downtime.

### Prepare, v7 still runs

Create the files of step 1. Use an `INSTANCE`, ports and a subnet that v7 does not use. Keep the public URLs. The values
come from the v7 files:

| v7 | v9 |
|---|---|
| `DSPACE_HOST`, `DSPACE_SSL` | `DSPACE_REST_HOST`, `DSPACE_REST_SSL` |
| `REST_URL`, `UI_URL`, `DSPACE_REST_PORT`, `SOLR_HEAP` | the same names |
| `DSPACE_REST_NAMESPACE`, `DSPACE_UI_NAMESPACE` | the same names, see [Namespace](#namespace-serve-under-a-subpath) for the rest |
| `JAVA_OPTS` | `JAVA_TOOL_OPTIONS` in the overlay |
| `DSPACE_REST_IMAGE`, `DSPACE_UI_IMAGE`, `DSPACE_SOLR_IMAGE` | `DOCKER_OWNER` and `DSPACE_VER` |
| `S3_*` | the same names, only `S3_PATH_STYLE_ACCESS` is gone |
| `docker/local.cfg`, `docker/config.prod.yml` | copy them to `INSTANCE_DIR` and compare them with step 1 |

Two handles must not differ only in case, a migration adds a unique index for that. Run this on the v7 database
first. If it returns rows, remove one handle of each pair, otherwise the migration stops:

```sql
SELECT upper(handle), count(*) FROM handle GROUP BY 1 HAVING count(*) > 1;
```

### Copy the data, downtime starts

v7 uses PostgreSQL 13 and v9 uses PostgreSQL 15. A new version cannot open the old data folder, so the database goes
through a dump. Run this from the `dspace-angular` folder with `DC` set as in step 2:

```sh
OLD=7                 # INSTANCE of v7
OLD_PROJECT=dspace-7  # first part of its volume names, see `docker volume ls`
NEW=dspace-5          # COMPOSE_PROJECT_NAME of v9
IMAGE=docker.io/dataquest/dspace:dtq-dev-93  # the server image from .env

# copy_volume <from> <to> <uid of the owner> [folder]. Stops when the source is empty.
copy_volume() {
  docker run --rm --user root -v "$1:/from:ro" -v "$2:/to" --entrypoint /bin/bash $IMAGE -c \
    "[ -n \"\$(ls -A /from/$4)\" ] && mkdir -p /to/$4 && cp -a /from/$4/. /to/$4/ && chown -R $3:$3 /to/$4"
}
(
set -e
docker stop dspace-angular$OLD dspace$OLD dspacesolr$OLD
docker exec dspacedb$OLD pg_dump -U dspace dspace > dump.sql

$DC pull
$DC up --no-start --no-build
copy_volume ${OLD_PROJECT}_assetstore ${NEW}_assetstore 1100
copy_volume ${OLD_PROJECT}_handle_server ${NEW}_handle_server 1100
copy_volume ${OLD_PROJECT}_solr_data ${NEW}_solr_data 8983 statistics
copy_volume ${OLD_PROJECT}_solr_data ${NEW}_solr_data 8983 authority

$DC start dspacedb
until docker exec dspacedb5 pg_isready -q -h 127.0.0.1 -U dspace; do sleep 2; done
docker exec -i dspacedb5 psql -q -v ON_ERROR_STOP=1 -U dspace dspace < dump.sql
$DC run --rm --no-deps --entrypoint /bin/bash dspace -c "/dspace/bin/dspace database migrate ignored"
)
```
The server runs as user `dspace` with uid 1100 and Solr with uid 8983, so the copies must belong to them. If v7 keeps
the assetstore in a folder of the host, use the full path of that folder instead of the volume name.

Do not run `database repair`: the dump lists some migrations under the versions
of CLARIN-DSpace 7.6 and DSpace renames them when the migration starts.

### Start v9

```sh
$DC up -d --no-build
docker exec dspace5 /dspace/bin/dspace index-discovery -b
docker exec dspace5 /dspace/bin/dspace oai import -c
```

The search index and the OAI index are built again, so they are not copied. The administrators come from v7.

### Check, then switch nginx

Both databases still run, so compare them. Run this in `dspacedb7` and in `dspacedb5`:

```sh
docker exec dspacedb5 psql -U dspace -At -c "SELECT (SELECT count(*) FROM item WHERE in_archive), (SELECT count(*) FROM bitstream WHERE NOT deleted), (SELECT count(*) FROM eperson), (SELECT count(*) FROM handle)"
```

The number of visits must be the same in both versions of Solr. Start `dspacesolr7` again for that:

```sh
docker exec dspacesolr5 curl -s "http://localhost:8983/solr/statistics/select?q=*:*&rows=0"
```

Log in, open an item with files, download one and look at its statistics. Then change nginx to the new ports (step 3)
and move the cron jobs (step 4).

### If Solr 9 cannot open the statistics

Solr 9 opens an index that Solr 8 created. If an older Solr created it, the log of `dspacesolr5` shows
`IndexFormatTooOldException`. Then move the records through files. Start `dspacesolr7` and `dspace7` again, but not
the v7 UI, and export them:

```sh
docker exec dspace7 /dspace/bin/dspace solr-export-statistics -d /tmp/statistics
docker cp dspace7:/tmp/statistics ./statistics
```

Remove the copied core, start Solr with an empty one and import the files:

```sh
$DC stop dspacesolr
docker run --rm --user root -v ${NEW}_solr_data:/to --entrypoint /bin/bash $IMAGE -c "rm -r /to/statistics"
$DC start dspacesolr
docker cp ./statistics dspace5:/tmp/statistics
docker exec dspace5 /dspace/bin/dspace solr-import-statistics -d /tmp/statistics
```

### Go back to 7.6.7

The v7 volumes did not change, so stop v9, start v7 and point nginx back to the old ports:

```sh
$DC stop
docker start dspacedb7 dspacesolr7 dspace7 dspace-angular7
```

Everything that people added in v9 is lost for v7. Keep the v7 volumes and `dump.sql` until you are sure that you
stay on v9, and never run `down -v`. Never run a command of v9 on the v7 database, not even `database info`: v9 changes
the history of the migrations there.

## 6. Shibboleth

Shibboleth login is **on by default** (`clarin-dspace.cfg` lists `ClarinShibAuthentication`), and it
reads the user from request headers: `eppn`, `mail`, `givenName`, `sn`, `SHIB-SCOPED-AFFILIATION` and
`Shib-Identity-Provider`. With auto-register on, anyone who can send those headers to
`/server/api/authn/shibboleth` logs in as any federated user. The proxy is the only thing that stops a
client from forging them.

- **No SP in front:** turn Shibboleth off in `local.cfg` (shown above). Password login still works.
- **With an SP:** the Shibboleth SP must set those attributes, the proxy must clear any client-supplied
  copy of each header before it reaches the backend, and `/server/api/authn/shibboleth` must be
  reachable only through the SP.

## 7. Handle server

The server container starts the Handle server when `/dspace/handle-server/config.dct` exists. The folder is the volume
`handle_server`. An upgraded instance has the config and the keys from v7 there. For a new prefix create them, send
`sitebndl.zip` to the Handle registry and restart the container:

```sh
docker exec -it dspace5 /dspace/bin/make-handle-config
$DC restart dspace
```

Set `handle.prefix` in `local.cfg` and publish the port. Add to `ports` of the `dspace` service in
`docker-compose-rest.yml`:

```yaml
      - published: 2641
        target: 2641
        protocol: tcp
        host_ip: ${HANDLE_IP:?set HANDLE_IP}
      - published: 2641
        target: 2641
        protocol: udp
        host_ip: ${HANDLE_IP:?set HANDLE_IP}
```

Set `HANDLE_IP` in `.env` to the host IP that the registered Handle endpoint reaches (behind NAT,
the host address the public IP forwards to). A second instance with its own Handle server on the
same host needs its own IP because the registered endpoint uses port 2641. During the upgrade v7 must be stopped
before v9 can use the port. The log is `/dspace/log/handle-server.log`.

## Namespace (serve under a subpath)

To serve the instance under `/repository`, change these in `.env`:

```sh
REST_URL=https://repo.example.org/repository/server
UI_URL=https://repo.example.org/repository
DSPACE_REST_NAMESPACE=/repository/server
DSPACE_UI_NAMESPACE=/repository
DSPACE_UI_BASEURL=https://repo.example.org/repository
SERVER_SERVLET_CONTEXT_PATH=/repository/server
DSPACE_REST_SSRBASEURL=http://dspace:8080/repository/server
```

Add to the `dspace` service environment in `docker-compose-rest.yml`:

```yaml
      dspace__P__server__P__ssr__P__url: http://dspace:8080/repository/server
```

CORS is set from `dspace.ui.url`, which now carries a path, but a browser `Origin` never does. Add to
`local.cfg` the origin without the path:

```
rest.cors.allowed-origins = https://repo.example.org
```

Nginx then proxies `/repository/` and `/repository/server/`, and the health-check URL becomes
`http://127.0.0.1:8085/repository/server/api`.

Crawlers read `robots.txt` only in the root of the domain, and the UI serves it there too:

```nginx
location = /robots.txt {
    proxy_pass http://127.0.0.1:4005;
}
```

The two CMDI rewrites from step 3 become:

```nginx
if ($arg_format ~* "cmdi") {
    rewrite ^/repository/handle/(.*)$ /repository/server/cmdi/oai-metadata?metadataPrefix=cmdi&handle=$1? last;
}
if ($http_accept = "application/x-cmdi+xml") {
    rewrite ^/repository/handle/(.*)$ /repository/server/cmdi/oai-metadata?metadataPrefix=cmdi&handle=$1? last;
}
```

## What changed against v7

- No Tomcat. The backend runs as `java -jar /dspace/webapps/server-boot.jar`, so the Tomcat symlink for
  the namespace is gone; use `SERVER_SERVLET_CONTEXT_PATH`.
- `JAVA_OPTS` has no effect on the backend; set the heap with `JAVA_TOOL_OPTIONS`.
- `s3.upload.by.parts.enabled` and `S3_PATH_STYLE_ACCESS` are gone.
- The OAI response cache is off by default (`oai.cache.enabled`). If you upgrade without Docker, delete the old files in
  `[dspace]/var/oai/requests`.
- The UI image tag has no `-dist` suffix. `docker-compose-dist.yml` without the overlay pulls a tag that
  does not exist.
- The Handle server starts only when its config exists (see above).
- Logs are in `/dspace/log` (volume `dspace_logs`), not under Tomcat. Containers run in UTC unless you
  set `TZ`.
- Data lives in the volumes `dspace-5_pgdata`, `dspace-5_assetstore` and `dspace-5_solr_data`. Back
  them up, and never `down -v`. On large instances put the assetstore on its own disk.
- To change UI config, mount your file at `/app/config/config.prod.yml`.
- Without Docker: Java 17, Node 20 to 24 with npm instead of yarn, Solr 9 (the image uses 9.8),
  PostgreSQL 15. Otherwise follow the
  [DSpace 9 installation docs](https://wiki.lyrasis.org/display/DSDOC9x/Installing+DSpace).
