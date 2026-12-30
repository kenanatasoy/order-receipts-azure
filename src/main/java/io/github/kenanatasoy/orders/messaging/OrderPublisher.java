package io.github.kenanatasoy.orders.messaging;

import com.azure.messaging.servicebus.ServiceBusMessage;
import com.azure.messaging.servicebus.ServiceBusSenderClient;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.kenanatasoy.orders.domain.Order;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

@Component
public class OrderPublisher {

    private final ServiceBusSenderClient sender;
    private final ObjectMapper mapper;
    private final MeterRegistry meters;

    public OrderPublisher(ServiceBusSenderClient sender, ObjectMapper mapper, MeterRegistry meters) {
        this.sender = sender;
        this.mapper = mapper;
        this.meters = meters;
    }

    public void publish(Order order) {
        try {
            var message = new ServiceBusMessage(mapper.writeValueAsBytes(order))
                    .setContentType("application/json")
                    // MessageId = orderId: with duplicate detection enabled on the queue,
                    // a retried POST with the same orderId is dropped by Service Bus.
                    .setMessageId(order.orderId())
                    .setSubject("OrderPlaced");
            message.getApplicationProperties().put("customerId", order.customerId());
            sender.sendMessage(message);
            meters.counter("orders.published").increment();
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Order cannot be serialized", e);
        }
    }
}
