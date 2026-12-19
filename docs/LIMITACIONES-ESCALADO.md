# Limitaciones de Spring Batch al escalar y ante caídas

Qué le pasa a batch-service, con el diseño actual, cuando se suben réplicas, cuando el contenedor muere a mitad de un
job o cuando se lanza más de una vez el mismo trabajo. Cada punto indica el comportamiento, la causa en el código y
cómo se recupera. Complementa `docs/RESILIENCIA.md` (fallos del SMTP, reintentos y reinicio) y
`docs/ESTRUCTURA-Y-FLUJO.md` §5 (particiones y sharding).

## Resumen

| Situación | Qué pasa | ¿Se pierde el avance? | ¿Estado inconsistente? | Recuperación |
|---|---|---|---|---|
| Subir réplicas de la misma app | Solo la réplica que recibe el `POST` trabaja; las demás quedan ociosas | No | No | Ninguna (no mejora el tiempo) |
| Lanzar dos veces el mismo lote | Dos jobs distintos envían los mismos correos | No | **Sí: correos duplicados** | No se puede deshacer un envío |
| El SMTP falla más de 3 veces seguidas | El job termina `FAILED` | No: lo confirmado queda guardado | No | `POST /api/jobs/{id}/restart` (automático en la lógica) |
| La réplica muere a mitad del job (escalado, despliegue, OOM, reinicio de ACA) | La ejecución queda en `STARTED` para siempre | No: lo confirmado queda guardado | **Sí: `STARTED` huérfano** | Marcarla como fallida a mano y reiniciar |
| El chunk en curso se envió pero no se confirmó | Al reiniciar se reenvía ese chunk | No | **Duplicados acotados a 1 chunk (100) por partición** | No se puede evitar con el diseño actual |
| Cambiar los clientes (seed) con un job a medias | El reinicio usa el rango viejo sobre datos nuevos | — | **Sí** | Relanzar un job nuevo |
| Más instancias para ir más rápido | Solo con sharding manual (apps separadas) | — | — | Coordinación externa |

**No hay que empezar todo de cero tras una caída:** el reinicio retoma cada partición desde su último chunk
confirmado y salta las particiones `COMPLETED`. Lo que sí puede ocurrir es un estado `STARTED` huérfano que bloquea
el reinicio hasta corregirlo, y el reenvío de un chunk.

## 1. Subir réplicas no reparte el trabajo

En Container Apps, varias réplicas de una app comparten URL y el balanceador reparte **peticiones HTTP**. El job no
es una petición: `POST /api/jobs/notifications` lo lanza en segundo plano (`asyncJobLauncher`) dentro de la réplica
que recibió la petición, y esa réplica procesa todo el rango con sus particiones (hilos locales).

- Las demás réplicas no envían correos; el tiempo del lote no baja y se paga más CPU.
- `GET /api/jobs/{id}` funciona desde cualquier réplica, porque el estado se lee de las tablas `BATCH_*` compartidas.
- Las particiones (`gridSize`) reparten el trabajo entre **hilos del mismo contenedor**, no entre contenedores.

Por eso el despliegue fija `--min-replicas 1 --max-replicas 1`.

## 2. Lanzar dos veces el mismo lote duplica correos

`NotificationJobService.launch` añade un `run.id` aleatorio a los parámetros, así que cada `POST` crea una
instancia de job nueva aunque el rango sea el mismo. Spring Batch no lo detecta como repetido. Con una réplica o con
varias, dos lanzamientos envían dos veces cada correo; con varias réplicas, además, en paralelo y compitiendo por la
base. (En el despliegue del 19-dic, los jobs 1 y 2 enviaron cada uno los mismos 100 correos.)

No hay un control de idempotencia por cliente (por ejemplo, una tabla de "enviado"): el diseño confía en que el
operador lance cada lote una vez y use `restart` para reanudar.

## 3. Si la réplica muere a mitad del job

Causas posibles en Container Apps: escalado hacia abajo (`min-replicas 0` o reglas de autoescalado, que miran el
tráfico HTTP y no saben que hay un job corriendo), un despliegue de revisión nueva, falta de memoria, o un reinicio
de la plataforma. Container Apps envía `SIGTERM` y, si el proceso no termina en el período de gracia, lo mata.

Qué queda en la base:

| Tabla | Estado |
|---|---|
| `BATCH_JOB_EXECUTION` | `STATUS = STARTED`, sin `END_TIME`: nadie lo actualiza porque el proceso murió |
| `BATCH_STEP_EXECUTION` (cada partición) | `COMPLETED` las que terminaron; `STARTED` las que estaban en curso, con `WRITE_COUNT` = lo confirmado |
| `BATCH_STEP_EXECUTION_CONTEXT` | La posición del reader (`clientReader.*`) al último commit de cada partición |

Consecuencias:

- **El avance no se pierde.** Todo chunk confirmado queda registrado, y el contexto guarda dónde iba cada partición.
- **El job queda huérfano en `STARTED`.** `GET /api/jobs/{id}` lo muestra como `STARTED` indefinidamente.
- **El reinicio está bloqueado:** `restart` solo acepta `FAILED` o `STOPPED`, y Spring Batch no permite relanzar
  una instancia con una ejecución que considera en curso (`JobExecutionAlreadyRunningException`).
- **El chunk que estaba a medias:** si el writer ya había entregado parte o todos sus correos al SMTP pero el commit
  no llegó, al reiniciar ese chunk se procesa de nuevo y esos correos se reenvían (**entrega al menos una vez**).
  Como máximo, un chunk (100 correos) por partición en curso.

Recuperación (no hay endpoint para esto; se hace en la base, con el servicio sin ese job corriendo):

