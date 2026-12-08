package com.acme.shop.order;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.util.List;
import java.util.UUID;

import com.acme.shop.inventory.InventoryRepository;
import com.acme.shop.notify.EmailSender;

/**
 * Checkout logic: prices the cart, applies discounts, reserves stock and sends the confirmation.
 */
public class OrderService {

    /** Orders at or above this subtotal get the bulk discount. */
    static final BigDecimal BULK_THRESHOLD = new BigDecimal("500.00");
    static final BigDecimal BULK_DISCOUNT_RATE = new BigDecimal("0.10");
    static final int MAX_LINES_PER_ORDER = 50;

    private final InventoryRepository inventory;
    private final EmailSender email;
    private final OrderStore store;
    private final Clock clock;

    public OrderService(InventoryRepository inventory, EmailSender email, OrderStore store, Clock clock) {
        this.inventory = inventory;
        this.email = email;
        this.store = store;
        this.clock = clock;
    }

    /**
     * Places an order: validates the cart, reserves inventory for every line, computes totals and
     * emails the customer. If any line cannot be reserved, earlier reservations are released and
     * the order is rejected.
     */
    public Order placeOrder(String customerId, String customerEmail, List<Order.Line> lines, String couponCode) {
        if (lines.isEmpty()) {
            throw new IllegalArgumentException("Cart is empty");
        }
        if (lines.size() > MAX_LINES_PER_ORDER) {
            throw new IllegalArgumentException("Too many lines in one order");
        }
        for (int i = 0; i < lines.size(); i++) {
            Order.Line line = lines.get(i);
            if (!inventory.reserve(line.sku(), line.quantity())) {
                for (int j = 0; j < i; j++) {
                    inventory.release(lines.get(j).sku(), lines.get(j).quantity());
                }
                throw new OutOfStockException(line.sku());
            }
        }
        BigDecimal subtotal = subtotal(lines);
        BigDecimal discount = discount(subtotal, couponCode);
        BigDecimal total = subtotal.subtract(discount).setScale(2, RoundingMode.HALF_UP);
        Order order = new Order(UUID.randomUUID().toString(), customerId, List.copyOf(lines), subtotal,
                discount, total, Order.Status.PENDING, clock.instant());
        store.save(order);
        email.sendOrderConfirmation(customerEmail, order);
        return order;
    }

    /** Cancels a pending order and returns its stock to inventory. Paid orders must be refunded instead. */
    public Order cancel(String orderId) {
        Order order = store.find(orderId).orElseThrow(() -> new IllegalArgumentException("Unknown order " + orderId));
        if (order.status() != Order.Status.PENDING) {
            throw new IllegalStateException("Only pending orders can be cancelled");
        }
        for (Order.Line line : order.lines()) {
            inventory.release(line.sku(), line.quantity());
        }
        Order cancelled = new Order(order.id(), order.customerId(), order.lines(), order.subtotal(),
                order.discount(), order.total(), Order.Status.CANCELLED, order.createdAt());
        store.save(cancelled);
        return cancelled;
    }

    static BigDecimal subtotal(List<Order.Line> lines) {
        return lines.stream().map(Order.Line::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /**
     * The larger of the bulk discount (10% at or above 500.00) and the coupon discount.
     * Discounts never stack.
     */
    static BigDecimal discount(BigDecimal subtotal, String couponCode) {
        BigDecimal bulk = subtotal.compareTo(BULK_THRESHOLD) >= 0
                ? subtotal.multiply(BULK_DISCOUNT_RATE)
                : BigDecimal.ZERO;
        BigDecimal coupon = switch (couponCode == null ? "" : couponCode) {
            case "WELCOME5" -> new BigDecimal("5.00");
            case "SPRING15" -> subtotal.multiply(new BigDecimal("0.15"));
            default -> BigDecimal.ZERO;
        };
        return bulk.max(coupon).setScale(2, RoundingMode.HALF_UP);
    }

    public interface OrderStore {
        void save(Order order);

        java.util.Optional<Order> find(String id);
    }

    public static class OutOfStockException extends RuntimeException {
        public OutOfStockException(String sku) {
            super("Out of stock: " + sku);
        }
    }
}
