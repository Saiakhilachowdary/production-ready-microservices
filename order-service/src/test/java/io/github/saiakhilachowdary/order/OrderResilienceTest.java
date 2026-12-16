package io.github.saiakhilachowdary.order;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Drives order-service against a fake inventory-service (WireMock) to prove
 * the resilience behaviour: retries, timeouts, circuit breaking and
 * business errors that must NOT trip the breaker.
 */
@SpringBootTest(properties = {
        "inventory.read-timeout=500ms",
        "resilience4j.retry.instances.inventory.wait-duration=20ms",
        "resilience4j.circuitbreaker.instances.inventory.sliding-window-size=4",
        "resilience4j.circuitbreaker.instances.inventory.minimum-number-of-calls=4",
        "resilience4j.circuitbreaker.instances.inventory.wait-duration-in-open-state=60s",
        "resilience4j.circuitbreaker.instances.inventory.automatic-transition-from-open-to-half-open-enabled=false",
        "management.tracing.enabled=false"
})
@AutoConfigureMockMvc
@AutoConfigureObservability // Spring Boot turns metrics export off in tests; we want to assert on it
class OrderResilienceTest {

    private static final String RESERVE = "/api/inventory/reservations";

    @RegisterExtension
    static WireMockExtension inventory = WireMockExtension.newInstance()
            .options(wireMockConfig().dynamicPort())
            .build();

    @DynamicPropertySource
    static void inventoryUrl(DynamicPropertyRegistry registry) {
        registry.add("inventory.base-url", inventory::baseUrl);
    }

    @Autowired MockMvc mvc;
    @Autowired CircuitBreakerRegistry breakers;

    CircuitBreaker breaker() {
        return breakers.circuitBreaker("inventory");
    }

    @BeforeEach
    void reset() {
        inventory.resetAll();
        breaker().reset();
    }

    ResultActions placeOrder(String sku, int quantity) throws Exception {
        return mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/orders")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"sku\":\"" + sku + "\",\"quantity\":" + quantity + "}"));
    }

    void stubReserved() {
        inventory.stubFor(post(RESERVE).willReturn(
                okJson("{\"orderId\":\"x\",\"sku\":\"SKU-LAPTOP\",\"quantity\":1,\"remaining\":24}")));
    }

    @Test
    void happyPathConfirmsOrder() throws Exception {
        stubReserved();
        String body = placeOrder("SKU-LAPTOP", 1)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("CONFIRMED"))
                .andReturn().getResponse().getContentAsString();

        String id = body.replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        mvc.perform(get("/api/orders/" + id)).andExpect(status().isOk());
    }

    @Test
    void outOfStockIsABusinessAnswerNotAFailure() throws Exception {
        inventory.stubFor(post(RESERVE).willReturn(aResponse().withStatus(409)));

        for (int i = 0; i < 6; i++) {
            placeOrder("SKU-LIMITED", 5)
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.status").value("REJECTED"));
        }
        // Not retried (one call per order) and the breaker never opened.
        inventory.verify(6, postRequestedFor(urlEqualTo(RESERVE)));
        assertThat(breaker().getState()).isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @Test
    void transientErrorIsRetried() throws Exception {
        inventory.stubFor(post(RESERVE).inScenario("blip").whenScenarioStateIs(Scenario.STARTED)
                .willReturn(aResponse().withStatus(500)).willSetStateTo("recovered"));
        inventory.stubFor(post(RESERVE).inScenario("blip").whenScenarioStateIs("recovered")
                .willReturn(okJson("{\"orderId\":\"x\",\"sku\":\"SKU-LAPTOP\",\"quantity\":1,\"remaining\":24}")));

        placeOrder("SKU-LAPTOP", 1).andExpect(status().isCreated());
        inventory.verify(2, postRequestedFor(urlEqualTo(RESERVE)));
    }

    @Test
    void slowDependencyTimesOutInsteadOfHanging() throws Exception {
        inventory.stubFor(post(RESERVE).willReturn(okJson("{}").withFixedDelay(3_000)));

        long start = System.nanoTime();
        placeOrder("SKU-LAPTOP", 1)
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Retry-After", "5"));
        long elapsedMs = (System.nanoTime() - start) / 1_000_000;

        // 3 attempts x 500ms timeout + small backoff, far less than 3 x 3s.
        assertThat(elapsedMs).isLessThan(2_500);
    }

    @Test
    void repeatedFailuresOpenTheCircuitAndStopCallingInventory() throws Exception {
        inventory.stubFor(post(RESERVE).willReturn(aResponse().withStatus(503)));

        // Each order makes up to 3 attempts; after 4 recorded failures the breaker opens.
        placeOrder("SKU-LAPTOP", 1).andExpect(status().isServiceUnavailable());
        placeOrder("SKU-LAPTOP", 1).andExpect(status().isServiceUnavailable());
        assertThat(breaker().getState()).isEqualTo(CircuitBreaker.State.OPEN);

        int callsBefore = inventory.findAll(postRequestedFor(urlEqualTo(RESERVE))).size();
        long start = System.nanoTime();
        placeOrder("SKU-LAPTOP", 1).andExpect(status().isServiceUnavailable());
        long elapsedMs = (System.nanoTime() - start) / 1_000_000;

        // Open breaker: fail fast, no request reaches the struggling dependency.
        assertThat(inventory.findAll(postRequestedFor(urlEqualTo(RESERVE)))).hasSize(callsBefore);
        assertThat(elapsedMs).isLessThan(200);
    }

    @Test
    void breakerRecoversThroughHalfOpen() throws Exception {
        inventory.stubFor(post(RESERVE).willReturn(aResponse().withStatus(503)));
        placeOrder("SKU-LAPTOP", 1);
        placeOrder("SKU-LAPTOP", 1);
        assertThat(breaker().getState()).isEqualTo(CircuitBreaker.State.OPEN);

        // Dependency comes back; after the wait period the breaker lets trial calls through.
        inventory.resetAll();
        stubReserved();
        breaker().transitionToHalfOpenState();
        for (int i = 0; i < 3; i++) {
            placeOrder("SKU-LAPTOP", 1).andExpect(status().isCreated());
        }
        assertThat(breaker().getState()).isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @Test
    void validatesInput() throws Exception {
        placeOrder("", 1).andExpect(status().isBadRequest());
        placeOrder("SKU-LAPTOP", 0).andExpect(status().isBadRequest());
    }

    @Test
    void exposesProbesAndMetrics() throws Exception {
        mvc.perform(get("/actuator/health/liveness")).andExpect(status().isOk());
        mvc.perform(get("/actuator/health/readiness")).andExpect(status().isOk());
        stubReserved();
        placeOrder("SKU-LAPTOP", 1);
        String metrics = mvc.perform(get("/actuator/prometheus"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(metrics).contains("resilience4j_circuitbreaker_state").contains("orders_placed_total");
    }
}