```sql
-- 1. Marcar como fallidos los steps y el job que quedaron en STARTED
UPDATE batch_step_execution SET status = 'FAILED', exit_code = 'FAILED', end_time = now()
 WHERE job_execution_id = <id> AND status = 'STARTED';
UPDATE batch_job_execution  SET status = 'FAILED', exit_code = 'FAILED', end_time = now()
 WHERE job_execution_id = <id> AND status = 'STARTED';
```

```bash
# 2. Reiniciar: retoma desde el último chunk confirmado de cada partición y salta las COMPLETED
curl -X POST $B/api/jobs/<id>/restart
```

## 4. El reinicio depende de que los datos no cambien

El rango (`minId`, `maxId`) se calcula al lanzar y queda como parámetro; el reinicio reutiliza esos parámetros. Si
entre la caída y el reinicio se vuelve a sembrar (`seed?reset=true` borra y recrea la tabla `client`), el reinicio
recorre el rango viejo sobre clientes nuevos: correos a destinatarios distintos de los originales o rangos vacíos.
Lo mismo ocurre si se siembra desde otra réplica mientras un job está corriendo: el reader pierde los clientes que
aún no leyó.

## 5. Recursos compartidos al sumar instancias

- **Conexiones a PostgreSQL:** cada instancia abre un pool de `DB_POOL_SIZE` (20) y Hikari lo llena al arrancar. El
  servidor B1ms admite alrededor de 50 conexiones, con algunas reservadas por Azure: con 3 instancias (60
  conexiones) la tercera no arranca o falla con *too many connections*. Hay que bajar `DB_POOL_SIZE` a ≤ 10.
- **Una sola base para el estado:** todas las instancias escriben su avance en las mismas tablas `BATCH_*`; la base
  pasa a ser el límite y el punto único de falla.
- **El SMTP (Mailpit, 0,25 vCPU)** recibe el envío de todas las instancias.

## 6. Escalar con el diseño actual

| Tipo | ¿Funciona? | Cómo | Límite |
|---|---|---|---|
| **Vertical** | Sí, sin cambios de código | Más vCPU/memoria al contenedor, más hilos (`BATCH_MAX_THREADS`) y particiones (`gridSize`), pool acorde (`DB_POOL_SIZE`) | El tamaño máximo del contenedor (en Container Apps de consumo, 4 vCPU / 8 GiB), la base y el SMTP |
| **Horizontal con réplicas** | No | — | Ver §1 |
| **Horizontal con sharding** | Sí, con coordinación manual | Apps separadas `batch-service-1..N`, cada una lanzada con `{"shardIndex":i,"shardCount":N}` | Reparto estático; si una instancia cae, su porción espera a que alguien la reinicie (§3); cambiar N obliga a recalcular los rangos; recursos compartidos (§5) |

Las pruebas por tamaño muestran el techo de una instancia de 0,5 vCPU: el throughput se estabiliza en ~150 correos/s
desde 5000 clientes (`docs/evidencias/pruebas-tamano/README.md`).

### El límite es del diseño, no del framework

Spring Batch sí ofrece escalado horizontal:

- **Remote partitioning:** el manager publica cada partición en un broker (Kafka, RabbitMQ) y cualquier worker la
  toma; añadir workers reparte el trabajo.
- **Remote chunking:** el manager lee y los workers procesan y escriben los chunks que reciben por el broker.
- **Spring Cloud Task / Data Flow (`DeployerPartitionHandler`):** lanza cada partición como un contenedor o pod
  aparte.

Los tres necesitan infraestructura adicional (un broker o una plataforma de despliegue) y mantienen un **coordinador
central por job**: el manager decide el reparto al inicio, sobre un trabajo finito y conocido de antemano. Añadir
instancias a mitad de un job no lo acelera, porque sus particiones ya están asignadas. Por eso, aun con esos
mecanismos, el escalado de un proceso por lotes no es elástico como el de un consumidor de eventos.

### Conclusión

Con el diseño implementado, la alternativa Spring Batch escala de forma vertical (más CPU, hilos y particiones dentro
de una instancia) y horizontal solo mediante *sharding* coordinado manualmente. El framework ofrece escalado
horizontal mediante *remote partitioning* o *remote chunking*, pero requiere un broker de mensajería y mantiene un
coordinador central por job; por ello su escalado no es elástico como el de la arquitectura basada en eventos, donde
añadir consumidores redistribuye la carga automáticamente.

## 7. Qué haría falta para escalar y recuperarse sin intervención

| Problema | Solución en Spring Batch o en el diseño |
|---|---|
| Réplicas que no reparten trabajo | **Remote partitioning**: el manager publica cada partición en un broker (Kafka, RabbitMQ) y cualquier worker la toma. Requiere broker |
| `STARTED` huérfano tras una caída | Al arrancar, detectar ejecuciones `STARTED` sin proceso vivo y marcarlas `FAILED` (`JobOperator`/`JobRepository`), o un endpoint de "abandonar"; luego reinicio automático |
| Reinicio manual | Un scheduler que reintente los jobs `FAILED` |
| Duplicados del chunk en curso o por doble lanzamiento | Idempotencia por cliente: registrar cada envío (tabla con clave única por cliente y lote) y no reenviar lo ya registrado |
| Datos que cambian bajo un job | Congelar el lote: copiar los destinatarios a una tabla del job al lanzarlo, o impedir el `seed` con jobs en curso |
| Escalado automático que mata jobs | Réplicas fijas para el manager, o workers sin estado (remote partitioning) que puedan morir sin bloquear el job |

Ninguna está implementada: el MVP muestra el modelo por lotes en su forma más simple, y estas limitaciones forman
parte de la comparación con las arquitecturas de eventos y Spring Cloud.
