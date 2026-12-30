# order-receipts-azure

Event-driven Spring Boot 3 / Java 21 service on Azure. An order posted to the REST API goes to an
**Azure Service Bus** queue; a consumer turns it into a receipt and stores it in **Azure Blob Storage**.
It runs on **AKS** with **Entra Workload Identity** (no connection strings or keys in the cluster),
infrastructure is **Bicep**, delivery is an **Azure Pipelines** multi-stage pipeline.

```
POST /api/orders ──► Service Bus queue "orders" ──► OrderListener ──► Blob "receipts/{orderId}.json"
       202 + Location                (peek-lock, dup. detection, DLQ)          ▲
GET /api/orders/{id}/receipt ─────────────────────────────────────────────────┘
```

## What it shows

| Concern | How |
| --- | --- |
| At-least-once without duplicates | Service Bus duplicate detection on `MessageId = orderId`; blob written with `If-None-Match: *`, so a redelivery never overwrites an issued receipt |
| Failure handling | Peek-lock, manual complete; transient errors are abandoned and retried up to `maxDeliveryCount`, malformed messages are dead-lettered with a reason |
| Passwordless | `DefaultAzureCredential` + AKS Workload Identity (federated credential on a user-assigned identity); Service Bus `disableLocalAuth`, Storage `allowSharedKeyAccess: false`; least-privilege role assignments |
| Testing without a subscription | Integration tests run REST → Service Bus **emulator** → Blob **Azurite** with Testcontainers (happy path, duplicate POST, validation, poison message → DLQ) |
| Kubernetes | Helm chart with readiness/liveness/startup probes, HPA, PDB, non-root read-only container, Prometheus scrape annotations |
| IaC | `infra/bicep`: AKS (OIDC issuer, workload identity, Container Insights), ACR, Service Bus, Storage, identity, RBAC |
| CI/CD | `azure-pipelines.yml` (test → Bicep what-if/deploy → `az acr build` → `helm upgrade --atomic`), GitHub Actions for tests + Bicep/Helm lint and schema checks |

## Run the tests

Requires Docker.

```bash
./mvnw verify
```

## Run locally against emulators

```bash
docker compose -f deploy/local/compose.yaml up -d   # Service Bus emulator + SQL Server + Azurite
SERVICEBUS_CONNECTION_STRING="Endpoint=sb://localhost;SharedAccessKeyName=RootManageSharedAccessKey;SharedAccessKey=SAS_KEY_VALUE;UseDevelopmentEmulator=true;" \
STORAGE_CONNECTION_STRING="UseDevelopmentStorage=true" \
./mvnw spring-boot:run

curl -i -X POST localhost:8080/api/orders -H 'Content-Type: application/json' \
  -d '{"orderId":"o-1","customerId":"c-1","currency":"EUR","lines":[{"sku":"A","quantity":2,"unitPrice":12.5}]}'
curl localhost:8080/api/orders/o-1/receipt
```

## Deploy to Azure

```bash
az group create -n rg-orders-dev -l westeurope
az deployment group create -g rg-orders-dev -f infra/bicep/main.bicep -p infra/bicep/main.dev.bicepparam
```

Then run the Azure Pipeline, or use the outputs (`acrLoginServer`, `appClientId`, `serviceBusNamespace`,
`storageBlobEndpoint`) with `helm upgrade --install` as in `azure-pipelines.yml`.
