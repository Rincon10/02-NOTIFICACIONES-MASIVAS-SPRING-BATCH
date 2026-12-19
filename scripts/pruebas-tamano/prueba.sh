#!/usr/bin/env bash
# Prueba por tamaño de batch-service en Azure (mismos volúmenes que la escalera de JMeter de eventos).
# Uso (Git Bash, desde cualquier carpeta):  bash scripts/pruebas-tamano/prueba.sh <500|2000|5000|20000>
# Después de cada paso se detiene: tomar la captura de la consola y presionar Enter.
# Guarda salidas, tiempos y logs de Azure en docs/evidencias/pruebas-tamano/<N>/.
N=${1:?uso: prueba.sh <N>}; CTL=$2
cd /c/proyectos/02-NOTIFICACIONES-MASIVAS-SPRING-BATCH
B=https://batch-service.redbush-a66713c9.centralus.azurecontainerapps.io
M=https://mailpit.redbush-a66713c9.centralus.azurecontainerapps.io
E=docs/evidencias/pruebas-tamano/$N; mkdir -p $E
G='\033[1;32m'; Y='\033[1;33m'; C='\033[0;36m'; Z='\033[0m'
pausa(){ if [ -z "$CTL" ]; then read -rp $'\n[captura lista: Enter para continuar] '; clear; return; fi; touch $CTL/paso-$1.listo; while [ ! -f $CTL/paso-$1.seguir ]; do sleep 0.5; done; clear; }
titulo(){ echo -e "${G}== Prueba $N notificaciones | paso $1: $2 ==${Z}"; }
cmd(){ echo -e "${Y}\$ $*${Z}"; }
clear
titulo 1 "Salud del servicio"
cmd "curl -s \$B/actuator/health"
curl -s $B/actuator/health | tee $E/01-salud.json; echo; pausa 1

titulo 2 "Sembrar $N clientes"
cmd "curl -s -X POST \"\$B/api/clients/seed?count=$N&reset=true\""
curl -s -X POST "$B/api/clients/seed?count=$N&reset=true" | tee $E/02-seed.json; echo
cmd "curl -s \$B/api/clients/count"
curl -s $B/api/clients/count | tee $E/02-count.json; echo; pausa 2

titulo 3 "Vaciar Mailpit"
cmd "curl -s -X DELETE \$M/api/v1/messages"
curl -s -X DELETE $M/api/v1/messages -w "HTTP %{http_code}\n"
cmd "curl -s \$M/api/v1/info   (Messages antes de la prueba)"
curl -s $M/api/v1/info | python -m json.tool | tee $E/03-mailpit-antes.json | grep -E '"Messages"|SMTPAccepted'; pausa 3

titulo 4 "Lanzar el job (gridSize 4, PDF)"
date -u +"%FT%T.%3NZ inicio (cliente)" | tee $E/tiempos-cliente.txt
cmd "curl -s -X POST -H \"Content-Type: application/json\" -d '{\"gridSize\":4,\"documentType\":\"PDF\"}' \$B/api/jobs/notifications"
curl -s -X POST -H "Content-Type: application/json" -d '{"gridSize":4,"documentType":"PDF"}' $B/api/jobs/notifications | tee $E/04-lanzamiento.json; echo
ID=$(python -c "import json;print(json.load(open('$E/04-lanzamiento.json'))['executionId'])"); echo -e "${C}executionId=$ID${Z}"; [ -n "$CTL" ] && echo $ID > $CTL/id

titulo 5 "Esperar a que termine (consulta cada 2 s)"
cmd "curl -s \$B/api/jobs/$ID"
while true; do S=$(curl -s $B/api/jobs/$ID); echo "$(date +%T)  $(echo $S | grep -o '"status":"[A-Z]*"')  $(echo $S | grep -o '"writeCount":[0-9]*')  $(echo $S | grep -o '"rollbackCount":[0-9]*')" | tee -a $E/05-sondeo.txt
  echo $S | grep -q -E '"status":"(COMPLETED|FAILED|STOPPED)"' && break; sleep 2; done
date -u +"%FT%T.%3NZ fin visto por el cliente" | tee -a $E/tiempos-cliente.txt; pausa 4

titulo 6 "Resultado del job"
cmd "curl -s \$B/api/jobs/$ID | python -m json.tool"
curl -s $B/api/jobs/$ID | python -m json.tool | tee $E/06-estado-job.json; pausa 5

titulo 7 "Correos en Mailpit (deben ser $N)"
cmd "curl -s \$M/api/v1/info | python -m json.tool"
curl -s $M/api/v1/info | python -m json.tool | tee $E/07-mailpit-despues.json | grep -E '"Messages"|SMTPAccepted|SMTPRejected'
cmd "curl -s \"\$M/api/v1/messages?limit=1\"   (total)"
curl -s "$M/api/v1/messages?limit=1" | python -c "import sys,json;print('Total en Mailpit:', json.load(sys.stdin)['total'])" | tee $E/07-total-mailpit.txt; pausa 6

titulo 8 "Logs del contenedor en Azure (sin editar)"
cmd "az containerapp logs show -n batch-service -g dns-student-rg --type console --tail 300 --format text > \$E/batch-service-console.log"
az containerapp logs show -n batch-service -g dns-student-rg --type console --tail 300 --format text > $E/batch-service-console.log 2>&1
cmd "grep -E \"launched|executed in|completed with\" \$E/batch-service-console.log   (desde el último lanzamiento)"
awk '/launched with/{b=""} {b=b $0 "\n"} END{printf "%s", b}' $E/batch-service-console.log | grep -E "launched|executed in|completed with" | sed -E 's/^\S+Z stdout F //' | cut -c1-230; pausa 7
[ -n "$CTL" ] && touch $CTL/fin; echo -e "${G}Listo: evidencia en $E${Z}"
