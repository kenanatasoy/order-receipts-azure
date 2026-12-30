package io.github.kenanatasoy.orders.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Azure connection settings.
 * <p>
 * Local / CI: set the connection strings (Service Bus emulator, Azurite).
 * AKS: leave connection strings empty and set {@code namespace} / {@code accountEndpoint};
 * the service then authenticates with Microsoft Entra Workload Identity via DefaultAzureCredential.
 */
@ConfigurationProperties(prefix = "app.azure")
public record AzureProperties(ServiceBus serviceBus, Storage storage) {

    public record ServiceBus(String connectionString, String namespace, String queue, int maxConcurrentCalls) {
        public boolean usesConnectionString() {
            return connectionString != null && !connectionString.isBlank();
        }
    }

    public record Storage(String connectionString, String accountEndpoint, String container) {
        public boolean usesConnectionString() {
            return connectionString != null && !connectionString.isBlank();
        }
    }
}
