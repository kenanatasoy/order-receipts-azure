package io.github.kenanatasoy.orders.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

public record Receipt(String orderId, String customerId, String currency, List<Order.Line> lines,
                      BigDecimal total, Instant placedAt, Instant issuedAt) {

    public static Receipt of(Order order, Instant issuedAt) {
        return new Receipt(order.orderId(), order.customerId(), order.currency(), order.lines(),
                order.total(), order.placedAt(), issuedAt);
    }
}
