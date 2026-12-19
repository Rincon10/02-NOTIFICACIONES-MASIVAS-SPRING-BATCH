# Pruebas por tamaño en Azure (19-dic-2026)

Mismos volúmenes que la escalera de JMeter de la arquitectura de eventos: **500, 2000, 5000 y 20000** notificaciones,
cada una con su factura en PDF adjunta. batch-service en Azure Container Apps con la configuración de
`docs/ESTRUCTURA-Y-FLUJO.md` §5: 1 réplica de 0,5 vCPU / 1 GiB, `gridSize` 4, 8 hilos, chunks de 100, PostgreSQL
B1ms y el Mailpit del environment (0,25 vCPU, el mismo que usó eventos).

Cada prueba se ejecutó con `scripts/pruebas-tamano/prueba.sh <N>` en Git Bash: sembrar N clientes → vaciar Mailpit →
lanzar el job → consultar el estado cada 2 s hasta `COMPLETED` → contar correos → descargar el log del contenedor.

## Resultados

| Clientes | Ejecución | Estado | Duración del job (`durationMs`) | Punta a punta (cliente) | Correos/s | Particiones (duración de cada una) | Reintentos (`rollbackCount`) | Mailpit |
|---|---|---|---|---|---|---|---|---|
| 500 | 5 | COMPLETED | **4,85 s** | 7,4 s | 103,0 | 2,5 · 4,3 · 4,5 · 4,8 s | 0 | 500 |
| 2000 | 6 | COMPLETED | **14,18 s** | 16,0 s | 141,0 | 13,4 · 13,8 · 14,0 · 14,1 s | 0 | 2000 |
| 5000 | 7 | COMPLETED | **33,70 s** | 36,8 s | 148,4 | 32,8 · 32,8 · 33,3 · 33,6 s | 0 | 5000 |
| 20000 | 8 | COMPLETED | **131,27 s** (2 min 11 s) | 133,9 s | 152,4 | 129,9 · 130,9 · 131,1 · 131,2 s | 0 | 20000 |

- **Duración del job:** `startTime` → `endTime` de Spring Batch (`06-estado-job.json`). Es la métrica a comparar.
- **Punta a punta:** desde que el cliente envía el `POST` hasta que el sondeo (cada 2 s) ve `COMPLETED`
  (`tiempos-cliente.txt`); incluye hasta 2 s de granularidad del sondeo.
- **Particiones:** `notificationWorkerStep:partitionN executed in …` del log. El job dura lo que la partición más
  lenta: las 4 corren en paralelo.
- **Entrega final:** el total de Mailpit coincide con N en todas las pruebas, y `SMTPRejected` es 0.

El throughput sube de 103 a ~150 correos/s y se estabiliza desde 5000: en 500 pesa el arranque del job; desde ahí
el límite es la CPU del contenedor (generar los PDF) y Mailpit. A diferencia de eventos, no hay una petición HTTP por
notificación: una sola petición lanza todo el lote, así que no aplica la latencia por petición de JMeter.

Las ejecuciones 3 y 4 (también de 500) se descartaron porque fallaron las capturas de pantalla; se repitió como la
ejecución 5 para que capturas, logs y tiempos sean de la misma corrida.

Comparación inicial con la arquitectura de eventos (incluido el efecto del scheduler del outbox): [COMPARACION-INICIAL-EVENTOS.md](COMPARACION-INICIAL-EVENTOS.md).

## Archivos de cada carpeta (`500/`, `2000/`, `5000/`, `20000/`)

| Archivo | Contenido |
|---|---|
| `capturas/paso-1..7.png` | Consola Git Bash en cada paso (salud, seed, Mailpit vacío, lanzamiento y sondeo, resultado, conteo, log) |
| `capturas/mailpit-N.png` | Interfaz de Mailpit al terminar, con los N correos y su adjunto |
| `01-salud.json` | `GET /actuator/health` |
| `02-seed.json`, `02-count.json` | Clientes sembrados |
| `03-mailpit-antes.json` | Mailpit antes del job (0 mensajes) |
| `04-lanzamiento.json` | Respuesta inmediata del `POST /api/jobs/notifications` (STARTING, `executionId`) |
| `05-sondeo.txt` | Avance cada 2 s: estado, correos escritos y reintentos |
| `06-estado-job.json` | Estado final: inicio, fin, duración, leídos, escritos, reintentos, correos/s |
| `07-mailpit-despues.json`, `07-total-mailpit.txt` | Contadores de Mailpit (aceptados, rechazados) y total de mensajes |
| `tiempos-cliente.txt` | Hora de lanzamiento y de fin vista desde el cliente |
| `batch-service-console.log` | Log del contenedor descargado de Azure sin editar (últimas 300 líneas) |

## Repetir una prueba

```bash
bash scripts/pruebas-tamano/prueba.sh 20000      # se detiene tras cada paso: captura y Enter
```
O con Insomnia: `docs/insomnia/` (ver `docs/DESPLIEGUE-AZURE.md`).
