package io.github.kenanatasoy.orders;

import com.azure.messaging.servicebus.ServiceBusClientBuilder;
import com.azure.messaging.servicebus.ServiceBusMessage;
import com.azure.messaging.servicebus.models.SubQueue;
import com.azure.storage.blob.BlobContainerClient;
import io.github.kenanatasoy.orders.domain.Receipt;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.azure.AzuriteContainer;
import org.testcontainers.azure.ServiceBusEmulatorContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mssqlserver.MSSQLServerContainer;
import org.testcontainers.utility.MountableFile;

import java.math.BigDecimal;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * End-to-end: REST -> Service Bus (emulator) -> consumer -> Blob Storage (Azurite) -> REST.
 * Runs entirely on emulators, so CI needs Docker but no Azure subscription.
 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class OrderFlowIT {

    static final Network network = Network.newNetwork();

    @Container
    static final MSSQLServerContainer sql = new MSSQLServerContainer("mcr.microsoft.com/mssql/server:2022-latest")
            .acceptLicense().withNetwork(network).withNetworkAliases("sqlserver");

    @Container
    static final ServiceBusEmulatorContainer serviceBus =
            new ServiceBusEmulatorContainer("mcr.microsoft.com/azure-messaging/servicebus-emulator:latest")
                    .acceptLicense()
                    .withConfig(MountableFile.forClasspathResource("servicebus-config.json"))
                    .withNetwork(network)
                    .withMsSqlServerContainer(sql);

    @Container
    static final AzuriteContainer azurite = new AzuriteContainer("mcr.microsoft.com/azure-storage/azurite:latest");

    @DynamicPropertySource
    static void azure(DynamicPropertyRegistry registry) {
        registry.add("app.azure.service-bus.connection-string", serviceBus::getConnectionString);
        registry.add("app.azure.storage.connection-string", azurite::getConnectionString);
    }

    @Autowired TestRestTemplate http;
    @Autowired BlobContainerClient receipts;

    private ResponseEntityHolder post(String body) {
        var headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        var res = http.postForEntity("/api/orders", new HttpEntity<>(body, headers), Void.class);
        return new ResponseEntityHolder(res.getStatusCode().value(), res.getHeaders().getLocation());
    }

    record ResponseEntityHolder(int status, java.net.URI location) {}

    static String order(String id) {
        return """
                {"orderId":"%s","customerId":"c-42","currency":"EUR",
                 "lines":[{"sku":"KAHVE-01","quantity":2,"unitPrice":12.50},{"sku":"FINCAN","quantity":1,"unitPrice":4.99}]}
                """.formatted(id);
    }

    @Test
    void orderBecomesReceiptInBlobStorage() {
        var res = post(order("o-1001"));
        assertThat(res.status()).isEqualTo(202);
        assertThat(res.location()).hasToString("/api/orders/o-1001/receipt");

        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            var receipt = http.getForEntity("/api/orders/o-1001/receipt", Receipt.class);
            assertThat(receipt.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(receipt.getBody().total()).isEqualByComparingTo(new BigDecimal("29.99"));
        });
    }

    @Test
    void duplicatePostDoesNotOverwriteIssuedReceipt() {
        post(order("o-2002"));
        await().atMost(Duration.ofSeconds(30))
                .until(() -> receipts.getBlobClient("receipts/o-2002.json").exists());
        var firstEtag = receipts.getBlobClient("receipts/o-2002.json").getProperties().getETag();

        post(order("o-2002"));

        await().during(Duration.ofSeconds(5)).atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(receipts.getBlobClient("receipts/o-2002.json").getProperties().getETag()).isEqualTo(firstEtag));
    }

    @Test
    void invalidOrderIsRejectedAtTheApi() {
        var res = post("""
                {"orderId":"o-3003","customerId":"c-1","currency":"euro","lines":[]}
                """);
        assertThat(res.status()).isEqualTo(400);
    }

    @Test
    void poisonMessageGoesToDeadLetterQueue() {
        var builder = new ServiceBusClientBuilder().connectionString(serviceBus.getConnectionString());
        try (var sender = builder.sender().queueName("orders").buildClient()) {
            sender.sendMessage(new ServiceBusMessage("not json").setMessageId("poison-1"));
        }
        try (var dlq = builder.receiver().queueName("orders").subQueue(SubQueue.DEAD_LETTER_QUEUE).buildClient()) {
            await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
                // peek instead of receive+complete: no settlement round-trip, so no flaky link-closure errors
                var msgs = dlq.peekMessages(10).stream()
                        .filter(m -> "poison-1".equals(m.getMessageId()))
                        .toList();
                assertThat(msgs).isNotEmpty();
                assertThat(msgs.get(0).getDeadLetterReason()).isEqualTo("InvalidJson");
            });
        }
    }
}
