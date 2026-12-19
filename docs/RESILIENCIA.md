# Resiliencia: reintentos con backoff y reinicio del job

Spring Batch ofrece dos mecanismos que esta alternativa usa frente a un fallo del servidor de correo:

1. **Retry con backoff exponencial**, para fallos transitorios: el chunk se reintenta tras una espera que crece.
2. **Checkpoint y reinicio**, para fallos persistentes: el job falla sin perder nada y, al relanzarlo, continúa
   desde el último chunk confirmado.

Los dos ya están en el MVP (no son una demo aparte). Este documento explica cómo funcionan y deja la evidencia de
que funcionan.

## 1. Retry con backoff exponencial

### Configuración
La espera vive en su propia clase, `batch-service/.../job/retry/MailRetryBackOffPolicy.java`:

```java
@Component
public class MailRetryBackOffPolicy extends ExponentialBackOffPolicy {
    public static final long INITIAL_INTERVAL_MS = 500;   // primera espera: 0,5 s
    public static final double MULTIPLIER = 2.0;          // cada espera duplica la anterior: 0,5 s, 1 s, 2 s, 4 s...
    public static final long MAX_INTERVAL_MS = 5000;      // nunca más de 5 s
    ...
}
```

`batch-service/.../job/NotificationJobConfig.java` la conecta al worker step:

```java
.faultTolerant()
.retry(MailException.class)                  // solo se reintentan los errores de correo
.retryLimit(properties.mailRetryLimit())     // 3 intentos en total (BATCH_MAIL_RETRY_LIMIT)
.backOffPolicy(backOffPolicy)                // MailRetryBackOffPolicy
// sin .skip(): si se agotan los reintentos el step falla, no se descartan correos
```

`MailRetryBackOffPolicyTests` verifica la secuencia de esperas: 0,5 s, 1 s, 2 s, 4 s, 5 s y 5 s.

### Qué pasa cuando el envío falla
1. El writer intenta enviar el chunk por SMTP.
2. El servidor responde `421 Service not available` y JavaMail lanza `MailSendException` (una `MailException`).
3. Spring Batch hace **rollback** de la transacción del chunk: no se registra ningún avance.
4. Espera según el backoff y **vuelve a procesar el chunk**: los processors corren otra vez, se regenera el PDF y se
   reintenta el envío.
5. Si se agota `retryLimit`, la excepción pasa a ser **fatal**: el step y el job terminan `FAILED` (sigue la sección 2).

### Evidencia: escenario A (el SMTP rechaza las 2 primeras conexiones)

`evidencias/reintentos/A-smtp-intermitente.log`:

| Hora | Conexión | Resultado | Espera desde el intento anterior |
|---|---|---|---|
| 19:08:40.165 | 1 | rechazada (421) | — |
| 19:08:40.714 | 2 | rechazada (421) | **0,55 s** (backoff de 500 ms) |
| 19:08:41.768 | 3 | aceptada | **1,05 s** (backoff de 1.000 ms, el doble) |

`A-extracto-reintentos.txt` lo muestra desde dentro de Spring Batch y Spring Retry: `Sleeping for 500`,
`Retry: count=1`, `Sleeping for 1000`, `Retry: count=2`, y el job `completed`.

`resultados-jobs.txt`: job **COMPLETED**, `writeCount=10`, **`rollbackCount=2`** (los dos intentos deshechos).
Mailpit: **10 correos, 10 destinatarios únicos, 10 PDF íntegros**. El fallo transitorio no se nota en el resultado.

## 2. Checkpoint y reinicio

### Cómo funciona
En cada commit de chunk, el avance (por ejemplo, el último cliente leído de la partición) queda en las tablas de
Spring Batch (`BATCH_STEP_EXECUTION` y su contexto). Si el job falla, `POST /api/jobs/{id}/restart` lo relanza con
los **mismos parámetros**, y Spring Batch salta lo ya confirmado y procesa solo lo pendiente.

### Evidencia: escenario B (el SMTP falla 3 veces, igual al límite de reintentos)

`evidencias/reintentos/B-smtp-intermitente.log`:

