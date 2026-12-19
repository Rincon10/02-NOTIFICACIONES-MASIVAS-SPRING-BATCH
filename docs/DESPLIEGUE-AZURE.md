# Despliegue en Azure Container Apps (con Mailpit)

batch-service se despliega sobre la misma infraestructura que la arquitectura de eventos (suscripción Azure for
Students, grupo `dns-student-rg`): registro `dnsstudentacr`, environment `dns-student-env` (centralus), PostgreSQL
`dns-student-pg` y el Mailpit del environment. Contenedor de 0,5 vCPU / 1 GiB, igual que los servicios de eventos.

Paso a paso con capturas: `docs/Paso a paso para despleigue de batch en azure.docx`.
Evidencia del despliegue (salidas, logs de Azure, tiempos): `docs/evidencias/despliegue-azure-2026-12-19/`.
Valores reales (clave de la BD): `.env-cloud-real-batch`, fuera del repositorio.

## Requisitos
- Azure CLI con sesión iniciada: `az login --tenant 50640584-2a40-4216-a84b-9b3ee0f3f6cf` y
  `az account set --subscription "Azure for Students"`.
- Docker Desktop abierto. La imagen se construye en el equipo: la suscripción de estudiante no permite `az acr build`
  (`TasksOperationsNotAllowed`).

## Pasos (desde la raíz del repositorio, Git Bash)

1. **Base de datos propia** en el servidor compartido. El servicio crea sus tablas al arrancar.
   ```bash
   az postgres flexible-server db create --resource-group dns-student-rg --server-name dns-student-pg --name notifications
   ```
2. **Imagen.** Las imágenes del registro compartido llevan el sufijo del proyecto (`-batch`).
   ```bash
   az acr login --name dnsstudentacr
   docker build --no-cache -t batch-service-batch:1.0 -f batch-service/Dockerfile batch-service
   docker tag batch-service-batch:1.0 dnsstudentacr.azurecr.io/batch-service-batch:1.0
   docker push dnsstudentacr.azurecr.io/batch-service-batch:1.0
   az acr repository list --name dnsstudentacr -o table
   ```
3. **Mailpit.** Ya existe en el environment, con el SMTP 1025 interno y `MP_MAX_MESSAGES=30000`. Si no existiera:
   ```bash
   ENV_ID=$(az containerapp env show -g dns-student-rg -n dns-student-env --query id -o tsv)
   sed "s#<ENVIRONMENT_ID>#$ENV_ID#" azure/mailpit.yaml > /tmp/mailpit.yaml
   az containerapp create -g dns-student-rg -n mailpit --yaml /tmp/mailpit.yaml
   ```
4. **batch-service.**
   ```bash
   az containerapp create --resource-group dns-student-rg --name batch-service --environment dns-student-env \
     --image dnsstudentacr.azurecr.io/batch-service-batch:1.0 --registry-server dnsstudentacr.azurecr.io \
     --cpu 0.5 --memory 1.0Gi --target-port 8081 --ingress external --min-replicas 1 --max-replicas 1 \
     --secrets db-password=<clave-postgres> \
     --env-vars DB_HOST=dns-student-pg.postgres.database.azure.com DB_PORT=5432 DB_NAME=notifications \
       DB_USER=dnsadmin DB_PASSWORD=secretref:db-password "DB_EXTRA_PARAMS=?sslmode=require" DB_POOL_SIZE=20 \
       MAIL_HOST=mailpit MAIL_PORT=1025 MAIL_SMTP_AUTH=false MAIL_SMTP_STARTTLS_ENABLE=false \
       MAIL_FROM=no-reply@notificaciones.local BATCH_GRID_SIZE=4 BATCH_MAX_THREADS=8 BATCH_CHUNK_SIZE=100 \
       BATCH_MAIL_RETRY_LIMIT=3 BATCH_DOCUMENT_TYPE=PDF
   ```
