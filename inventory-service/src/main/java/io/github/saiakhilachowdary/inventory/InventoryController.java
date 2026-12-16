package io.github.saiakhilachowdary.inventory;

import io.github.saiakhilachowdary.inventory.InventoryService.InsufficientStockException;
import io.github.saiakhilachowdary.inventory.InventoryService.Reservation;
import io.github.saiakhilachowdary.inventory.InventoryService.UnknownSkuException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
public class InventoryController {

    public record ReserveRequest(@NotBlank String orderId, @NotBlank String sku, @Min(1) @Max(100) int quantity) {}

    public record ChaosRequest(double failureRate, long latencyMs) {}

    private final InventoryService inventory;
    private final ChaosSettings chaos;

    public InventoryController(InventoryService inventory, ChaosSettings chaos) {
        this.inventory = inventory;
        this.chaos = chaos;
    }

    @GetMapping("/api/inventory/{sku}")
    public Map<String, Object> stock(@PathVariable String sku) {
        return Map.of("sku", sku, "available", inventory.available(sku));
    }

    @PostMapping("/api/inventory/reservations")
    public Reservation reserve(@Valid @RequestBody ReserveRequest request) {
        return inventory.reserve(request.orderId(), request.sku(), request.quantity());
    }

    /** Demo-only control plane. In a real cluster this would sit behind auth or not exist. */
    @PostMapping("/admin/chaos")
    public Map<String, Object> setChaos(@RequestBody ChaosRequest request) {
        chaos.update(request.failureRate(), request.latencyMs());
        return Map.of("failureRate", chaos.failureRate(), "latencyMs", chaos.latencyMs());
    }

    @PostMapping("/admin/reset")
    public Map<String, Object> reset() {
        inventory.reset();
        chaos.update(0, 0);
        return Map.of("reset", true);
    }

    @ExceptionHandler(UnknownSkuException.class)
    ProblemDetail unknown(UnknownSkuException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, e.getMessage());
    }

    @ExceptionHandler(InsufficientStockException.class)
    ProblemDetail insufficient(InsufficientStockException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail badRequest(IllegalArgumentException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
    }
}
