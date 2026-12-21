#!/usr/bin/env bash
# Run in a fresh disposable StorageDev checkout after packaging the JAR.
set -euo pipefail
[[ $WSL_DISTRO_NAME == StorageDev && -z ${DOCKER_HOST:-} && $(docker context show) == default ]]
[[ ! -e secrets && ! -e .env && -f backend/target/storage-0.0.1.jar ]]
p="afsc$(openssl rand -hex 12)"
umask 077
mkdir -p secrets/tls
for k in POSTGRES_PASSWORD DB_PASSWORD MIGRATOR_PASSWORD TLS_PASSWORD; do
    export "$k=$(openssl rand -hex 32)"
done
openssl req -x509 -newkey rsa:2048 -nodes -days 1 -subj '/CN=Storage test K8' \
    -keyout secrets/ca.key -out secrets/ca.crt 2>/dev/null
openssl x509 -in secrets/ca.crt -outform DER -out secrets/ca.der
openssl req -new -newkey rsa:2048 -nodes -subj /CN=localhost \
    -keyout secrets/server.key -out secrets/server.csr 2>/dev/null
openssl x509 -req -in secrets/server.csr -CA secrets/ca.crt -CAkey secrets/ca.key \
    -CAcreateserial -days 1 -extfile <(echo subjectAltName=DNS:localhost) -out secrets/tls/local.cer
openssl pkcs12 -export -in secrets/tls/local.cer -inkey secrets/server.key \
    -certfile secrets/ca.crt -out secrets/tls/local.p12 -passout env:TLS_PASSWORD
chown -R 10001:10001 secrets/tls
cat >secrets/timeout.yaml <<'YAML'
services:
  app:
    environment:
      STORAGE_LIFETIME: 75s
YAML
dc() { docker compose --env-file /dev/null -p "$p" -f compose.yaml -f secrets/timeout.yaml "$@"; }
dc config -q
[[ -z $(dc ps -aq)$(docker volume ls -q --filter "name=$p")$(docker network ls -q --filter "name=$p") ]]
dc build >build.log 2>&1 || { tail -20 build.log; exit 1; }
dc create --pull never
for volume in files pgdata; do
    [[ $(docker volume inspect -f '{{index .Labels "com.docker.compose.project"}}' "${p}_$volume") == "$p" ]]
done
trap 'dc down -v' EXIT
dc up -d --wait --wait-timeout 100
dc ps
node tests/e2e/owner.cjs
