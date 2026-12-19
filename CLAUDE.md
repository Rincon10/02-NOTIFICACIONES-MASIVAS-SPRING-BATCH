# CLAUDE.md

Alternativa **procesamiento por lotes (Spring Batch)** del sistema de notificaciones masivas (tesis de maestría).
Hermanos: `01-NOTIFICACIONES-MASIVAS-SPRING-CLOUD` (síncrona) y `DOCUMENT-NOTIFICATION-SYSTEM` (eventos).

## Build y pruebas (sin Docker)
- Java 21 + Maven, proyecto en `batch-service/`: `cd batch-service && mvn -B test`.
- Las pruebas usan el perfil `h2` y GreenMail (SMTP en memoria): no necesitan PostgreSQL, Docker ni Mailpit.
- Ejecutar sin Docker: `SPRING_PROFILES_ACTIVE=h2 java -jar target/batch-service-0.0.1-SNAPSHOT.jar` (necesita un SMTP en `MAIL_HOST:MAIL_PORT`).

## Piezas clave
- `job/NotificationJobConfig`: solo ensambla job → manager step particionado → worker step chunk. Las piezas son
  componentes en subpaquetes: `reader/ClientRangeItemReader` (JDBC paginado), `processor/NotificationItemProcessor`
  [ClientToEmailProcessor → DocumentGenerationProcessor], `writer/SmtpEmailItemWriter` (SMTP con PDF adjunto),
  `retry/MailRetryBackOffPolicy` y `partition/ClientIdRangePartitioner`. No volver a definirlas dentro del JobConfig.
- El reader conserva el nombre `clientReader`: es el prefijo de su estado en BATCH_STEP_EXECUTION_CONTEXT y el
  reinicio de ejecuciones anteriores depende de él.
- `document/DocumentGenerator`: mismo PDF que la arquitectura de eventos. Parámetro del job `documentType` (PDF|HTML|NONE).
  No quitar el base64 forzado del adjunto en `SmtpEmailItemWriter`: sin él el PDF llega corrupto.
- Flujo y explicación de cada bean: `docs/ESTRUCTURA-Y-FLUJO.md`.
- `job/partition/ClientIdRangePartitioner`: divide [minId, maxId] en `gridSize` rangos (parámetros del job).
- `service/NotificationJobService`: lanzamiento asíncrono, estado agregado de las particiones, reinicio y sharding (`shardIndex`/`shardCount`).
- Entrega al menos una vez: un reintento de chunk reenvía los correos de ese chunk. No se usa skip para fallos SMTP, a propósito.

## Resiliencia
- Reintentos, backoff y reinicio explicados con evidencia en `docs/RESILIENCIA.md` (`docs/evidencias/reintentos/`,
  herramientas en `scripts/resiliencia/`). Si cambias el retry o el backoff, actualiza ese documento.

## Benchmark
- `docker compose up --build -d` y luego `./scripts/benchmark.sh <volumen> <gridSize> [rep]` (requiere python).
- Mailpit: conteo con `GET :8025/api/v1/messages?limit=1` → `total`; vaciar con `DELETE /api/v1/messages`.

## Convenciones
- Commits solo a nombre del autor (Ivan Camilo Rincon), sin líneas Co-Authored-By.
- Documentación en español.
