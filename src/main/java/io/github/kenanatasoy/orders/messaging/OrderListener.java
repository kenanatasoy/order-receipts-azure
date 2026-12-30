package io.github.kenanatasoy.orders.messaging;

import com.azure.messaging.servicebus.*;
import com.azure.messaging.servicebus.models.DeadLetterOptions;
import com.azure.messaging.servicebus.models.ServiceBusReceiveMode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.kenanatasoy.orders.config.AzureProperties;
import io.github.kenanatasoy.orders.domain.Order;
import io.github.kenanatasoy.orders.storage.ReceiptStore;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

import java.io.IOException;

/**
 * Consumes OrderPlaced messages in peek-lock mode. A message is completed only after its receipt is
 * stored; transient failures are abandoned (Service Bus redelivers up to maxDeliveryCount, then
 * dead-letters), poison messages are dead-lettered immediately with a reason.
 */
@Component
public class OrderListener implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(OrderListener.class);

    private final ServiceBusProcessorClient processor;
    private final ObjectMapper mapper;
    private final ReceiptStore receipts;
    private final MeterRegistry meters;

    public OrderListener(ServiceBusClientBuilder builder, AzureProperties props, ObjectMapper mapper,
                         ReceiptStore receipts, MeterRegistry meters) {
        this.mapper = mapper;
        this.receipts = receipts;
        this.meters = meters;
        this.processor = builder.processor()
                .queueName(props.serviceBus().queue())
                .receiveMode(ServiceBusReceiveMode.PEEK_LOCK)
                .disableAutoComplete()
                .maxConcurrentCalls(Math.max(1, props.serviceBus().maxConcurrentCalls()))
                .processMessage(this::handle)
                .processError(ctx -> log.warn("Service Bus error source={} entity={}", ctx.getErrorSource(),
                        ctx.getEntityPath(), ctx.getException()))
                .buildProcessorClient();
    }

    void handle(ServiceBusReceivedMessageContext ctx) {
        var msg = ctx.getMessage();
        Order order;
        try {
            order = mapper.readValue(msg.getBody().toBytes(), Order.class);
        } catch (IOException e) {
            meters.counter("orders.deadlettered", "reason", "invalid-json").increment();
            ctx.deadLetter(new DeadLetterOptions().setDeadLetterReason("InvalidJson")
                    .setDeadLetterErrorDescription(String.valueOf(e.getMessage()).lines().findFirst().orElse("")));
            return;
        }
        try {
            receipts.storeIfAbsent(order);
            ctx.complete();
            meters.counter("orders.processed").increment();
        } catch (RuntimeException e) {
            log.warn("Receipt for order {} failed (delivery {}), abandoning", order.orderId(), msg.getDeliveryCount(), e);
            meters.counter("orders.abandoned").increment();
            ctx.abandon();
        }
    }

    @Override public void start() { processor.start(); }
    @Override public void stop() { processor.close(); }
    @Override public boolean isRunning() { return processor.isRunning(); }
}
