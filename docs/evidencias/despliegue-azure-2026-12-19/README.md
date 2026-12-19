# Despliegue en Azure y prueba de humo (19-dic-2026)

batch-service desplegado en Azure Container Apps (imagen `dnsstudentacr.azurecr.io/batch-service-batch:1.0`,
0,5 vCPU / 1 GiB, 1 réplica, región centralus) contra PostgreSQL Flexible Server (base `notifications`) y el
Mailpit del mismo environment. Paso a paso con capturas: `docs/Paso a paso para despleigue de batch en azure.docx`.

## Resultados

| Ejecución | Clientes | Particiones | Estado | Duración del job | Correos/s | Reintentos | Mailpit |
|---|---|---|---|---|---|---|---|
| Job 1 | 100 | 4 | COMPLETED | 3 512 ms | 28,47 | 0 | 100 mensajes (`pasos/paso-18.txt`) |
| Job 2 | 100 | 4 | COMPLETED | 2 373 ms | 42,14 | 0 | 100 mensajes, 100 PDF íntegros |

El job 1 incluye el arranque en frío del primer lanzamiento (conexiones y clases). Los correos del job 1 se borraron
de Mailpit después de contarlos, por eso el job 2 se repitió para guardar la lista completa de mensajes y verificar
cada PDF.

![Job 2 en Azure: portal, log del contenedor y Mailpit](ejecucion-100-prueba-inicial.png)

Job 2 en ejecución en Azure: a la izquierda, la app `batch-service` en el portal (en ejecución, Central US) y debajo el
log del contenedor con las 4 particiones de `notificationWorkerStep` (2,1 a 2,3 s cada una) y el job `COMPLETED in 2s373ms`;
a la derecha, Mailpit con los 100 correos con su factura adjunta.

## Archivos

| Archivo | Contenido |
|---|---|
| `ejecucion-100-prueba-inicial.png` | Captura del job 2: portal de Azure, log del contenedor y Mailpit con los 100 correos |
| `apagado-min-replicas-0.txt` | Al terminar las pruebas: `--min-replicas 0` para no consumir crédito (la app sigue desplegada) |
| `pasos/paso-NN.txt` | Salida completa de cada comando del despliegue, tal como la imprimió la terminal |
| `capturas/paso-NN.png` | Captura de cada paso (las mismas del Word) |
| `batch-service-console.log` | Log del contenedor descargado de Azure (`az containerapp logs show --type console`), sin editar: arranque, conexión a PostgreSQL y los dos jobs |
| `batch-service-system.log` | Eventos del sistema de Container Apps (`--type system`, JSON), sin editar: descarga de la imagen, réplica, sondas |
| `batch-service-config.json` | Configuración desplegada: imagen, recursos, escala, revisión y variables (la clave va como `secretref`) |
| `job-1-estado.json`, `job-2-estado.json` | `GET /api/jobs/{id}`: inicio, fin, duración, leídos, escritos, reintentos, correos/s |
| `job-2-lanzamiento.json` | Respuesta inmediata del lanzamiento (STARTING) |
| `tiempos-cliente.txt` | Hora de lanzamiento y de fin vista desde el cliente (sondeo cada 2 s) |
| `mailpit-info-job-2.json` | Contadores de Mailpit: mensajes, SMTP aceptados y rechazados |
| `mailpit-mensajes-job-2.json` | Lista de los 100 mensajes: destinatario, asunto, adjuntos |
| `verificacion-pdf-job-2.txt` | Descarga de cada adjunto y verificación de que es un PDF completo |

Datos ocultos: el correo de la cuenta de Azure (`<cuenta>`) y la clave de PostgreSQL (`<clave-postgres>`).
