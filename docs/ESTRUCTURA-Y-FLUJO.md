# Estructura y flujo de batch-service

Este documento explica cómo está armado el servicio y qué pasa, paso a paso, desde que alguien lanza el job hasta
que el correo con el PDF llega a Mailpit. Los diagramas usan Mermaid (GitHub los dibuja).

## 1. Estructura del código

![Componentes de batch-service (C4)](03-componentes.png)

```
batch-service/src/main/java/.../batch_service/
├── BatchServiceApplication.java        arranque (Spring Boot + @ConfigurationPropertiesScan)
├── config/
│   └── NotificationBatchProperties     propiedades batch.* (chunk, hilos, particiones, reintentos, documento, correo)
├── controller/
│   ├── ClientController                POST /api/clients/seed, GET /api/clients/count
│   └── JobController                   POST /api/jobs/notifications, GET /api/jobs/{id}, POST /api/jobs/{id}/restart
├── service/
│   ├── ClientSeedService               genera clientes sintéticos e informa el rango de ids
│   └── NotificationJobService          arma los parámetros del job, lo lanza, consulta y reinicia
├── job/                                ── el job de Spring Batch ──
│   ├── NotificationJobConfig           solo ensambla: job, steps, chunk, reintentos, hilos y launcher
│   ├── partition/
│   │   └── ClientIdRangePartitioner    parte el rango de ids en particiones
│   ├── reader/
│   │   └── ClientRangeItemReader       lee los clientes del rango de la partición (JDBC paginado)
│   ├── processor/
│   │   ├── NotificationItemProcessor   encadena los dos processors (CompositeItemProcessor)
│   │   ├── ClientToEmailProcessor      processor 1: cliente → correo (filtra correos inválidos)
│   │   └── DocumentGenerationProcessor processor 2: genera el PDF y lo pega al correo
│   ├── writer/
│   │   └── SmtpEmailItemWriter         writer: envía el chunk por SMTP con el PDF adjunto
│   └── retry/
│       └── MailRetryBackOffPolicy      espera exponencial entre reintentos (0,5 s ×2, máx. 5 s)
├── document/
│   ├── DocumentGenerator               PDF/HTML idéntico al de la arquitectura de eventos
│   ├── DocumentType                    PDF | HTML
│   └── GeneratedDocument               id, nombre de archivo, MIME y bytes
└── dto/
    ├── Client                          fila de la tabla client (id, name, email)
    ├── EmailNotification               correo a enviar (+ documento adjunto opcional)
    ├── JobLaunchRequest                cuerpo de POST /api/jobs/notifications
    └── JobStatusResponse               estado agregado de la ejecución
```

Hay dos grupos de tablas en la base de datos (PostgreSQL, o H2 en pruebas):

| Tablas | Para qué |
|---|---|
| `client` | Los destinatarios (`schema.sql`). Es la entrada del job |
| `BATCH_JOB_INSTANCE`, `BATCH_JOB_EXECUTION`, `BATCH_JOB_EXECUTION_PARAMS`, `BATCH_STEP_EXECUTION`, `*_CONTEXT` | Metadatos de Spring Batch: qué se lanzó, con qué parámetros, cuántos registros leyó y escribió cada partición, y hasta dónde llegó. Es lo que permite reiniciar |

## 2. Flujo completo

Vista general: lanzamiento, particionado, chunk, reintento y reinicio (el detalle por componente está en el diagrama de secuencia):

![Flujo del job por chunks](01-Flujo-proceso.png)

```mermaid
sequenceDiagram
    participant C as Cliente (curl / script)
    participant API as JobController
    participant S as NotificationJobService
    participant L as asyncJobLauncher
    participant M as notificationManagerStep
    participant W as Workers (1 hilo por partición)
    participant DB as PostgreSQL
    participant SMTP as Mailpit

    C->>API: POST /api/jobs/notifications {gridSize, documentType}
    API->>S: launch(request)
    S->>DB: SELECT min(id), max(id) FROM client
    S->>L: run(job, minId, maxId, gridSize, documentType, run.id)
    L-->>API: JobExecution (STARTING)
    API-->>C: 202 Accepted {executionId}
    L->>M: ejecuta el job en otro hilo
    M->>M: ClientIdRangePartitioner divide [minId..maxId]
    par una partición por hilo
        M->>W: partition0 [a..b]
        M->>W: partition1 [b+1..c]
    end
    loop por cada chunk de batch.chunk-size clientes
        W->>DB: SELECT id,name,email WHERE id BETWEEN ... (página)
        W->>W: processor 1: arma el correo / filtra inválidos
        W->>W: processor 2: genera el PDF
        W->>SMTP: writer: send(MimeMessage...) con PDF adjunto (1 conexión)
        W->>DB: commit del avance (BATCH_STEP_EXECUTION)
    end
    C->>API: GET /api/jobs/{id}
    API-->>C: status, readCount, writeCount, correos/s
```

