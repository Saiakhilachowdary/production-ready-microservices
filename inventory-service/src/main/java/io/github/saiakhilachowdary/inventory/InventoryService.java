package io.github.saiakhilachowdary.inventory;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory stock with idempotent reservations. Kept deliberately simple: this
 * project is about how services behave when a dependency fails, not about storage.
 */
@Service
public class InventoryService {

    public record Reservation(String orderId, String sku, int quantity, int remaining) {}

    public static class UnknownSkuException extends RuntimeException {
        public UnknownSkuException(String sku) {
            super("unknown sku " + sku);
        }
    }

    public static class InsufficientStockException extends RuntimeException {
        public InsufficientStockException(String sku, int requested, int available) {
            super("insufficient stock for " + sku + ": requested " + requested + ", available " + available);
        }
    }

    private final Map<String, Integer> stock = new ConcurrentHashMap<>();
    private final Map<String, Reservation> reservations = new ConcurrentHashMap<>();
    private final Counter reserved;
    private final Counter rejected;

    public InventoryService(MeterRegistry metrics) {
        reset();
        this.reserved = Counter.builder("inventory.reservations").tag("result", "reserved").register(metrics);
        this.rejected = Counter.builder("inventory.reservations").tag("result", "rejected").register(metrics);
    }

    /** Demo catalogue (synthetic). */
    public final void reset() {
        stock.clear();
        reservations.clear();
        stock.put("SKU-LAPTOP", 25);
        stock.put("SKU-MONITOR", 40);
        stock.put("SKU-KEYBOARD", 100);
        stock.put("SKU-LIMITED", 1);
    }

    public int available(String sku) {
        Integer qty = stock.get(sku);
        if (qty == null) {
            throw new UnknownSkuException(sku);
        }
        return qty;
    }

    /**
     * Reserve stock for an order. Idempotent: the order service retries on
     * timeouts, so the same orderId may arrive twice and must only reserve once.
     */
    public synchronized Reservation reserve(String orderId, String sku, int quantity) {
        Reservation existing = reservations.get(orderId);
        if (existing != null) {
            return existing;
        }
        int available = available(sku);
        if (available < quantity) {
            rejected.increment();
            throw new InsufficientStockException(sku, quantity, available);
        }
        stock.put(sku, available - quantity);
        Reservation reservation = new Reservation(orderId, sku, quantity, available - quantity);
        reservations.put(orderId, reservation);
        reserved.increment();
        return reservation;
    }
}
