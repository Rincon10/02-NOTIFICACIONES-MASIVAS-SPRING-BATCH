# 02-NOTIFICACIONES-MASIVAS-SPRING-BATCH

Alternativa de **procesamiento por lotes (Spring Batch)** del sistema de notificaciones masivas. Es una de las
tres arquitecturas comparadas en la tesis *"Exploración de arquitecturas distribuidas: revisión investigativa y
propuesta de un sistema de notificaciones masivas basado en buenas prácticas"*:

| Alternativa | Repositorio |
|---|---|
| Lotes (Spring Batch) | **este** |
| Microservicios síncronos (Spring Cloud) | [01-NOTIFICACIONES-MASIVAS-SPRING-CLOUD](https://github.com/Rincon10/01-NOTIFICACIONES-MASIVAS-SPRING-CLOUD) |
| Microservicios por eventos (Kafka) | [DOCUMENT-NOTIFICATION-SYSTEM](https://github.com/Rincon10/DOCUMENT-NOTIFICATION-SYSTEM) |

Antes era el módulo `05-batch-service` del repositorio de Spring Cloud y enviaba cada correo por HTTP al gateway.
Ahora es independiente: lee los clientes de PostgreSQL y envía por SMTP directamente a
[Mailpit](https://mailpit.axllent.org/), el mismo servidor de pruebas que usan las otras dos alternativas.

## Vista de contenedores

![Vista de contenedores (C4): una aplicación Spring Boot + Spring Batch, la base de datos y el SMTP externo](docs/02-vista-contenedores.png)

Un solo contenedor de aplicación (API REST + job) lee los clientes y guarda los metadatos de ejecución en
PostgreSQL (H2 en pruebas), y envía por SMTP a Mailpit. Es la diferencia de fondo con las otras dos alternativas:
no hay gateway, registro de servicios ni bróker.

## Diseño del job

![Flujo del job: lectura, procesamiento, generación del documento, envío y commit por chunk](docs/01-Flujo-proceso.png)

Fuente editable de todos los diagramas (contexto, contenedores, componentes, flujo y trazabilidad):
[docs/diagramas/Arquitectura_SpringBatch_C4_y_Flujos.drawio](docs/diagramas/Arquitectura_SpringBatch_C4_y_Flujos.drawio).


```
POST /api/jobs/notifications ──► notificationJob (asíncrono, responde 202)
                                   └─ notificationManagerStep  (particionado local, gridSize particiones)
                                        ├─ worker:partition0  ids [a..b]  reader → processor (correo) → processor (PDF) → writer SMTP
                                        ├─ worker:partition1  ids [b+1..c]
                                        └─ ...                (hilos del pool partitionTaskExecutor)
```

| Aspecto | Implementación |
|---|---|
| Lectura | `ClientRangeItemReader`: JDBC paginado por `id`, con un rango por partición |
| Procesamiento | `NotificationItemProcessor` encadena dos processors: el primero arma el correo y **filtra** las direcciones inválidas (`filterCount`) sin hacer fallar el lote; el segundo **genera el PDF** (igual que la arquitectura de eventos) |
| Documento | PDF por defecto (`documentType`: `PDF`, `HTML` o `NONE`), adjunto en base64 |
| Escritura | `SmtpEmailItemWriter`: un `send(MimeMessage...)` por chunk, es decir, **una conexión SMTP por chunk** |
| Transaccionalidad | Un commit de metadatos por chunk (`BATCH_STEP_EXECUTION`) |
| Fallos transitorios | Reintento del chunk (`BATCH_MAIL_RETRY_LIMIT`, backoff exponencial de 0,5 s a 5 s en `MailRetryBackOffPolicy`) |
| Fallo persistente | El step queda `FAILED` (no se omiten correos) y `POST /api/jobs/{id}/restart` retoma solo las particiones pendientes desde el último chunk confirmado |
| Semántica de entrega | **Al menos una vez**: si un chunk falla a mitad de envío, al reintentarlo se reenvían sus correos ya aceptados (duplicados acotados a un chunk por partición) |
| Escalado vertical | `gridSize` particiones en paralelo, con `BATCH_MAX_THREADS` como techo |
| Escalado horizontal | Varias instancias se reparten el rango de ids con `shardIndex`/`shardCount` (sharding estático sobre la misma BD). El particionado remoto (manager/worker por mensajería) sería el paso siguiente |

Explicación detallada del partitioner, de cada bean del job y del flujo completo:
[docs/ESTRUCTURA-Y-FLUJO.md](docs/ESTRUCTURA-Y-FLUJO.md).

## Ejecución

### Docker (PostgreSQL + Mailpit + batch-service)

```bash
docker compose up --build -d
curl -X POST "http://localhost:8081/api/clients/seed?count=2000"
curl -X POST http://localhost:8081/api/jobs/notifications -H "Content-Type: application/json" -d '{"gridSize":4}'
curl http://localhost:8081/api/jobs/1         # estado, duración, readCount/writeCount, correos/s
# Correos en Mailpit: http://localhost:8025
```

### Sin Docker (H2 en memoria)

```bash
cd batch-service
mvn -B package
SPRING_PROFILES_ACTIVE=h2 MAIL_HOST=localhost MAIL_PORT=1025 java -jar target/batch-service-0.0.1-SNAPSHOT.jar
```

## API

| Método | Ruta | Descripción |
|---|---|---|
| `POST` | `/api/clients/seed?count=N[&domain=mailpit.test][&reset=true]` | Genera N clientes sintéticos con correo único |
| `GET` | `/api/clients/count` | Total de clientes |
| `POST` | `/api/jobs/notifications` | Lanza el job. Cuerpo opcional: `{"gridSize":4,"minId":1,"maxId":20000,"shardIndex":0,"shardCount":3,"documentType":"PDF"}` |
| `GET` | `/api/jobs/{id}` | Estado agregado de todas las particiones |
| `POST` | `/api/jobs/{id}/restart` | Reinicia una ejecución `FAILED` o `STOPPED` |
| `GET` | `/actuator/metrics`, `/actuator/prometheus` | Métricas de Spring Batch (`spring.batch.*`) y `notifications.document.generate` |

`202 Accepted` solo significa que el job se aceptó. La entrega se mide con `writeCount` y con el conteo de Mailpit.

## Variables de entorno

| Variable | Default | Uso |
|---|---|---|
| `DB_HOST` `DB_PORT` `DB_NAME` `DB_USER` `DB_PASSWORD` | `localhost` `5432` `notifications` `postgres` `admin` | PostgreSQL |
| `DB_EXTRA_PARAMS` | vacío | Por ejemplo `?sslmode=require` en Azure |
| `DB_POOL_SIZE` | `20` | Debe superar `BATCH_MAX_THREADS` |
| `BATCH_CHUNK_SIZE` | `100` | Registros por chunk (commit + conexión SMTP) |
| `BATCH_MAX_THREADS` | `8` | Hilos para particiones |
| `BATCH_GRID_SIZE` | `4` | Particiones por defecto |
| `BATCH_MAIL_RETRY_LIMIT` | `3` | Reintentos por chunk |
| `BATCH_DOCUMENT_TYPE` | `PDF` | Documento adjunto por defecto: `PDF`, `HTML` o `NONE` |
| `MAIL_HOST` `MAIL_PORT` | `localhost` `1025` | Servidor SMTP (Mailpit) |
| `MAIL_SMTP_AUTH` `MAIL_SMTP_STARTTLS_ENABLE` `MAIL_USERNAME` `MAIL_PASSWORD` | `false` `false` | Para un SMTP real (Gmail) |
| `MAIL_FROM` `MAIL_SUBJECT` | | Remitente y asunto |

## Pruebas

`mvn -B test` (desde `batch-service/`) usa H2 y un SMTP en memoria (GreenMail), así que no necesita Docker. Incluye:
- envío de un correo por cliente repartido en 4 particiones;
- sharding entre dos ejecuciones sin solapamiento;
- **recuperación**: con el SMTP caído el job queda `FAILED`; al levantarlo, el reinicio completa los correos pendientes;
- PDF generado y adjunto a cada correo, con verificación de integridad (tabla `xref`); `NONE` sin adjunto; tipo inválido rechazado.

## Benchmark y despliegue

- Protocolo comparativo de las tres alternativas: `docs/BENCHMARK-COMPARATIVO.md` en el repositorio de Spring Cloud.
- Script: `./scripts/benchmark.sh <volumen> <gridSize> [repetición]` (`DOCUMENT_TYPE=NONE` para medir sin PDF).
- Azure Container Apps: [docs/DESPLIEGUE-AZURE.md](docs/DESPLIEGUE-AZURE.md) (paso a paso con capturas en el Word de `docs/`, evidencia en `docs/evidencias/despliegue-azure-2026-12-19/`).
- Pruebas por tamaño en Azure (500, 2000, 5000, 20000), con capturas, logs y tiempos para el benchmark: [docs/evidencias/pruebas-tamano/](docs/evidencias/pruebas-tamano/README.md). Script: `scripts/pruebas-tamano/prueba.sh <N>`; también con Insomnia: `docs/insomnia/`.
- Comparación inicial con eventos (mismos tamaños, efecto del scheduler del outbox): [COMPARACION-INICIAL-EVENTOS.md](docs/evidencias/pruebas-tamano/COMPARACION-INICIAL-EVENTOS.md).
- Resiliencia (reintentos con backoff y reinicio del job, con evidencia): [docs/RESILIENCIA.md](docs/RESILIENCIA.md).
- Limitaciones al escalar y ante caídas (réplicas, réplica que muere a mitad del job, duplicados, escalado vertical): [docs/LIMITACIONES-ESCALADO.md](docs/LIMITACIONES-ESCALADO.md).
