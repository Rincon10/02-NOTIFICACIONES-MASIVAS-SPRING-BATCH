# Comparación inicial: Spring Batch vs. eventos (una instancia)

Primera comparación con los mismos tamaños (500, 2000, 5000 y 20000 notificaciones con PDF) y el mismo Mailpit en
Azure Container Apps (Central US). Es **inicial**: una corrida por tamaño en cada arquitectura y condiciones que no
son idénticas (ver *Diferencias que hay que declarar*). Sirve para ver órdenes de magnitud y el porqué, no para
afirmar un ganador.

- **Spring Batch:** 1 instancia de batch-service, 19-dic-2026. Datos: esta carpeta ([README](README.md)).
- **Eventos:** topología 1-1-1 (una réplica de document, generator y notification), 13-sep-2026. Datos:
  `DOCUMENT-NOTIFICATION-SYSTEM/docs/jmeter/escalera/configuracion-servicios/1-1-1/README.md` y `escalera.csv`.

## Qué se mide en cada una

| | Eventos | Spring Batch |
|---|---|---|
| Entrada | JMeter envía N `POST /documents` (una petición por notificación) desde un PC cliente | Un `POST /api/jobs/notifications`; los N clientes ya están en la base (seed previo) |
| Camino de cada notificación | document-service → outbox → Kafka → generator-service (PDF) → Kafka → document-service → outbox → Kafka → notification-service → SMTP | Reader JDBC → processor (correo + PDF) → writer SMTP, en el mismo proceso, por chunks de 100 |
| Tiempo comparable | **Total**: del primer `POST` al último correo en Mailpit (JMeter + drenaje) | **Punta a punta**: del `POST` a ver `COMPLETED` (los correos ya están en Mailpit: el writer envía antes del commit) |

## Resultados

| Tamaño | Eventos 1-1-1: total (primer POST → último correo) | Spring Batch: punta a punta | Spring Batch: duración del job | Correos eventos | Correos batch |
|---|---|---|---|---|---|
| 500 | 113 s (JMeter 35 s + drenaje 78 s) | **7,4 s** | 4,85 s | 500 / 500 | 500 / 500 |
| 2000 | 222 s hasta 1.998 (2 perdidas) ¹ | **16,0 s** | 14,18 s | 1.998 / 2.000 | 2.000 / 2.000 |
| 5000 | 232 s (JMeter 119 s + drenaje 113 s) | **36,8 s** | 33,70 s | 5.000 / 5.000 | 5.000 / 5.000 |
| 20000 | no completó en 1-1-1 (pipeline bloqueado por conectividad con Kafka) ²; 3-6-6: 391 s | **133,9 s** | 131,27 s | 8.318 / 20.000 (1-1-1) | 20.000 / 20.000 |

| Ritmo de entrega a Mailpit | Eventos 1-1-1 | Spring Batch |
|---|---|---|
| 500 | ~6 correos/s en el drenaje (dominado por el tick del scheduler) | 103 correos/s |
| 5000 | ~38 correos/s en el drenaje | 148 correos/s |
| 20000 | ~40 correos/s a ráfagas (1-1-1) | 152 correos/s |

¹ Dos sagas quedaron en `PENDING` por una `ObjectOptimisticLockingFailureException` tragada en document-service.
² Detenida a los 12 min con 8.318 correos: el API aceptó 20.000/20.000, pero document-service perdió conectividad con
los brokers de Confluent. En 2-2-2 llegó a 19.998 (379 s) y en 3-6-6 completó los 20.000 en 391 s.

## El scheduler del outbox en eventos (por qué pesa tanto en 500)

Eventos usa el patrón *transactional outbox*: cada servicio guarda el mensaje en su tabla de outbox y un `@Scheduled`
lo publica a Kafka cada cierto tiempo. El intervalo es `OUTBOX_SCHEDULER_FIXED_RATE`:

