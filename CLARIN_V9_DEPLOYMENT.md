# CLARIN-DSpace v9: deploy with Docker

How to run a v9 instance on a server, and how to move a CLARIN-DSpace 7.6.7 instance to it
([step 5](#5-upgrade-from-clarin-dspace-767)).

The v7 guide in the UFAL wiki ([Installation](https://github.com/ufal/clarin-dspace/wiki/NewInstallation))
does not work for v9. The v9 files `docker-compose-dist.yml` and `docker-compose-rest.yml` in
`dspace-angular/docker/` use fixed container names and ports, so they allow only one instance per host. They ignore
`INSTANCE`, `DSPACE_HOST`, `DSPACE_SSL`, `REST_URL`, `UI_URL`, `JAVA_OPTS` and `DSPACE_*_IMAGE` from the v7 `.env`,
and they do not mount `local.cfg` or `config.prod.yml`. This guide keeps those files and adds a small overlay per
instance.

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
# First part of the volume names. Unique per instance.
COMPOSE_PROJECT_NAME=dspace-5
INSTANCE_DIR=/opt/dspace-envs/5

# Host ports for nginx. Unique per instance.
DSPACE_FE_PORT=4005
DSPACE_DOCKER_REST_PORT=8085
# Bind host ports to this interface. 127.0.0.1 when nginx is on the same machine;
# set the reachable IP when the proxy is on another host, and add the IPv4 address of that proxy
# to proxies__P__trusted__P__ipranges below, for example ${DSPACE_SUBNET}.0,10.0.0.7
# Without it DSpace ignores its X-Forwarded-* headers and login fails.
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
      # the v9 entrypoint is plain `java -jar`, only the commands in /dspace/bin read JAVA_OPTS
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
or in the overlay. It also sets the internal addresses of the database, Solr and the server, leave these as they are.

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

# Matomo is on by default and points at a dummy host. Turn it off or set real values:
# matomo.tracker.url, matomo.request.siteid, matomo.tracker.bitstream.site_id,
# matomo.tracker.oai.site_id and matomo.auth.token.
matomo.track.enabled = false
matomo.enabled = false

# Assetstore on local disk only. clarin-dspace.cfg turns sync on, which needs S3.
sync.storage.service.enabled = false
```

`matomo.enabled` is for page views and downloads, `matomo.track.enabled` for OAI. To use Matomo, set both to `true`,
put `matomo.request.siteid`, `matomo.tracker.host.url` and `matomo.auth.token` in `local.cfg`, and the address without
`matomo.php` in `.env`:

```sh
matomo__P__tracker__P__url=https://matomo.example.org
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

**Before you turn on S3 on an instance that already has files**, look for files with the store number `77`. It means
"in S3 and on the local disk". Older versions, v7 too, also gave it to files that were only on the local disk, when
`sync.storage.service.enabled` was `true` and S3 was off. With S3 on, the server looks for these files in S3 and the
download fails. New files no longer get this number without S3.

```sh
docker exec dspacedb5 psql -U dspace -At -c "SELECT count(*) FROM bitstream WHERE store_number = 77"
```

When the count is not `0`, back up the database and change the number to `0`, the local disk. Do this **only on an
instance that never had S3**, neither in v7 nor in v9. Everywhere else `77` can be right, and the change can make files
unavailable.

```sh
docker exec dspacedb5 psql -U dspace -c "UPDATE bitstream SET store_number = 0 WHERE store_number = 77"
```

Then turn on S3. The old files stay on the local disk and work from there. To copy them to S3 and use them from there,
run `docker exec dspace5 /dspace/bin/dspace bitstore-migrate -a 0 -b 1`. With `-d` it also deletes them from the local
disk.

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

The first start creates the database schema. The backend answers after a few minutes. With another `HOST_IP` use that
address here and in nginx:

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

v9 runs as a new instance next to the old one, with its own volumes. The steps below only read the v7 volumes, so the
way back stays open. Upgrade an older v7 to 7.6.7 first.

### Prepare, v7 still runs

Create the files of step 1. Use an `INSTANCE`, a `COMPOSE_PROJECT_NAME`, ports and a subnet that v7 does not use. The
project name matters most: with the same name v9 would replace the v7 containers and use the v7 volumes.
`docker compose ls -a` shows the names in use.

The values come from the v7 files:

| v7 | v9 |
|---|---|
| `DSPACE_HOST`, `DSPACE_SSL` | `DSPACE_REST_HOST`, `DSPACE_REST_SSL` |
| `REST_URL`, `UI_URL`, `DSPACE_REST_PORT`, `SOLR_HEAP` | the same names |
| `DSPACE_REST_NAMESPACE`, `DSPACE_UI_NAMESPACE` | the same names, see [Namespace](#namespace-serve-under-a-subpath) for the rest |
| `JAVA_OPTS` | `JAVA_TOOL_OPTIONS` in the overlay |
| `DSPACE_REST_IMAGE`, `DSPACE_UI_IMAGE`, `DSPACE_SOLR_IMAGE` | `DOCKER_OWNER` and `DSPACE_VER` |
| `S3_*` | the same names, only `S3_PATH_STYLE_ACCESS` is gone |
| `docker/local.cfg` | copy it to `INSTANCE_DIR` and compare it with step 1. Keep `handle.prefix` and `handle.canonical.prefix` of v7 |
| `docker/config.prod.yml` | copy it to `INSTANCE_DIR` and rename the settings below |

In `config.prod.yml` rename `universal` to `ssr` and `defaultLanguage` to `fallbackLanguage`. Remove `matomo`: v9 takes
its `hostUrl` from `matomo__P__tracker__P__url` in `.env` and its `siteId` from `matomo.request.siteid` in `local.cfg`.

Two handles must not differ only in case, a migration adds a unique index for that. Run this on the v7 database
first. If it returns rows, remove one handle of each pair, otherwise the migration stops:

```sql
SELECT upper(handle), count(*) FROM handle GROUP BY 1 HAVING count(*) > 1;
```

The files are copied, so check the free disk space. The copy goes to a Docker volume. To keep the assetstore in a
folder of the host, add it to `volumes` of the `dspace` service in the overlay:

```yaml
      - /data/assetstore9:/dspace/assetstore
```

### Try it first

Do the steps once as a trial and write down how long they take. Leave out the cron jobs and the Handle ports, v7 still
needs them. The copy stops v7 in the trial too. Start v7 again when the data is copied (`docker start`, see
[Go back](#go-back-to-767)).

The trial must not send mail, register handles or change the files of v7:

- Use another host name in `.env` and in nginx.
- Set `mail.server.disabled = true`, `matomo.enabled = false` and `matomo.track.enabled = false` in `local.cfg`. Leave
  `lr.pid.service.user` and `lr.pid.service.pass` empty.
- With S3 use a copy of the bucket, otherwise v7 and v9 share one.

After the trial remove its containers and volumes, the real upgrade needs empty ones. This is the only time to use
`-v`. The first command must print the v9 project:

```sh
$DC config | head -1
$DC down -v
```

If the v9 assetstore is in a folder of the host, empty that folder too. Then put the production values back: the host
name in `.env` and nginx, `S3_BUCKET`, and the settings above in `local.cfg`.

### Copy the data, downtime starts

v7 uses PostgreSQL 13 and v9 uses PostgreSQL 15. A new version cannot open the old data folder, so the database goes
through a dump. Run this from the `dspace-angular` folder with `DC` set as in step 2:

```sh
OLD=7                 # INSTANCE of v7
OLD_PROJECT=dspace-7  # first part of its volume names, see `docker volume ls`
N=5                   # INSTANCE of v9
NEW=dspace-5          # COMPOSE_PROJECT_NAME of v9
IMAGE=docker.io/dataquest/dspace:dtq-dev-93  # the server image from .env

# copy_volume <from> <to> <uid of the owner> [folder]
copy_volume() {
  docker run --rm --user root -v "$1:/from:ro" -v "$2:/to" --entrypoint /bin/bash $IMAGE -c "
    [ -n \"\$(ls -A /from/$4)\" ] || { echo '$1 $4 is empty, nothing copied'; exit 1; }
    mkdir -p /to/$4 && cp -au /from/$4/. /to/$4/ && chown -R $3:$3 /to/$4"
}
```

Get the images and create the containers. v7 still runs:

```sh
$DC pull
$DC up --no-start --no-build
```

Change these lines of the script below if you need to:

- Leave out the `handle_server` line when v7 has no Handle server, and the `assetstore` line when all files are in S3.
- When an assetstore is in a folder of the host, v7 or v9, write the full path of the folder instead of the volume name.
- With many files, run the `assetstore` line once now, while v7 still runs. The second copy then takes only the new
  files.

Now stop v7 and copy its data:

```sh
(
set -e
docker stop dspace-angular$OLD dspace$OLD dspacesolr$OLD
docker exec dspacedb$OLD pg_dump -U dspace dspace > dump.sql

copy_volume ${OLD_PROJECT}_assetstore ${NEW}_assetstore 1100
copy_volume ${OLD_PROJECT}_handle_server ${NEW}_handle_server 1100
copy_volume ${OLD_PROJECT}_solr_data ${NEW}_solr_data 8983 statistics

$DC start dspacedb
until docker exec dspacedb$N pg_isready -q -h 127.0.0.1 -U dspace; do sleep 2; done
docker exec -i dspacedb$N psql -q -v ON_ERROR_STOP=1 -U dspace dspace < dump.sql > /dev/null
$DC run --rm --no-deps --entrypoint /bin/bash dspace -c "/dspace/bin/dspace database migrate ignored"
echo "Data copied"
)
```

The last line must be `Data copied`. The script stops at the first error, also when there is nothing to copy. If that
happened after the restore began, remove the new database before you run it again:

```sh
$DC rm -sf dspacedb
docker volume rm ${NEW}_pgdata
$DC up --no-start --no-build
```

The server runs as user `dspace` with uid 1100 and Solr with uid 8983, so the copies must belong to them.

Do not run `database repair`: the dump lists some migrations under the versions
of CLARIN-DSpace 7.6 and DSpace renames them when the migration starts.

When v7 had no S3 and v9 has it in `.env`, first repair the store number `77` of the old files, see the S3 part of
[`local.cfg`](#localcfg).

### Start v9

```sh
$DC up -d --no-build
```

Wait until the server answers with 200 (the `curl` from step 2). Then build the search index and the OAI index, they
are not copied:

```sh
docker exec dspace$N /dspace/bin/dspace index-discovery -b
docker exec dspace$N /dspace/bin/dspace oai import -c
```

The administrators come from v7. If you use the Solr authority index, build it with `dspace index-authority`.

### Check, then open the site

Both databases still run, so compare them. The two lines must be the same, unless v7 is in use again during a trial:

```sh
for db in dspacedb$OLD dspacedb$N; do docker exec $db psql -U dspace -At -c "SELECT (SELECT count(*) FROM item WHERE in_archive), (SELECT count(*) FROM bitstream WHERE NOT deleted), (SELECT count(*) FROM eperson), (SELECT count(*) FROM handle)"; done
```

`numFound`, the number of records in the statistics, must be the same too. Start Solr of v7 again for that and
wait until it answers, up to a minute:

```sh
docker start dspacesolr$OLD
for solr in dspacesolr$OLD dspacesolr$N; do docker exec $solr curl -s "http://localhost:8983/solr/statistics/select?q=*:*&rows=0"; done
```

The browser reaches the server only through nginx. So change nginx to the new ports now (step 3), but let in only your
own address (`allow 192.0.2.10; deny all;` in the `server` block). Log in, open an item with files, download one and
look at its statistics.

If v7 has its own Handle server, publish the ports of the new one now ([step 7](#7-handle-server)).

If all is well, remove the `deny` line and move the cron jobs (step 4). With S3 leave out the `cleanup` job until you are
sure that you stay on v9: it deletes files in the bucket, and v7 needs them if you go back.

### If Solr 9 cannot open the statistics

Solr 9 opens an index that Solr 8 created. If an older Solr created it, the log of the v9 Solr shows
`IndexFormatTooOldException`. Then move the records through files. Do this before you publish the Handle ports. Start
Solr and the server of v7 again, but not its UI. Wait until Solr answers, then export them:

```sh
docker start dspacesolr$OLD dspace$OLD
docker exec dspace$OLD /dspace/bin/dspace solr-export-statistics -d /tmp/statistics
docker cp dspace$OLD:/tmp/statistics ./statistics
```

Remove the copied core and start Solr with an empty one. Wait again, then import the files:

```sh
$DC stop dspacesolr
docker run --rm --user root -v ${NEW}_solr_data:/to --entrypoint /bin/bash $IMAGE -c "rm -r /to/statistics"
$DC start dspacesolr
docker cp ./statistics dspace$N:/tmp/statistics
docker exec dspace$N /dspace/bin/dspace solr-import-statistics -d /tmp/statistics
```

### Go back to 7.6.7

The v7 volumes did not change, so stop v9 and start v7. In a new shell set `DC` and `OLD` first:

```sh
$DC stop
docker start dspacedb$OLD dspacesolr$OLD dspace$OLD dspace-angular$OLD
```

Then point nginx, the Handle port and the cron jobs back to v7.

Everything that people added in v9 is lost for v7. Keep the v7 volumes and `dump.sql` until you are sure that you
stay on v9. Do not start v9 on the v7 database and do not run `database migrate`, `validate` or `repair` there: they
change the history of the migrations. `database info` only reads.

## 6. Shibboleth

Shibboleth login is **on by default** (`clarin-dspace.cfg` lists `ClarinShibAuthentication`). It reads the user from
request headers, for example `eppn`, `mail` and `entitlement`. All names are in `authentication-shibboleth.cfg` and
`clarin-dspace.cfg`.

- **No SP in front:** turn Shibboleth off in `local.cfg` (shown above). Password login still works.
- **With an SP:** keep the Shibboleth part of your v7 nginx. The proxy removes all headers listed in
  [Using Nginx](https://github.com/ufal/clarin-dspace/wiki/Using-Nginx#shibboleth) from every client request, the SP
  sets them, and `/server/api/authn/shibboleth` goes through the SP. If you added a header to the configuration, add it
  to that list too.

## 7. Handle server

The server container starts the Handle server when `/dspace/handle-server/config.dct` exists. The folder is the volume
`handle_server`. An upgraded instance has the config and the keys from v7 there, it only needs the ports below.

For a new prefix set `handle.prefix` in `local.cfg` first. Then create the config and let the server listen on all
addresses of the container, because the container does not have the public one:

```sh
docker exec -it dspace5 /dspace/bin/make-handle-config
docker exec dspace5 sed -i 's/"bind_address" = "[^"]*"/"bind_address" = "0.0.0.0"/' /dspace/handle-server/config.dct
$DC restart dspace
```

Send `/dspace/handle-server/sitebndl.zip` to the Handle registry.

The registry sends requests to port 2641. Publish it in one of two ways, and port 8010 (Handle over HTTP) the same way
if you use it:

- **Nginx already forwards 2641**, as in the
  [UFAL wiki](https://github.com/ufal/clarin-dspace/wiki/Handle-server-setup): publish a free port of the host, for example 2645, and
  change the nginx `stream` block to it. Add to `ports` of the `dspace` service in `docker-compose-rest.yml`:

  ```yaml
        - published: 2645
          target: 2641
          protocol: tcp
          host_ip: ${HOST_IP}
  ```

- **Without nginx:** publish 2641 itself. Set `HANDLE_IP` in `.env` to the host IP that the registered Handle endpoint
  reaches (behind NAT, the host address the public IP forwards to):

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

Run `$DC up -d --no-build` after the change. Two instances cannot publish the same port on the same address, so v7 must
be stopped if it uses it. The log is `/dspace/log/handle-server.log`.

## Namespace (serve under a subpath)

To serve the instance under `/repository`, change these in `.env`. Write them without a slash at the end:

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

Nginx then proxies `/repository/` and `/repository/server/`, and the block for registrations is
`/repository/server/api/eperson/registrations`. Add `/repository` to the address in the SSR check too. The server
answers at `http://127.0.0.1:8085/repository/server/api`.

Crawlers read `robots.txt` only in the root of the domain, and the UI serves it there too:

```nginx
location = /robots.txt {
    proxy_pass http://127.0.0.1:4005;
}
```

Check `curl -i https://repo.example.org/robots.txt` first. If the domain already has its own `robots.txt`, keep that file
and leave this block out. The block would replace it, with the rules of the other applications on the domain. Compare its
`/repository/...` rules with `http://127.0.0.1:4005/robots.txt` and add what is missing.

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
- `JAVA_OPTS` has no effect on the backend; set the heap with `JAVA_TOOL_OPTIONS`. The commands in `/dspace/bin` still
  use `JAVA_OPTS`, 2000 MB in the image. Raise it in the overlay if `index-discovery` runs out of memory.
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
- Without Docker: Java 17, Node 20.19, 22.12 or 24 (or a newer minor version) with npm instead of
  yarn, Solr 9 (the image uses 9.8), PostgreSQL 15. Otherwise follow the
  [DSpace 9 installation docs](https://wiki.lyrasis.org/display/DSDOC9x/Installing+DSpace).