La API responde `202` apenas acepta el job: el envío sigue en segundo plano. Por eso el progreso se consulta con
`GET /api/jobs/{id}` y la entrega real se mide en Mailpit.

## 3. El partitioner (`ClientIdRangePartitioner`)

**Qué problema resuelve:** procesar 20.000 clientes en un solo hilo es lento, porque cada envío SMTP espera red.
El partitioner parte el trabajo en pedazos independientes que se procesan en paralelo.

**Cómo lo hace:** toma el rango de ids `[minId, maxId]` y lo divide en `gridSize` sub-rangos contiguos del mismo
tamaño (el último puede ser más corto). Cada sub-rango es una **partición**, que se guarda en su propio
`ExecutionContext` con las claves `minId` y `maxId`.

Ejemplo con 20.000 clientes (ids 1 a 20.000) y `gridSize=4`:

```
tamaño = ceil(20.000 / 4) = 5.000

partition0  ids     1 ..  5.000
partition1  ids  5.001 .. 10.000
partition2  ids 10.001 .. 15.000
partition3  ids 15.001 .. 20.000
```

Con 10 clientes y `gridSize=3` el tamaño es `ceil(10/3)=4`: particiones `1..4`, `5..8` y `9..10`.

Detalles que importan:

- **El `gridSize` viene de los parámetros del job**, no del argumento que pasa Spring Batch (que se ignora). Así se
  puede variar por ejecución en el benchmark sin reiniciar el servicio.
- **Los rangos no se solapan ni dejan huecos:** cada cliente queda exactamente en una partición. La prueba
  `ClientIdRangePartitionerTests` lo verifica.
- **Divide por rango de ids, no por cantidad de filas.** Si hay ids borrados, una partición puede quedar con menos
  registros que otra. Con los clientes sintéticos (ids consecutivos) el reparto es parejo.
- **Cada partición queda registrada en `BATCH_STEP_EXECUTION`** como `notificationWorkerStep:partitionN`, con su
  propio estado y contadores. Esa es la base del reinicio (sección 6).

## 4. La configuración del job (`NotificationJobConfig`)

`NotificationJobConfig` no contiene la lógica de lectura, procesamiento ni escritura: solo conecta las piezas
(tamaño del chunk, reintentos, hilos, lanzamiento). Cada pieza es un componente de Spring en su propio paquete
(`partition`, `reader`, `processor`, `writer`, `retry`), así que se puede leer, probar o reemplazar por separado.

```mermaid
flowchart TD
    J["notificationJob"] --> MS["notificationManagerStep<br/>(step particionado)"]
    MS -- "ClientIdRangePartitioner<br/>gridSize particiones" --> P0["notificationWorkerStep:partition0"]
    MS --> P1["notificationWorkerStep:partition1"]
    MS --> PN["... partitionN"]
    P0 --> R["ClientRangeItemReader<br/>JDBC paginado<br/>WHERE id BETWEEN minId AND maxId"]
    R --> PR1["ClientToEmailProcessor<br/>Client → EmailNotification"]
    PR1 --> PR2["DocumentGenerationProcessor<br/>genera el PDF"]
    PR2 --> WR["SmtpEmailItemWriter<br/>send(MimeMessage...) con adjunto"]
    WR --> MP[("Mailpit")]
```

Bean por bean:

