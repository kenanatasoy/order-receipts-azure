package io.github.kenanatasoy.orders.domain;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.List;

public record Order(
        @NotBlank @Size(max = 64) String orderId,
        @NotBlank @Size(max = 64) String customerId,
        @NotBlank @Pattern(regexp = "[A-Z]{3}") String currency,
        @NotEmpty @Size(max = 100) List<@Valid Line> lines,
        Instant placedAt) {

    public record Line(@NotBlank String sku, @Positive int quantity, @NotNull @DecimalMin("0.00") BigDecimal unitPrice) {
        public BigDecimal total() {
            return unitPrice.multiply(BigDecimal.valueOf(quantity));
        }
    }

    public BigDecimal total() {
        return lines.stream().map(Line::total).reduce(BigDecimal.ZERO, BigDecimal::add).setScale(2, RoundingMode.HALF_UP);
    }
}
