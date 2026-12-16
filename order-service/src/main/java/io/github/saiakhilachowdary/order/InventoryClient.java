package io.github.saiakhilachowdary.order;

import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.retry.annotation.Retry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.Map;

/**
 * Calls inventory-service with three layers of protection:
 *  1. Timeouts (RestClient) - a slow dependency fails fast instead of hanging.
 *  2. Retry - a brief blip (one 5xx, one timeout) is retried with backoff.
 *  3. Circuit breaker - if most recent calls fail, stop calling for a while and
 *     fail immediately, giving the dependency room to recover.
 * Business answers (out of stock, unknown SKU) are not failures: they are
 * neither retried nor counted by the breaker.
 */
@Component
public class InventoryClient {

    private static final Logger log = LoggerFactory.getLogger(InventoryClient.class);

    public record Reservation(String orderId, String sku, int quantity, int remaining) {}

    public static class OutOfStockException extends RuntimeException {
        public OutOfStockException(String message) {
            super(message);
        }
    }

    public static class InventoryUnavailableException extends RuntimeException {
        public InventoryUnavailableException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private final RestClient http;

    public InventoryClient(RestClient inventoryRestClient) {
        this.http = inventoryRestClient;
    }

    // Order matters: Resilience4j wraps Retry around CircuitBreaker, so each retry
    // attempt is recorded by the breaker, and the fallback sits on the outermost
    // layer where it sees the final outcome (after retries, or "breaker open").
    @Retry(name = "inventory", fallbackMethod = "reserveFallback")
    @CircuitBreaker(name = "inventory")
    public Reservation reserve(String orderId, String sku, int quantity) {
        return http.post()
                .uri("/api/inventory/reservations")
                .body(Map.of("orderId", orderId, "sku", sku, "quantity", quantity))
                .retrieve()
                .onStatus(status -> status.value() == HttpStatus.CONFLICT.value()
                                || status.value() == HttpStatus.NOT_FOUND.value(),
                        (request, response) -> {
                            throw new OutOfStockException(
                                    response.getStatusCode().value() == 404 ? "unknown sku " + sku
                                            : "not enough stock for " + sku);
                        })
                .body(Reservation.class);
    }

    @SuppressWarnings("unused") // invoked by Resilience4j
    private Reservation reserveFallback(String orderId, String sku, int quantity, Throwable cause) {
        if (cause instanceof OutOfStockException outOfStock) {
            throw outOfStock; // a business answer, pass it through unchanged
        }
        log.warn("inventory unavailable for order {}: {}", orderId, cause.toString());
        throw new InventoryUnavailableException("inventory service unavailable, please retry shortly", cause);
    }
}
