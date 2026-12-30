package io.github.kenanatasoy.orders.api;

import io.github.kenanatasoy.orders.domain.Order;
import io.github.kenanatasoy.orders.domain.Receipt;
import io.github.kenanatasoy.orders.messaging.OrderPublisher;
import io.github.kenanatasoy.orders.storage.ReceiptStore;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.net.URI;
import java.time.Instant;

@RestController
@RequestMapping("/api/orders")
public class OrderController {

    private final OrderPublisher publisher;
    private final ReceiptStore receipts;

    public OrderController(OrderPublisher publisher, ReceiptStore receipts) {
        this.publisher = publisher;
        this.receipts = receipts;
    }

    /** Accepts the order and returns 202: the receipt is produced asynchronously by the queue consumer. */
    @PostMapping
    public ResponseEntity<Void> place(@Valid @RequestBody Order order) {
        var placed = order.placedAt() == null
                ? new Order(order.orderId(), order.customerId(), order.currency(), order.lines(), Instant.now())
                : order;
        publisher.publish(placed);
        return ResponseEntity.accepted().location(URI.create("/api/orders/" + order.orderId() + "/receipt")).build();
    }

    @GetMapping("/{orderId}/receipt")
    public ResponseEntity<Receipt> receipt(@PathVariable String orderId) {
        return receipts.find(orderId).map(ResponseEntity::ok).orElse(ResponseEntity.notFound().build());
    }
}