| Pieza | Qué es | Por qué así |
|---|---|---|
| `notificationJob` | El job: un solo step, el manager | El job no hace trabajo; solo agrupa los steps y queda registrado en los metadatos |
| `notificationManagerStep` | Step **particionado**: pide las particiones al partitioner y lanza un worker por cada una en el `partitionTaskExecutor` | Espera a que terminen todos los workers. Si uno falla, el job queda `FAILED` |
| `notificationWorkerStep` | Step **chunk-oriented**: lee, procesa y escribe en bloques de `batch.chunk-size` | Es la plantilla que se ejecuta una vez por partición, cada una con su rango |
| `reader/ClientRangeItemReader` | `@Component @StepScope`; envuelve un `JdbcPagingItemReader` llamado `clientReader` | Lee el rango de *su* partición (`stepExecutionContext['minId'/'maxId']`), paginado y ordenado por `id`. Al paginar por clave, un reinicio sabe desde qué fila seguir (claves `clientReader.*` en el contexto del step) |
| `processor/NotificationItemProcessor` | `CompositeItemProcessor` con `@StepScope`: `ClientToEmailProcessor` (singleton) y luego `DocumentGenerationProcessor` (`@StepScope`, lee `documentType` y `run.id`) | El primero arma el correo y **filtra** los correos inválidos (devuelve `null` y cuenta en `filterCount`, sin fallar el chunk). El segundo genera el PDF según el parámetro `documentType` |
| `writer/SmtpEmailItemWriter` | `@Component`; recibe el chunk completo | Construye todos los `MimeMessage` (con el PDF adjunto en base64) y los manda en **un solo** `send(...)`: una conexión SMTP por chunk, no una por correo |
| `faultTolerant().retry(MailException)` + `retry/MailRetryBackOffPolicy` | Política de reintento del worker y su espera | Un error transitorio del SMTP reintenta el chunk hasta `batch.mail-retry-limit` veces, con espera exponencial de 0,5 s a 5 s (`MailRetryBackOffPolicy`). **No hay `skip`**: si sigue fallando, el step falla en vez de perder correos |
| `partition/ClientIdRangePartitioner` | `@Component @StepScope` | Recibe `minId`, `maxId` y `gridSize` de los `jobParameters` |
| `partitionTaskExecutor` | Pool fijo de `batch.max-threads` hilos | Es el techo real de paralelismo: con `gridSize=8` y 4 hilos, solo corren 4 particiones a la vez |
| `asyncJobLauncher` | `TaskExecutorJobLauncher` con un executor asíncrono | Hace que la API devuelva `202` de inmediato en vez de bloquearse hasta que termine el job |
| Métrica `notifications.document.generate` | `Timer` que registra `DocumentGenerationProcessor` | Tiempo de generación de cada PDF (percentiles) en `/actuator/metrics` y `/actuator/prometheus` |

**`@StepScope`** significa que Spring crea el bean cuando arranca cada step, y no al iniciar la aplicación. Eso
permite inyectarle valores que solo existen en ese momento: los parámetros del job o el rango de la partición.

### Parámetros del job

`NotificationJobService.launch` arma estos `JobParameters`:

| Parámetro | Origen | Uso |
|---|---|---|
| `minId`, `maxId` | Cuerpo de la petición, o el mínimo y máximo de la tabla `client`. Con `shardIndex`/`shardCount` se recorta a la porción de esta instancia | Rango total que reparte el partitioner |
| `gridSize` | Cuerpo de la petición, o `batch.default-grid-size` | Número de particiones |
| `documentType` | Cuerpo de la petición, o `batch.document-type` (`PDF` por defecto) | Qué documento genera el processor 2. `NONE` envía sin adjunto |
| `run.id` | UUID aleatorio | Hace única cada ejecución (Spring Batch no relanza una instancia que ya terminó) y queda impreso en el PDF como *Request ID* |

### Un chunk por dentro

```
chunk-size = 100
┌───────────────────────── transacción del chunk ──────────────────────────┐
│ reader: 100 clientes  →  processor 1 (98 válidos, 2 filtrados)           │
│                       →  processor 2 (98 PDF)                            │
│                       →  writer: 1 conexión SMTP, 98 correos con adjunto │
│ commit: BATCH_STEP_EXECUTION (read=100, filter=2, write=98)              │
└──────────────────────────────────────────────────────────────────────────┘
```

