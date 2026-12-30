// Low-cost demo variant: same app on Azure Container Apps (consumption) instead of AKS.
// Phase 1: deploy without `image` (registry, messaging, storage, identity, environment).
// Phase 2: build the image into ACR, then deploy again with `image` set to create the app.
targetScope = 'resourceGroup'

param location string = resourceGroup().location
param env string = 'demo'

@description('Full image reference, e.g. ghcr.io/kenanatasoy/order-receipts-azure:<sha> or <acr>.azurecr.io/order-receipts:1. Empty = infra only.')
param image string = ''

var suffix = uniqueString(resourceGroup().id)
var tags = { app: 'order-receipts', env: env }

resource logs 'Microsoft.OperationalInsights/workspaces@2023-09-01' = {
  name: 'log-orders-${env}'
  location: location
  tags: tags
  properties: {
    sku: { name: 'PerGB2018' }
    retentionInDays: 30
  }
}

resource acr 'Microsoft.ContainerRegistry/registries@2023-07-01' = {
  name: 'crorders${env}${suffix}'
  location: location
  tags: tags
  sku: { name: 'Basic' }
  properties: { adminUserEnabled: false }
}

module messaging 'modules/servicebus.bicep' = {
  name: 'messaging'
  params: { name: 'sb-orders-${env}-${suffix}', location: location, tags: tags }
}

module storage 'modules/storage.bicep' = {
  name: 'storage'
  params: { name: 'storders${env}${take(suffix, 6)}', location: location, tags: tags }
}

resource appIdentity 'Microsoft.ManagedIdentity/userAssignedIdentities@2023-01-31' = {
  name: 'id-orders-${env}'
  location: location
  tags: tags
}

var serviceBusDataSender = '69a216fc-b8fb-44d8-bc22-1f3c2cd27a39'
var serviceBusDataReceiver = '4f6d3b9b-027b-4f4c-9142-0e5a2a2247e0'
var storageBlobDataContributor = 'ba92f5b4-2d11-453d-a403-e96b0029c9fe'
var acrPull = '7f951dda-4ed3-4680-a7ca-43fe172d538d'

resource sb 'Microsoft.ServiceBus/namespaces@2022-10-01-preview' existing = {
  name: 'sb-orders-${env}-${suffix}'
}
resource st 'Microsoft.Storage/storageAccounts@2023-05-01' existing = {
  name: 'storders${env}${take(suffix, 6)}'
}

resource sbSend 'Microsoft.Authorization/roleAssignments@2022-04-01' = {
  scope: sb
  name: guid(sb.id, appIdentity.id, serviceBusDataSender)
  properties: {
    principalId: appIdentity.properties.principalId
    principalType: 'ServicePrincipal'
    roleDefinitionId: subscriptionResourceId('Microsoft.Authorization/roleDefinitions', serviceBusDataSender)
  }
  dependsOn: [messaging]
}

resource sbReceive 'Microsoft.Authorization/roleAssignments@2022-04-01' = {
  scope: sb
  name: guid(sb.id, appIdentity.id, serviceBusDataReceiver)
  properties: {
    principalId: appIdentity.properties.principalId
    principalType: 'ServicePrincipal'
    roleDefinitionId: subscriptionResourceId('Microsoft.Authorization/roleDefinitions', serviceBusDataReceiver)
  }
  dependsOn: [messaging]
}

resource blobWrite 'Microsoft.Authorization/roleAssignments@2022-04-01' = {
  scope: st
  name: guid(st.id, appIdentity.id, storageBlobDataContributor)
  properties: {
    principalId: appIdentity.properties.principalId
    principalType: 'ServicePrincipal'
    roleDefinitionId: subscriptionResourceId('Microsoft.Authorization/roleDefinitions', storageBlobDataContributor)
  }
  dependsOn: [storage]
}

resource pull 'Microsoft.Authorization/roleAssignments@2022-04-01' = {
  scope: acr
  name: guid(acr.id, appIdentity.id, acrPull)
  properties: {
    principalId: appIdentity.properties.principalId
    principalType: 'ServicePrincipal'
    roleDefinitionId: subscriptionResourceId('Microsoft.Authorization/roleDefinitions', acrPull)
  }
}

resource cae 'Microsoft.App/managedEnvironments@2024-03-01' = {
  name: 'cae-orders-${env}'
  location: location
  tags: tags
  properties: {
    appLogsConfiguration: {
      destination: 'log-analytics'
      logAnalyticsConfiguration: {
        customerId: logs.properties.customerId
        sharedKey: logs.listKeys().primarySharedKey
      }
    }
  }
}

resource app 'Microsoft.App/containerApps@2024-03-01' = if (!empty(image)) {
  name: 'ca-order-receipts'
  location: location
  tags: tags
  identity: {
    type: 'UserAssigned'
    userAssignedIdentities: { '${appIdentity.id}': {} }
  }
  properties: {
    managedEnvironmentId: cae.id
    configuration: {
      ingress: { external: true, targetPort: 8080 }
      // Pull with the managed identity from ACR; a public image (e.g. ghcr.io) needs no registry entry.
      registries: startsWith(image, acr.properties.loginServer) ? [{ server: acr.properties.loginServer, identity: appIdentity.id }] : []
    }
    template: {
      containers: [
        {
          name: 'app'
          image: image
          resources: { cpu: json('0.5'), memory: '1Gi' }
          env: [
            { name: 'AZURE_CLIENT_ID', value: appIdentity.properties.clientId }
            { name: 'SERVICEBUS_NAMESPACE', value: messaging.outputs.fqdn }
            { name: 'STORAGE_ACCOUNT_ENDPOINT', value: storage.outputs.blobEndpoint }
          ]
          probes: [
            { type: 'Readiness', httpGet: { path: '/actuator/health/readiness', port: 8080 }, periodSeconds: 5 }
            { type: 'Liveness', httpGet: { path: '/actuator/health/liveness', port: 8080 }, initialDelaySeconds: 30 }
          ]
        }
      ]
      scale: { minReplicas: 1, maxReplicas: 1 }
    }
  }
  dependsOn: [pull, sbSend, sbReceive, blobWrite]
}

output acrName string = acr.name
output acrLoginServer string = acr.properties.loginServer
output appUrl string = empty(image) ? '' : 'https://${app!.properties.configuration.ingress.fqdn}'