| Servicio | Scheduler | Valor por defecto en el código | Valor en la corrida 1-1-1 |
|---|---|---|---|
| document-service | `GeneratorOutboxScheduler`, `NotificationOutboxScheduler` (`fixedDelay`) | 10.000 ms | **30.000 ms** |
| generator-service | `DocumentOutboxScheduler` (`fixedRate`) | 10.000 ms | **30.000 ms** |
| notification-service | `DocumentOutboxScheduler` (`fixedRate`) | 10.000 ms | 10.000 ms (por defecto) |

Una notificación atraviesa varios outbox (document → generator, la respuesta de generator, y document → notification),
y en cada salto puede esperar hasta un tick completo antes de publicarse. Con ticks de 30 s, el piso de latencia de
una sola notificación es de decenas de segundos aunque el sistema esté ocioso. Por eso, en 500, eventos tarda 113 s
y su ritmo de drenaje (~6 correos/s) mide sobre todo la espera de los ticks, no la capacidad. En tamaños grandes el
efecto se diluye porque cada tick publica un lote grande de mensajes.

Spring Batch no tiene ese piso: no hay mensajería entre servicios ni publicación diferida; el job empieza a enviar
en cuanto se lanza.

Para una comparación más justa en latencia, eventos debería repetirse con un intervalo menor (por ejemplo
`OUTBOX_SCHEDULER_FIXED_RATE=1000`) y declarar ese valor; el throughput sostenido de los tamaños grandes cambia
menos que el de 500.

## Diferencias que hay que declarar

| | Eventos (1-1-1, sep-2026) | Spring Batch (dic-2026) |
|---|---|---|
| CPU total de la aplicación | 4 servicios × 0,5 vCPU (document, generator, notification, customer) | 1 servicio × 0,5 vCPU |
| PostgreSQL | `Standard_B4ms` | `Standard_B1ms` (más pequeño) |
| Mensajería | Kafka en Confluent Cloud (red externa) | Ninguna |
| Scheduler | Outbox cada 30 s (document, generator) y 10 s (notification) | No aplica |
| Ingreso de la carga | N peticiones HTTP desde un PC en Wi-Fi (JMeter) | 1 petición; los clientes ya están en la base |
| Límite de envío | Rate limiter de 100 correos/s en notification-service | Sin limitador |
| Correo | Mailpit del environment, 0,25 vCPU | El mismo Mailpit |
| PDF | Mismo generador de documentos | Mismo generador de documentos |
| Repeticiones | 1 por tamaño | 1 por tamaño |

## Lectura

- **Para un lote conocido de antemano, Spring Batch entrega mucho antes:** de 15× (500) a ~6× (5000) más rápido
  de punta a punta, con la mitad de recursos y una base más pequeña. La razón principal no es la "velocidad" del
  código, sino que no hay saltos asíncronos ni ticks de outbox: lee, genera y envía en el mismo proceso.
- **Eventos mide otra cosa además de la entrega:** absorbe N peticiones individuales a ~90 req/s con p95 < 310 ms y
  las procesa de forma desacoplada; Batch no tiene ese modo de ingreso (la carga ya está en la base).
- **Completitud:** Batch entregó el 100 % en los cuatro tamaños sin duplicados; eventos 1-1-1 perdió 2 de 2000 por
  un bug de concurrencia y no completó 20000 por conectividad con Kafka (sí lo hizo en 3-6-6).
- **Escalado:** eventos mejora al subir réplicas (20000 completo en 3-6-6); Batch con una instancia ya se estabiliza
  en ~150 correos/s y para crecer necesita sharding manual (`docs/ESTRUCTURA-Y-FLUJO.md` §5).

## Pendiente para la comparación final

1. Repetir eventos con el mismo PostgreSQL (B1ms) o Batch con B4ms.
2. Fijar y declarar `OUTBOX_SCHEDULER_FIXED_RATE` (p. ej. 1 s) para medir eventos sin el piso de los ticks.
3. Varias repeticiones por tamaño (media y desviación).
4. Batch con 3 shards frente a eventos 3-6-6, con la misma CPU total.
5. Añadir Spring Cloud con los mismos tamaños.