| Hora | Conexión | Resultado | Qué estaba pasando |
|---|---|---|---|
| 19:09:10.976 | 1 | rechazada | Job 2, intento 1 |
| 19:09:11.506 | 2 | rechazada | Job 2, intento 2 (tras 0,5 s) |
| 19:09:12.558 | 3 | rechazada | Job 2, intento 3 (tras 1 s): reintentos agotados → **FAILED** |
| 19:09:13.067 | 4 | aceptada | **Reinicio** (ejecución 3) |

`B-extracto-reintentos.txt`: `Rethrow in retry for policy: count=3`, `Handled fatal exception`,
`Encountered an error executing step`; luego `launched` de la ejecución 3, que termina `completed`.

`resultados-jobs.txt`:
- Job 2: **FAILED**, `writeCount=0`. Mailpit: **0 correos**. No se envió nada a medias y los 10 quedaron pendientes.
- `POST /api/jobs/2/restart` → ejecución 3: **COMPLETED**, `writeCount=10`. Mailpit: **10 correos, 10 PDF íntegros**.

## 3. Evidencia en Azure: dónde se ve la lógica de resiliencia

Las pruebas por tamaño en Azure (`evidencias/pruebas-tamano/`) no inyectan fallos: muestran la lógica funcionando en
el caso normal, a escala, y dejan los datos con los que se reiniciaría un job.

| Qué demuestra | Archivo |
|---|---|
| Cada chunk se confirmó sin reintentos (`rollbackCount` 0) y se escribió lo mismo que se leyó, en 500, 2000, 5000 y 20000 clientes | [`500/06-estado-job.json`](evidencias/pruebas-tamano/500/06-estado-job.json), [`2000/06-estado-job.json`](evidencias/pruebas-tamano/2000/06-estado-job.json), [`5000/06-estado-job.json`](evidencias/pruebas-tamano/5000/06-estado-job.json), [`20000/06-estado-job.json`](evidencias/pruebas-tamano/20000/06-estado-job.json) |
| El avance se confirma por chunks de 100: `writeCount` crece de a cientos y nunca retrocede | [`20000/05-sondeo.txt`](evidencias/pruebas-tamano/20000/05-sondeo.txt) |
| Cada partición es un step con su propio estado (la base del reinicio por partición) y todas terminan | [`20000/batch-service-console.log`](evidencias/pruebas-tamano/20000/batch-service-console.log) (`notificationWorkerStep:partition0..3 executed in …`) |
| Entrega final igual a lo procesado: ningún correo perdido ni rechazado | [`20000/07-mailpit-despues.json`](evidencias/pruebas-tamano/20000/07-mailpit-despues.json) (`SMTPAccepted`, `SMTPRejected` 0), [`20000/capturas/mailpit-20000.png`](evidencias/pruebas-tamano/20000/capturas/mailpit-20000.png) |
| Configuración de reintentos desplegada (`BATCH_MAIL_RETRY_LIMIT=3`) | [`despliegue-azure-2026-12-19/batch-service-config.json`](evidencias/despliegue-azure-2026-12-19/batch-service-config.json) |

Los fallos (reintento con backoff, `FAILED` sin pérdidas y reinicio) se demuestran en los escenarios A y B, en local,
con un SMTP que falla a propósito: [`evidencias/reintentos/`](evidencias/reintentos/) y
[`tras-refactor-2026-12-19/`](evidencias/reintentos/tras-refactor-2026-12-19/).

## Limitaciones (declararlas)
Detalle de qué pasa al subir réplicas, si la instancia muere a mitad del job y cómo recuperarlo: [LIMITACIONES-ESCALADO.md](LIMITACIONES-ESCALADO.md).

- **Al menos una vez.** Si el SMTP aceptó parte de un chunk y después falló, el reintento reenvía esos correos. Los
  duplicados quedan acotados a un chunk por partición. En esta prueba no hubo, porque el SMTP rechazaba la conexión
  antes de aceptar ningún correo.
- **El reinicio no es automático.** Lo hace una persona o un scheduler.
- **Una instancia que muere** (en lugar de fallar) deja la ejecución en `STARTED`, y el reinicio no la acepta hasta
  marcarla como fallida.
