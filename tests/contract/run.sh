#!/usr/bin/env bash
# Run only in a fresh disposable copy in StorageDev.
set -euo pipefail
[[ $WSL_DISTRO_NAME == StorageDev && -z ${DOCKER_HOST:-} && $(docker context show) == default ]]
[[ ! -e secrets && ! -e .env && -f backend/target/storage-0.0.1.jar ]]
p="afsa$(openssl rand -hex 12)"
export COMPOSE_PROJECT_NAME=$p
echo "checking $p"
dc() { docker compose --env-file /dev/null -p "$p" -f compose.yaml "$@"; }
for k in POSTGRES_PASSWORD DB_PASSWORD MIGRATOR_PASSWORD TLS_PASSWORD; do
    export "$k=$(openssl rand -hex 32)"
done
umask 077
mkdir -p secrets/tls
openssl req -x509 -newkey rsa:2048 -nodes -days 1 -subj /CN=localhost \
    -addext subjectAltName=DNS:localhost -keyout secrets/server.key -out secrets/tls/local.cer 2>/dev/null
openssl pkcs12 -export -in secrets/tls/local.cer -inkey secrets/server.key \
    -out secrets/tls/local.p12 -passout env:TLS_PASSWORD
chown -R 10001:10001 secrets/tls
dc config -q
[[ -z $(dc ps -aq)$(docker volume ls -q --filter "name=$p")$(docker network ls -q --filter "name=$p") ]]
dc build >build.log 2>&1 || { tail -20 build.log; exit 1; }
dc create --pull never
for volume in files pgdata; do
    [[ $(docker volume inspect -f '{{index .Labels "com.docker.compose.project"}}' "${p}_$volume") == "$p" ]]
done
trap 'dc down -v --remove-orphans' EXIT
dc up -d --wait --wait-timeout 90 || { dc logs --tail 25 app migrate; exit 1; }
sql() { dc exec -T db psql -X -qAt -v ON_ERROR_STOP=1 -U "${1:-postgres}" -d "${2:-environment_test}"; }
[[ $(sql <<< 'show server_version_num') == 180007 ]]
java -cp backend/target/classes app.storage.config.Probe secrets/tls/local.cer 204
[[ -z $(docker port "$(dc ps -q db)") ]]
AFS_IP=$(docker inspect -f '{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}' "$(dc ps -q db)")
[[ -n $AFS_IP ]]
export AFS_IP
sql <<< 'create database block_test;'
for db in block_test; do
    sql postgres "$db" <<SQL
revoke all on database $db from public;
grant connect on database $db to storage_migrator,storage_runtime;
grant create,usage on schema public to storage_migrator;
SQL
done
(cd backend && ./mvnw -B -ntp -Dtest=MigrationIT -DfailIfNoTests=true test >target/it.log 2>&1 ||
    { grep -E 'ERROR|Caused by' target/it.log | head -15; exit 1; })
grep 'Tests run:' backend/target/it.log | tail -1
python3 -u tests/contract/accept.py
dc up -d --wait --no-deps app
python3 -u tests/contract/block_b.py
pair=$(sql <<< 'select volume_id from store_info')
dc stop app
dc run --no-deps --rm migrate
[[ $pair == "$(sql <<< 'select volume_id from store_info')" ]]
sql <<< 'update store_info set volume_id=gen_random_uuid()'
if dc run --no-deps --rm migrate >mismatch.log 2>&1; then exit 1; fi
grep -q 'pair verification failed' mismatch.log
echo 'stable pair, wrong pair rejected'