5. **Verificar.**
   ```bash
   B=https://$(az containerapp show -g dns-student-rg -n batch-service --query properties.configuration.ingress.fqdn -o tsv)
   curl -s $B/actuator/health                                   # {"status":"UP"}
   az containerapp logs show -n batch-service -g dns-student-rg --type console --tail 300 --format text
   ```
6. **Prueba de humo.**
   ```bash
   M=https://$(az containerapp show -g dns-student-rg -n mailpit --query properties.configuration.ingress.fqdn -o tsv)
   curl -s -X POST "$B/api/clients/seed?count=100&reset=true"
   curl -s -X DELETE $M/api/v1/messages
   curl -s -X POST -H "Content-Type: application/json" -d '{"gridSize":4,"documentType":"PDF"}' $B/api/jobs/notifications
   curl -s $B/api/jobs/1                                        # hasta COMPLETED
   curl -s $M/api/v1/info                                       # Messages = 100
   ```

Resultado en Azure (100 clientes, 4 particiones): job `COMPLETED` en 2,4 s y 100 correos con PDF en Mailpit.

![Job de 100 notificaciones en Azure: portal, log del contenedor y Mailpit](evidencias/despliegue-azure-2026-12-19/ejecucion-100-prueba-inicial.png)

## Pruebas por tamaño (Insomnia)

Mismos volúmenes que la escalera de JMeter de eventos: **500, 2000, 5000 y 20000**. Importar en Insomnia, en orden:

1. `docs/insomnia/01-configuracion-batch.insomnia.json`: salud, conteo de clientes, sembrar N clientes, vaciar Mailpit.
2. `docs/insomnia/02-pruebas-batch.insomnia.json`: por tamaño, lanzar el job, estado (toma el `executionId` de la
   respuesta del lanzamiento), correos en Mailpit y reinicio si falla.

Por cada tamaño: Sembrar N → Vaciar Mailpit → Lanzar job → Estado hasta `COMPLETED` → Correos en Mailpit (= N).
`durationMs` es el tiempo del job medido por Spring Batch y `emailsPerSecond` su throughput. A diferencia de
eventos, aquí no hay una petición HTTP por notificación: una sola petición procesa todo el lote.

Resultados de los cuatro tamaños (tiempos, capturas, logs): [evidencias/pruebas-tamano/](evidencias/pruebas-tamano/README.md).

## Redesplegar y apagar

Estado actual (19-dic-2026, tras las pruebas): `batch-service` con `--min-replicas 0`. Con 0 réplicas la primera
petición tarda en responder mientras arranca el contenedor; para las pruebas hay que volver a `--min-replicas 1`.

```bash
# versión nueva
docker build --no-cache -t batch-service-batch:1.1 -f batch-service/Dockerfile batch-service
docker tag batch-service-batch:1.1 dnsstudentacr.azurecr.io/batch-service-batch:1.1
docker push dnsstudentacr.azurecr.io/batch-service-batch:1.1
az containerapp update -g dns-student-rg -n batch-service --image dnsstudentacr.azurecr.io/batch-service-batch:1.1

# sin réplicas para no consumir crédito
az containerapp update -g dns-student-rg -n batch-service --min-replicas 0

# volver a encenderla antes de una prueba (1 réplica fija: ver LIMITACIONES-ESCALADO.md)
az containerapp update -g dns-student-rg -n batch-service --min-replicas 1 --max-replicas 1
```

## Escalado horizontal (N3)

Desplegar `batch-service-1`, `batch-service-2` y `batch-service-3` (misma imagen y base, `DB_POOL_SIZE` ≤ 10) y lanzar
en cada una `{"shardIndex":i,"shardCount":3,"gridSize":2}`. Son apps separadas porque el sharding necesita dirigir
cada petición a una instancia concreta, algo que el balanceo de réplicas de una misma app no permite.

> Si un job falla, `POST /api/jobs/{id}/restart` lo reanuda desde la base. El estado no vive en el contenedor,
> así que el reinicio funciona aunque Container Apps haya recreado la réplica.