- **Los reintentos cubren fallos de segundos.** Con 3 intentos la espera total es ≈ 1,5 s. Un SMTP caído más tiempo
  hace fallar el job, que espera al reinicio. Por diseño no hay *skip*, para no perder correos.
- Prueba local (H2, una partición, 10 clientes), con una ejecución por escenario: muestra el **comportamiento**, no
  el rendimiento.

## Archivos de evidencia (`docs/evidencias/reintentos/`)

Hay dos ejecuciones. La primera (escenarios A y B) es anterior a separar el reader, los processors, el writer y el
backoff del `NotificationJobConfig`. La segunda (`tras-refactor-2026-12-19/`) repite las pruebas con esa estructura y
agrega un envío normal de 200 clientes en 4 particiones. Los resultados coinciden: mismas esperas de 0,5 s y 1 s,
mismo `FAILED` sin pérdidas y mismo reinicio completo.


| Archivo | Contenido |
|---|---|
| `A-smtp-intermitente.log` / `B-smtp-intermitente.log` | Cada conexión al SMTP con su hora: muestran el backoff y el reinicio |
| `A-extracto-reintentos.txt` / `B-extracto-reintentos.txt` | Líneas clave de Spring Batch y Spring Retry de cada escenario |
| `resultados-jobs.txt` | Estado de cada job (`GET /api/jobs/{id}`) y conteo de Mailpit |
| `batch-service-escenarios-A-y-B.log` | Log completo de batch-service con DEBUG de reintentos (usuario y equipo anonimizados) |
| `tras-refactor-2026-12-19/resultados.txt` | Segunda ejecución: estado de los 4 jobs, tiempos del SMTP y conteo de Mailpit |
| `tras-refactor-2026-12-19/1-envio-normal-smtp.log` | Envío normal: 4 conexiones, una por partición |
| `tras-refactor-2026-12-19/2-fallo-transitorio-smtp.log` | 2 rechazos y la conexión aceptada (+0,53 s y +1,02 s) |
| `tras-refactor-2026-12-19/3-fallo-y-reinicio-smtp.log` | 3 rechazos (job `FAILED`) y la conexión del reinicio |
| `tras-refactor-2026-12-19/batch-service.log` | Log del servicio de esa ejecución (usuario anonimizado) |

## Reproducir

Requisitos: Java 21, Maven y Python 3. Desde la raíz del repo, cada servicio en una terminal:

```bash
(cd batch-service && mvn -B -q package -DskipTests)
python scripts/resiliencia/mailpit_simulado.py                    # SMTP 1025, API 8025 (valida cada PDF)
python scripts/resiliencia/smtp_intermitente.py --fallar-primeras 2   # escenario A; usar 3 para el escenario B
java -jar batch-service/target/batch-service-0.0.1-SNAPSHOT.jar \
     --spring.profiles.active=h2 --spring.mail.port=2525 \
     --logging.level.org.springframework.retry=DEBUG \
     --logging.level.org.springframework.batch.core.step.item=DEBUG

curl -X POST "localhost:8081/api/clients/seed?count=10&reset=true"
curl -X POST localhost:8081/api/jobs/notifications -H 'Content-Type: application/json' -d '{"gridSize":1}'
curl localhost:8081/api/jobs/1                    # escenario B: queda FAILED; luego
curl -X POST localhost:8081/api/jobs/1/restart
curl localhost:8025/api/v1/info                   # correos y PDF recibidos
```

## Relación con las otras arquitecturas

| Mismo fallo (el SMTP cae) | Spring Batch | Spring Cloud + Circuit Breaker | Eventos (Kafka + Outbox) |
|---|---|---|---|
| Fallo breve | **Lo absorbe** con reintentos y backoff | Fallan las peticiones de ese momento | Lo absorbe: el evento espera en el bróker |
| Fallo largo | Job `FAILED` **sin perder nada**; el reinicio completa | Corta rápido, pero las notificaciones se pierden | Los eventos esperan hasta que el SMTP vuelve |
| ¿Quién recupera lo pendiente? | Reinicio manual o programado | Nadie: depende del cliente | El propio sistema |

La evidencia del Circuit Breaker está en el repo `01-NOTIFICACIONES-MASIVAS-SPRING-CLOUD`, en `docs/RESILIENCIA.md`.
