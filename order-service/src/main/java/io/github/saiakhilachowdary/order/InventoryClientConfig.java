package io.github.saiakhilachowdary.order;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.time.Duration;

@Configuration
public class InventoryClientConfig {

    /**
     * Every remote call needs a deadline. Without one, a hung inventory service
     * would hold order-service threads until they all run out.
     * Built from Spring's RestClient.Builder so tracing headers propagate automatically.
     */
    @Bean
    RestClient inventoryRestClient(RestClient.Builder builder,
                                   @Value("${inventory.base-url}") String baseUrl,
                                   @Value("${inventory.connect-timeout:1s}") Duration connectTimeout,
                                   @Value("${inventory.read-timeout:2s}") Duration readTimeout) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(connectTimeout);
        factory.setReadTimeout(readTimeout);
        return builder.baseUrl(baseUrl).requestFactory(factory).build();
    }
}