Si el `send` falla, no se hace commit: se reintenta el chunk. El PDF se vuelve a generar en cada reintento.

## 5. Escalado

### Configuración desplegada (Azure, 19-dic-2026)

| Parámetro | Valor | Qué controla |
|---|---|---|
| Contenedor | 0,5 vCPU / 1 GiB, **1 réplica** (`--min-replicas 1 --max-replicas 1`) | Igual que cada servicio de la arquitectura de eventos |
| `BATCH_GRID_SIZE` (`gridSize`) | 4 | Particiones en que se divide el rango de clientes |
| `BATCH_MAX_THREADS` | 8 | Hilos del `partitionTaskExecutor`: cuántas particiones corren a la vez |
| `BATCH_CHUNK_SIZE` | 100 | Clientes por chunk: lectura, PDF, envío y commit |
| `BATCH_MAIL_RETRY_LIMIT` | 3 | Intentos por chunk ante `MailException` (backoff 0,5 s ×2, máx. 5 s) |
| `DB_POOL_SIZE` | 20 | Conexiones a PostgreSQL; debe superar `BATCH_MAX_THREADS` (una por hilo) |
| PostgreSQL | Flexible Server B1ms, base `notifications` | Clientes y tablas `BATCH_*` (estado y reinicio) |
| Correo | Mailpit del environment (0,25 vCPU, SMTP interno `mailpit:1025`) | El mismo que usó la arquitectura de eventos |

### Dos niveles de paralelismo

| Nivel | Cómo | Quién reparte | Límite |
|---|---|---|---|
| **Dentro de una instancia** (particiones) | `gridSize` particiones en paralelo, una por hilo | Spring Batch (`ClientIdRangePartitioner` + `partitionTaskExecutor`) | CPU del contenedor, `BATCH_MAX_THREADS` y `DB_POOL_SIZE` |
| **Entre instancias** (sharding) | Cada instancia lanza el job con su `shardIndex` de `shardCount`; el servicio recorta el rango antes de partirlo (`NotificationJobService`) | Quien lanza los jobs (persona, script o scheduler) | Reparto estático; PostgreSQL compartido |

Las particiones son paralelismo vertical: varios hilos en el mismo contenedor. El job dura lo que tarda la partición
más lenta, no la suma de todas. En la prueba de 5000 clientes las 4 particiones tardaron entre 32,8 y 33,6 s y el job
33,7 s (`docs/evidencias/pruebas-tamano/5000/batch-service-console.log`).

Ejemplo de sharding con 3 instancias y 20.000 clientes: la instancia 0 procesa 1–6.667, la 1 procesa 6.668–13.334 y la
2 procesa 13.335–20.000. Cada una, a su vez, parte su porción en `gridSize` particiones.

```
batch-service-1: POST /api/jobs/notifications {"shardIndex":0,"shardCount":3,"gridSize":2}
batch-service-2: POST /api/jobs/notifications {"shardIndex":1,"shardCount":3,"gridSize":2}
batch-service-3: POST /api/jobs/notifications {"shardIndex":2,"shardCount":3,"gridSize":2}
```

### Por qué no basta con subir las réplicas

En eventos y en Spring Cloud cada notificación es una unidad independiente: al subir réplicas, Kafka o el gateway
reparten el trabajo solos. Aquí el trabajo es **un job sobre un rango de la base**:

- `POST /api/jobs/notifications` llega a una sola réplica, que procesa todo el lote; las demás quedan ociosas.
- Lanzar el mismo job en otra réplica con los mismos parámetros no reparte nada: Spring Batch lo rechaza porque esa
  instancia de job ya existe; con otros parámetros enviaría los mismos correos dos veces.
- Las particiones reparten entre **hilos del mismo contenedor**, no entre contenedores.

Por eso el despliegue usa una réplica fija, y el crecimiento horizontal se hace con instancias separadas
(`batch-service-1..3`), cada una con su shard. Son apps distintas en Container Apps porque el sharding necesita dirigir
cada petición a una instancia concreta, algo que el balanceo de réplicas de una misma app no permite.

### Limitaciones del sharding (declararlas en la comparación)

Detalle completo, incluida la caída de una instancia a mitad del job: [LIMITACIONES-ESCALADO.md](LIMITACIONES-ESCALADO.md).


