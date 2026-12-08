package com.acme.shop.order;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/** An order as stored after checkout. Status moves PENDING -> PAID -> SHIPPED, or PENDING -> CANCELLED. */
public record Order(
        String id,
        String customerId,
        List<Line> lines,
        BigDecimal subtotal,
        BigDecimal discount,
        BigDecimal total,
        Status status,
        Instant createdAt) {

    public enum Status { PENDING, PAID, SHIPPED, CANCELLED }

    /** One product in an order. */
    public record Line(String sku, int quantity, BigDecimal unitPrice) {
        public BigDecimal amount() {
            return unitPrice.multiply(BigDecimal.valueOf(quantity));
        }
    }
}
