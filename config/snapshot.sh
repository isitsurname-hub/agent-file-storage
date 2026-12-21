#!/usr/bin/env bash
# Offline only. Use a separate working directory and a NEW project for restore.
set -euo pipefail
umask 077
action=${1:?backup, restore, resume, or prune}
project=${COMPOSE_PROJECT_NAME:?explicit project required}
[[ $project =~ ^[a-z][a-z0-9_-]+$ && -f compose.yaml && -d secrets/tls ]]
[[ -z ${DOCKER_HOST:-} && $(docker context show) == default ]]
dc() { docker compose -p "$project" -f compose.yaml "$@"; }
db() { dc exec -T db "$@"; }
sql() { db psql -XqAt -v ON_ERROR_STOP=1 -U postgres -d environment_test; }
offline() { dc run -T --no-deps --rm app "$1"; }
guard=secrets/tls/restoring
dc config -q
[[ -z $(dc ps --status running -q app migrate) ]]
exec 9>secrets/snapshot.lock
flock -n 9
if [[ $action == prune || $action == backup ]]; then
    (set -C; printf '%s\n' "$project" >secrets/tls/maintenance)
    trap 'unlink secrets/tls/maintenance' EXIT
fi
if [[ $action == prune ]]; then
    [[ ! -e $guard ]]
    offline verify
    sql < config/prune.sql
    exit
fi
dir=${2:?absolute snapshot directory}
[[ $dir == /* && $dir != / ]]
inventory() {
    sql <<'SQL'
select volume_id from store_info;
show server_version_num;
select version,checksum from flyway_schema_history where success order by installed_rank;
select id,byte_count,encode(sha256,'hex'),retired_at is not null from content_object order by id;
SQL
}
if [[ $action == backup ]]; then
    [[ ! -e $dir && ! -e $guard ]]
    offline verify
    mkdir -m700 -- "$dir"
    # No writers are allowed throughout this maintenance window.
    db pg_dump -Fc -U postgres environment_test >"$dir/db.dump"
    dc run -T --rm --no-deps --entrypoint tar migrate --numeric-owner -C /private -cf - . >"$dir/files.tar"
    inventory >"$dir/objects"
    cat /proc/sys/kernel/random/uuid >"$dir/cut"
    sha256sum backend/target/storage-0.0.1.jar compose.yaml >"$dir/release"
    (cd "$dir"; sha256sum db.dump files.tar objects cut release >SHA256SUMS)
    sha256sum "$dir/SHA256SUMS"
    exit
fi
[[ $action == restore || $action == resume ]]
[[ ${3:-} =~ ^[a-f0-9]{64}$ ]]
[[ $(sha256sum "$dir/SHA256SUMS" | cut -d' ' -f1) == "$3" ]]
(cd "$dir"; sha256sum --quiet -c SHA256SUMS)
sha256sum --quiet -c "$dir/release"
if [[ $action == restore ]]; then
    [[ ! -e $guard && -z $(dc ps -aq) ]]
    for volume in files pgdata; do
        if docker volume inspect "${project}_$volume" >/dev/null 2>&1; then exit 1; fi
    done
    # External to both volumes. A power loss must not silently permit normal startup.
    (set -C; printf '%s %s\n' "$project" "$3" >"$guard")
    sync -f "$guard"
    dc up -d --wait db
    dc build app migrate
    [[ $(sql <<<"select count(*) from pg_class where relnamespace='public'::regnamespace") == 0 ]]
    db pg_restore -U postgres -d environment_test --exit-on-error --single-transaction <"$dir/db.dump"
    dc run -T --rm --no-deps --entrypoint tar migrate --numeric-owner -C /private -xpf - <"$dir/files.tar"
fi
[[ $(cat "$guard") == "$project $3" ]]
diff -q "$dir/objects" <(inventory)
dc run -T --no-deps --rm migrate
offline restore
[[ $(sql <<<"select count(*) from api_token where closed_at is null") == 0 ]]
# The operator retains the external guard until the isolated verification is complete.
echo 'Pair verified, restored tokens closed. Public service remains stopped.'
