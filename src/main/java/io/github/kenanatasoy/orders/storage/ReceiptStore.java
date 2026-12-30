package io.github.kenanatasoy.orders.storage;

import com.azure.core.util.BinaryData;
import com.azure.storage.blob.BlobContainerClient;
import com.azure.storage.blob.models.BlobErrorCode;
import com.azure.storage.blob.models.BlobHttpHeaders;
import com.azure.storage.blob.models.BlobRequestConditions;
import com.azure.storage.blob.models.BlobStorageException;
import com.azure.storage.blob.options.BlobParallelUploadOptions;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.kenanatasoy.orders.domain.Order;
import io.github.kenanatasoy.orders.domain.Receipt;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.Optional;

@Component
public class ReceiptStore {

    private final BlobContainerClient container;
    private final ObjectMapper mapper;
    private final Clock clock;

    public ReceiptStore(BlobContainerClient container, ObjectMapper mapper, Optional<Clock> clock) {
        this.container = container;
        this.mapper = mapper;
        this.clock = clock.orElse(Clock.systemUTC());
    }

    static String blobName(String orderId) {
        return "receipts/" + orderId + ".json";
    }

    /**
     * Idempotent write: If-None-Match: * makes a redelivered message a no-op instead of overwriting
     * the receipt that was already issued.
     */
    public void storeIfAbsent(Order order) {
        var blob = container.getBlobClient(blobName(order.orderId()));
        try {
            var json = mapper.writeValueAsBytes(Receipt.of(order, clock.instant()));
            blob.uploadWithResponse(new BlobParallelUploadOptions(BinaryData.fromBytes(json))
                            .setHeaders(new BlobHttpHeaders().setContentType("application/json"))
                            .setRequestConditions(new BlobRequestConditions().setIfNoneMatch("*")),
                    null, null);
        } catch (BlobStorageException e) {
            if (e.getErrorCode() != BlobErrorCode.BLOB_ALREADY_EXISTS && e.getStatusCode() != 409) {
                throw e;
            }
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    public Optional<Receipt> find(String orderId) {
        var blob = container.getBlobClient(blobName(orderId));
        if (!blob.exists()) {
            return Optional.empty();
        }
        try {
            return Optional.of(mapper.readValue(blob.downloadContent().toBytes(), Receipt.class));
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
