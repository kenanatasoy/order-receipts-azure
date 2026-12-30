package io.github.kenanatasoy.orders;

import io.github.kenanatasoy.orders.domain.Order;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class OrderTest {
    @Test
    void totalIsSumOfLinesRoundedToCents() {
        var order = new Order("o", "c", "EUR", List.of(
                new Order.Line("a", 3, new BigDecimal("0.335")),
                new Order.Line("b", 1, new BigDecimal("10"))), null);
        assertThat(order.total()).isEqualByComparingTo("11.01");
    }
}
