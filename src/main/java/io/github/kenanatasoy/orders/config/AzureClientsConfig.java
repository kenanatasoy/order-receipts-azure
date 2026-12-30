package io.github.kenanatasoy.orders.config;

import com.azure.core.credential.TokenCredential;
import com.azure.identity.DefaultAzureCredentialBuilder;
import com.azure.messaging.servicebus.ServiceBusClientBuilder;
import com.azure.messaging.servicebus.ServiceBusSenderClient;
import com.azure.storage.blob.BlobContainerClient;
import com.azure.storage.blob.BlobServiceClientBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;

@Configuration
public class AzureClientsConfig {

    @Bean
    @Lazy
    TokenCredential azureCredential() {
        // Picks up Workload Identity on AKS, Azure CLI / env vars on a developer machine.
        return new DefaultAzureCredentialBuilder().build();
    }

    @Bean
    ServiceBusClientBuilder serviceBusClientBuilder(AzureProperties props, @Lazy TokenCredential credential) {
        var sb = props.serviceBus();
        var builder = new ServiceBusClientBuilder();
        return sb.usesConnectionString()
                ? builder.connectionString(sb.connectionString())
                : builder.credential(sb.namespace(), credential);
    }

    @Bean(destroyMethod = "close")
    ServiceBusSenderClient orderSender(ServiceBusClientBuilder builder, AzureProperties props) {
        return builder.sender().queueName(props.serviceBus().queue()).buildClient();
    }

    @Bean
    BlobContainerClient receiptContainer(AzureProperties props, @Lazy TokenCredential credential) {
        var st = props.storage();
        var builder = new BlobServiceClientBuilder();
        var service = st.usesConnectionString()
                ? builder.connectionString(st.connectionString()).buildClient()
                : builder.endpoint(st.accountEndpoint()).credential(credential).buildClient();
        var container = service.getBlobContainerClient(st.container());
        container.createIfNotExists();
        return container;
    }
}
