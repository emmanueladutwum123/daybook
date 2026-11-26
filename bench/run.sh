#!/usr/bin/env bash
# Runs every benchmark scenario against a freshly started service and
# database, and writes one result file per run to bench/results/.
#
# Requires: Docker (for PostgreSQL), Java 21. Run from the repository root.
set -euo pipefail

SECONDS_PER_RUN="${SECONDS_PER_RUN:-60}"
WARMUP="${WARMUP:-10}"

docker compose down -v >/dev/null 2>&1 || true
docker compose up -d --wait
./mvnw -B -q package -DskipTests

java -jar target/daybook.jar >bench/results/server.log 2>&1 &
SERVER=$!
trap 'kill $SERVER 2>/dev/null; docker compose down -v >/dev/null 2>&1' EXIT
until curl -sf localhost:8080/health >/dev/null; do sleep 1; done

run() {
  local scenario=$1 concurrency=$2 accounts=$3
  local out="bench/results/${scenario}-c${concurrency}.txt"
  java bench/LoadGen.java --scenario "$scenario" --concurrency "$concurrency" \
    --accounts "$accounts" --seconds "$SECONDS_PER_RUN" --warmup "$WARMUP" | tee "$out"
}

run uniform 1 1000
run uniform 4 1000
run uniform 16 1000
run uniform 64 1000
run hot 16 101
