package io.github.saiakhilachowdary.inventory;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "management.tracing.enabled=false")
@AutoConfigureMockMvc
class InventoryApiTest {

    @Autowired MockMvc mvc;

    @BeforeEach
    void reset() throws Exception {
        mvc.perform(post("/admin/reset"));
    }

    ResultActions reserve(String orderId, String sku, int qty) throws Exception {
        return mvc.perform(post("/api/inventory/reservations").contentType(MediaType.APPLICATION_JSON)
                .content("{\"orderId\":\"" + orderId + "\",\"sku\":\"" + sku + "\",\"quantity\":" + qty + "}"));
    }

    @Test
    void reserveAndReadStock() throws Exception {
        reserve("o1", "SKU-MONITOR", 3).andExpect(status().isOk()).andExpect(jsonPath("$.remaining").value(37));
        mvc.perform(get("/api/inventory/SKU-MONITOR")).andExpect(jsonPath("$.available").value(37));
    }

    @Test
    void outOfStockIs409AndUnknownSkuIs404() throws Exception {
        reserve("o1", "SKU-LIMITED", 5).andExpect(status().isConflict());
        reserve("o2", "NOPE", 1).andExpect(status().isNotFound());
    }

    @Test
    void invalidRequestIs400() throws Exception {
        reserve("o1", "SKU-LAPTOP", 0).andExpect(status().isBadRequest());
    }

    @Test
    void chaosModeInjectsFailures() throws Exception {
        mvc.perform(post("/admin/chaos").contentType(MediaType.APPLICATION_JSON)
                .content("{\"failureRate\":1.0,\"latencyMs\":0}")).andExpect(status().isOk());
        reserve("o1", "SKU-LAPTOP", 1).andExpect(status().isServiceUnavailable());
        mvc.perform(get("/actuator/health/readiness")).andExpect(status().isOk()); // probes unaffected
    }

    @Test
    void rejectsInvalidChaosSettings() throws Exception {
        mvc.perform(post("/admin/chaos").contentType(MediaType.APPLICATION_JSON)
                .content("{\"failureRate\":2.0,\"latencyMs\":0}")).andExpect(status().isBadRequest());
    }
}
