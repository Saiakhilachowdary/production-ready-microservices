package io.github.saiakhilachowdary.inventory;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Fault injection for demos and tests: make this service slow or flaky on
 * purpose, then watch the order service's circuit breaker react.
 * Set at startup (CHAOS_FAILURE_RATE, CHAOS_LATENCY_MS) or at runtime via
 * POST /admin/chaos.
 */
@Component
public class ChaosSettings {

    private volatile double failureRate;
    private volatile long latencyMs;

    public ChaosSettings(@Value("${chaos.failure-rate:0}") double failureRate,
                         @Value("${chaos.latency-ms:0}") long latencyMs) {
        update(failureRate, latencyMs);
    }

    public void update(double failureRate, long latencyMs) {
        if (failureRate < 0 || failureRate > 1 || latencyMs < 0 || latencyMs > 30_000) {
            throw new IllegalArgumentException("failureRate must be 0..1 and latencyMs 0..30000");
        }
        this.failureRate = failureRate;
        this.latencyMs = latencyMs;
    }

    public double failureRate() {
        return failureRate;
    }

    public long latencyMs() {
        return latencyMs;
    }
}
