#!/usr/bin/env bash
# Disposable drill. Never take resource names or PostgreSQL settings from a developer environment.
set -Eeuo pipefail
umask 077
cd "$(dirname "$0")"
dir=$(mktemp -d)
name="carabo-drill-$(openssl rand -hex 12)"
export CARABO_POSTGRES_CONTAINER="$name-db" CARABO_CONTAINER="$name-peer"
export CARABO_CERTS_VOLUME="$name-certs" CARABO_STORAGE_VOLUME="$name-docs"
export CARABO_ARCHIVE_IMAGE=postgres:16-alpine
cleanup(){
  docker rm -fv "$name-peer" "$name-db" >/dev/null 2>&1 || true
  docker volume rm "$name-docs" "$name-certs" >/dev/null 2>&1 || true
  rm -rf -- "$dir"
}
trap cleanup EXIT
docker run -d --name "$name-db" --network none -e POSTGRES_DB=drill -e POSTGRES_USER=drill -e POSTGRES_PASSWORD="$(openssl rand -hex 20)" -v "$name-docs:/docs" -v "$name-certs:/certs" postgres:16-alpine >/dev/null
docker run -d --name "$name-peer" --network none postgres:16-alpine sleep 3600 >/dev/null
db(){ docker exec "$name-db" psql -X -v ON_ERROR_STOP=1 -U drill -d drill -Atqc "$1"; }
for try in {1..50};do if docker exec "$name-db" pg_isready -U drill -h 127.0.0.1 >/dev/null;then break;fi;sleep .3;done
db 'CREATE SCHEMA carabo; CREATE TABLE carabo.archive(business_code text PRIMARY KEY, certificate text NOT NULL);'
for generation in 1 2;do
  openssl req -x509 -newkey rsa:2048 -keyout "$dir/tmp.key" -nodes -days 2 -subj "/CN=TEST-$generation" -out "$dir/$generation.crt" 2>/dev/null
  docker cp "$dir/$generation.crt" "$name-db:/certs/$generation.crt"
  db "INSERT INTO carabo.archive VALUES ('TEST','$generation.crt') ON CONFLICT (business_code) DO UPDATE SET certificate=EXCLUDED.certificate"
done
if [[ -n ${1:-} ]];then
  for suffix in xml cdr;do docker cp "$1/0.$suffix" "$name-db:/docs/0.$suffix";done
else
  docker exec "$name-db" sh -ec 'echo "<Invoice/>" >/docs/0.xml; echo "<CDR/>" >/docs/0.cdr'
fi
manifest(){ docker exec "$name-db" sha256sum /docs/0.xml /docs/0.cdr /certs/1.crt /certs/2.crt; }
before=$(manifest)
bash backup-carabo-dev.sh "$dir"
backup=$(echo "$dir"/carabo-*)
cp "$backup/database.dump" "$dir/valid"
printf corrupt >>"$backup/database.dump"
if bash restore-carabo-dev.sh "$backup" --confirm >"$dir/error" 2>&1;then exit 1;fi
grep -q 'database.dump: FAILED' "$dir/error"
mv "$dir/valid" "$backup/database.dump"
db 'DELETE FROM carabo.archive'
docker exec "$name-db" sh -ec 'rm /docs/0.xml /docs/0.cdr /certs/1.crt /certs/2.crt'
start=$SECONDS
bash restore-carabo-dev.sh "$backup" --confirm
[[ $(db "SELECT certificate FROM carabo.archive WHERE business_code='TEST'") == 2.crt && $(manifest) == "$before" ]]
[[ $(docker inspect "$name-peer" --format '{{.State.Running}}') == true ]]
elapsed=$((SECONDS-start))
printf 'restored=4/4 lost_rows=0 corrupt_backup=rejected elapsed_seconds=%d\n' "$elapsed"
((elapsed<=${CARABO_TEST_RTO_SECONDS:-120}))