- **Coordinación externa:** alguien debe lanzar cada shard y consolidar los resultados (`GET /api/jobs/{id}` en cada
  instancia).
- **Reparto estático:** si una instancia muere, su porción queda pendiente hasta que alguien la reinicie; las demás
  no la toman.
- **Cambiar el número de instancias** obliga a recalcular los rangos (`shardCount`).
- **Recurso compartido:** todas usan el mismo PostgreSQL B1ms (≈ 35 conexiones en total): con 3 instancias hay que
  bajar `DB_POOL_SIZE` a ≤ 10.

### Alternativas de Spring Batch para escalar con más instancias (no implementadas)

- **Remote partitioning:** el manager publica cada partición en un broker (Kafka, RabbitMQ) y los workers disponibles
  la toman; añadir workers sí reparte el trabajo automáticamente.
- **Remote chunking:** el manager lee y envía los chunks por el broker; los workers procesan y escriben.

Ambas requieren un broker de mensajería, lo que acerca esta alternativa a la arquitectura de eventos. Se dejaron fuera
para que la comparación muestre el modelo por lotes en su forma más simple.

### Resumen para la comparación

| | Eventos (Kafka) | Spring Cloud (síncrono) | Spring Batch |
|---|---|---|---|
| Unidad de trabajo | Un mensaje por notificación | Una petición HTTP por notificación | Un job por lote (rango de clientes) |
| Paralelismo principal | Entre instancias (consumidores) | Entre instancias (réplicas) | Dentro de la instancia (particiones e hilos) |
| Escalar horizontalmente | Subir consumidores: Kafka reparte | Subir réplicas: gateway/Eureka reparte | Sharding manual entre instancias, o remote partitioning con broker |
| Coordinación del reparto | Automática | Automática | Externa |
| Fortaleza | Elasticidad y desacople | Simplicidad y respuesta inmediata | Reinicio desde el último chunk y consistencia del lote |

## 6. Fallos y reinicio

```mermaid
stateDiagram-v2
    [*] --> STARTED: POST /api/jobs/notifications
    STARTED --> COMPLETED: todas las particiones terminan
    STARTED --> FAILED: el SMTP sigue caído tras los reintentos
    FAILED --> STARTED: POST /api/jobs/{id}/restart (mismos parámetros)
    COMPLETED --> [*]
```

1. El SMTP cae: el writer lanza `MailException` y el chunk se reintenta con backoff.
2. Si sigue caído al agotar `batch.mail-retry-limit`, esa partición queda `FAILED`, y con ella el job.
3. `POST /api/jobs/{id}/restart` relanza la **misma** instancia con los mismos parámetros (incluido `documentType`).
   Spring Batch salta las particiones `COMPLETED` y retoma las otras **desde su último chunk confirmado**.

**Semántica de entrega: al menos una vez.** Si el SMTP aceptó algunos correos de un chunk y luego falló, al
reintentar ese chunk se reenvían. Los duplicados quedan acotados a un chunk por partición. La prueba
`failsWhenSmtpIsDownAndRestartResumesPendingPartitions` reproduce este escenario.

## 7. El documento adjunto

`DocumentGenerator` es el mismo de la arquitectura de eventos (`ContentGeneratorImpl` de generator-service) y del
notification-service de Spring Cloud: un PDF 1.4 de una página escrito a mano, sin librerías, con el id del
documento, el correo del cliente, la fecha y el `run.id`. Así las tres arquitecturas hacen el mismo trabajo por
notificación, y lo que cambia es dónde ocurre:

| Arquitectura | Dónde se genera el PDF |
|---|---|
| Eventos | generator-service, un microservicio aparte comunicado por Kafka |
| Spring Cloud | notification-service, dentro de la petición HTTP |
| **Spring Batch** | `DocumentGenerationProcessor`, dentro del chunk, antes del envío |

El adjunto se envía con `Content-Transfer-Encoding: base64` forzado. El PDF es ASCII puro, y si viajara como texto
el SMTP convertiría los saltos de línea a CRLF y descuadraría su tabla `xref`: llegaría corrupto. La prueba
`generatesPdfAndSendsItAsAttachment` verifica que cada PDF llegue íntegro.
