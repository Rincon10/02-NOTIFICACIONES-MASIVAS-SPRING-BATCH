# Despliegue en Azure Container Apps (con Mailpit)

Se reutiliza la infraestructura del benchmark de la tesis: ACR, environment de ACA y Azure Database
for PostgreSQL (flexible server). Contenedores de 0.5 vCPU / 1 GiB.

```bash
RG=rg-notificaciones; ACR=<registro>; ENV=<environment>
ENV_ID=$(az containerapp env show -g $RG -n $ENV --query id -o tsv)
```

1. **Base de datos:** crear la base `notifications` en el servidor PostgreSQL existente.
   El servicio crea sus tablas al arrancar (`schema.sql` + tablas `BATCH_*`).
2. **Imagen:** `az acr build -r $ACR -t sb/batch-service:latest ./batch-service`
3. **Mailpit** (si no existe ya en el environment):
   ```bash
   sed "s#<ENVIRONMENT_ID>#$ENV_ID#" azure/mailpit.yaml > /tmp/mailpit.yaml
   az containerapp create -g $RG -n mailpit --yaml /tmp/mailpit.yaml
   ```
4. **batch-service:**
   ```bash
   az containerapp create -g $RG -n batch-service --environment $ENV \
     --image $ACR.azurecr.io/sb/batch-service:latest --registry-server $ACR.azurecr.io \
     --cpu 0.5 --memory 1Gi --ingress external --target-port 8081 --min-replicas 1 --max-replicas 1 \
     --secrets db-password=<pwd> \
     --env-vars DB_HOST=<servidor>.postgres.database.azure.com DB_NAME=notifications DB_USER=<usuario> \
       DB_PASSWORD=secretref:db-password DB_EXTRA_PARAMS='?sslmode=require' \
       MAIL_HOST=mailpit MAIL_PORT=1025 BATCH_MAX_THREADS=8
   ```
5. **Escalado horizontal (N3):** desplegar `batch-service-1`, `batch-service-2` y `batch-service-3` (misma imagen y BD)
   y lanzar en cada una `{"shardIndex":i,"shardCount":3,"gridSize":2}`. Las tres ingresan a ACA como apps separadas
   porque el sharding necesita dirigir cada petición a una instancia concreta, algo que el balanceo de réplicas
   de una misma app no permite.

> Si el job falla, `POST /api/jobs/{id}/restart` reanuda desde la BD. El estado no vive en el contenedor,
> así que el reinicio funciona aunque ACA haya recreado la réplica.
