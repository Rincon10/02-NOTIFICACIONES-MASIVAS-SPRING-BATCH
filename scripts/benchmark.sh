#!/usr/bin/env bash
# Ejecuta una corrida del benchmark de la alternativa Spring Batch y deja una linea CSV.
#
#   ./scripts/benchmark.sh <volumen> <gridSize> [repeticion]
#   BATCH_URL=http://localhost:8081 MAILPIT_URL=http://localhost:8025 ./scripts/benchmark.sh 20000 4 1
#
# Mide: duracion del job (Spring Batch), correos aceptados (writeCount), correos en Mailpit
# y tiempo hasta que Mailpit tiene todos los correos (entrega final, no solo aceptacion).
set -euo pipefail
# python3 en Linux/Claude Code; "python" en Windows (Git Bash)
PY=${PYTHON:-$(python3 -c "" 2>/dev/null && echo python3 || echo python)}
VOLUME=${1:?volumen}; GRID=${2:?gridSize}; REP=${3:-1}
BATCH_URL=${BATCH_URL:-http://localhost:8081}
MAILPIT_URL=${MAILPIT_URL:-http://localhost:8025}
OUT=${OUT:-results/batch-results.csv}
TIMEOUT_S=${TIMEOUT_S:-1800}

mkdir -p "$(dirname "$OUT")"
[ -f "$OUT" ] || echo "fecha,arquitectura,volumen,grid,repeticion,estado,job_ms,write_count,mailpit_total,entrega_ms,correos_por_s" > "$OUT"

json() { $PY -c "import sys,json; print(json.load(sys.stdin)$1)"; }
now_ms() { $PY -c 'import time; print(int(time.time()*1000))'; }

curl -sf -X DELETE "$MAILPIT_URL/api/v1/messages" >/dev/null
curl -sf -X POST "$BATCH_URL/api/clients/seed?count=$VOLUME" >/dev/null

T0=$(now_ms)
EXEC=$(curl -sf -X POST "$BATCH_URL/api/jobs/notifications" -H 'Content-Type: application/json' \
  -d "{\"gridSize\":$GRID,\"documentType\":\"${DOCUMENT_TYPE:-PDF}\"}" | json "['executionId']")

while :; do
  S=$(curl -sf "$BATCH_URL/api/jobs/$EXEC")
  STATUS=$(echo "$S" | json "['status']")
  case "$STATUS" in STARTING|STARTED|STOPPING) sleep 1;; *) break;; esac
  [ $(( ($(now_ms) - T0) / 1000 )) -gt "$TIMEOUT_S" ] && { STATUS=TIMEOUT; break; }
done

# Espera a que Mailpit registre todo (o se estabilice el conteo)
LAST=-1
while :; do
  TOTAL=$(curl -sf "$MAILPIT_URL/api/v1/messages?limit=1" | json "['total']")
  [ "$TOTAL" -ge "$VOLUME" ] && break
  [ "$TOTAL" -eq "$LAST" ] && break
  LAST=$TOTAL; sleep 2
done
T1=$(now_ms)

JOB_MS=$(echo "$S" | json "['durationMs']"); WRITE=$(echo "$S" | json "['writeCount']")
RATE=$($PY -c "print(round($TOTAL*1000/max($T1-$T0,1),2))")
echo "$(date -Iseconds),spring-batch,$VOLUME,$GRID,$REP,$STATUS,$JOB_MS,$WRITE,$TOTAL,$((T1-T0)),$RATE" | tee -a "$OUT"
