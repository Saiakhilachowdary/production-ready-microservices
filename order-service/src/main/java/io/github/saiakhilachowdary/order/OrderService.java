package io.github.saiakhilachowdary.order;

import io.github.saiakhilachowdary.order.InventoryClient.OutOfStockException;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class OrderService {

    public enum Status { CONFIRMED, REJECTED }

    public record Order(String id, String sku, int quantity, Status status, String reason, Instant createdAt) {}

    private final InventoryClient inventory;
    private final MeterRegistry metrics;
    private final Map<String, Order> orders = new ConcurrentHashMap<>();

    public OrderService(InventoryClient inventory, MeterRegistry metrics) {
        this.inventory = inventory;
        this.metrics = metrics;
    }

    /**
     * Places an order. InventoryUnavailableException is deliberately NOT caught:
     * the caller gets a 503 and can retry, rather than us recording a fake outcome.
     */
    public Order place(String sku, int quantity) {
        String id = UUID.randomUUID().toString();
        Order order;
        try {
            inventory.reserve(id, sku, quantity);
            order = new Order(id, sku, quantity, Status.CONFIRMED, null, Instant.now());
        } catch (OutOfStockException e) {
            order = new Order(id, sku, quantity, Status.REJECTED, e.getMessage(), Instant.now());
        }
        orders.put(id, order);
        metrics.counter("orders.placed", "status", order.status().name()).increment();
        return order;
    }

    public Optional<Order> find(String id) {
        return Optional.ofNullable(orders.get(id));
    }
}
