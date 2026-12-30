// order-receipts: AKS + ACR + Service Bus + Blob Storage, passwordless via Entra Workload Identity.
targetScope = 'resourceGroup'

@description('Short environment name, used in resource names.')
@allowed(['dev', 'prod'])
param env string = 'dev'

param location string = resourceGroup().location

@description('Kubernetes namespace and service account the app runs as (federated credential subject).')
param k8sNamespace string = 'order-receipts'
param k8sServiceAccount string = 'order-receipts'

param aksNodeCount int = 2
param aksNodeSize string = 'Standard_D2s_v5'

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

resource aks 'Microsoft.ContainerService/managedClusters@2024-09-01' = {
  name: 'aks-orders-${env}'
  location: location
  tags: tags
  identity: { type: 'SystemAssigned' }
  properties: {
    dnsPrefix: 'orders-${env}'
    agentPoolProfiles: [
      {
        name: 'system'
        mode: 'System'
        count: aksNodeCount
        vmSize: aksNodeSize
        osType: 'Linux'
        type: 'VirtualMachineScaleSets'
      }
    ]
    oidcIssuerProfile: { enabled: true }
    securityProfile: { workloadIdentity: { enabled: true } }
    networkProfile: { networkPlugin: 'azure', networkPolicy: 'azure' }
    addonProfiles: {
      omsagent: {
        enabled: true
        config: { logAnalyticsWorkspaceResourceID: logs.id }
      }
    }
  }
}

module messaging 'modules/servicebus.bicep' = {
  name: 'messaging'
  params: { name: 'sb-orders-${env}-${suffix}', location: location, tags: tags }
}

module storage 'modules/storage.bicep' = {
  name: 'storage'
  params: { name: 'storders${env}${take(suffix, 8)}', location: location, tags: tags }
}

// Identity the pods use; no secrets or connection strings in the cluster.
resource appIdentity 'Microsoft.ManagedIdentity/userAssignedIdentities@2023-01-31' = {
  name: 'id-orders-${env}'
  location: location
  tags: tags
}

resource federation 'Microsoft.ManagedIdentity/userAssignedIdentities/federatedIdentityCredentials@2023-01-31' = {
  parent: appIdentity
  name: 'aks-${k8sServiceAccount}'
  properties: {
    issuer: aks.properties.oidcIssuerProfile.issuerURL
    subject: 'system:serviceaccount:${k8sNamespace}:${k8sServiceAccount}'
    audiences: ['api://AzureADTokenExchange']
  }
}

module roles 'modules/roles.bicep' = {
  name: 'roles'
  params: {
    appPrincipalId: appIdentity.properties.principalId
    kubeletPrincipalId: aks.properties.identityProfile.kubeletidentity.objectId
    serviceBusName: messaging.outputs.namespaceName
    storageName: storage.outputs.accountName
    acrName: acr.name
  }
}

output acrLoginServer string = acr.properties.loginServer
output aksName string = aks.name
output appClientId string = appIdentity.properties.clientId
output serviceBusNamespace string = messaging.outputs.fqdn
output storageBlobEndpoint string = storage.outputs.blobEndpoint
