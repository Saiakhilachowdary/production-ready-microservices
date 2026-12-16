package io.github.saiakhilachowdary.inventory;

import io.github.saiakhilachowdary.inventory.InventoryService.InsufficientStockException;
import io.github.saiakhilachowdary.inventory.InventoryService.UnknownSkuException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class InventoryServiceTest {

    InventoryService inventory = new InventoryService(new SimpleMeterRegistry());

    @Test
    void reservationDecrementsStock() {
        inventory.reserve("o1", "SKU-LAPTOP", 5);
        assertThat(inventory.available("SKU-LAPTOP")).isEqualTo(20);
    }

    @Test
    void sameOrderIdReservesOnlyOnce() {
        inventory.reserve("o1", "SKU-LAPTOP", 5);
        inventory.reserve("o1", "SKU-LAPTOP", 5); // retried request
        assertThat(inventory.available("SKU-LAPTOP")).isEqualTo(20);
    }

    @Test
    void insufficientStockIsRejectedWithoutChange() {
        assertThatThrownBy(() -> inventory.reserve("o1", "SKU-LIMITED", 2))
                .isInstanceOf(InsufficientStockException.class);
        assertThat(inventory.available("SKU-LIMITED")).isEqualTo(1);
    }

    @Test
    void unknownSku() {
        assertThatThrownBy(() -> inventory.available("NOPE")).isInstanceOf(UnknownSkuException.class);
    }

    @Test
    void concurrentReservationsNeverOversell() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(16);
        AtomicInteger succeeded = new AtomicInteger();
        for (int i = 0; i < 100; i++) {
            String orderId = "order-" + i;
            pool.submit(() -> {
                try {
                    inventory.reserve(orderId, "SKU-LAPTOP", 1);
                    succeeded.incrementAndGet();
                } catch (InsufficientStockException ignored) {
                    // expected once stock runs out
                }
            });
        }
        pool.shutdown();
        assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        assertThat(succeeded.get()).isEqualTo(25);
        assertThat(inventory.available("SKU-LAPTOP")).isZero();
    }
}
