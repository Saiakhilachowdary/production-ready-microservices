package io.github.saiakhilachowdary.inventory;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.concurrent.ThreadLocalRandom;

@Configuration
public class ChaosInterceptor implements HandlerInterceptor, WebMvcConfigurer {

    private final ChaosSettings chaos;

    public ChaosInterceptor(ChaosSettings chaos) {
        this.chaos = chaos;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this).addPathPatterns("/api/**");
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws Exception {
        if (chaos.latencyMs() > 0) {
            Thread.sleep(chaos.latencyMs());
        }
        if (chaos.failureRate() > 0 && ThreadLocalRandom.current().nextDouble() < chaos.failureRate()) {
            response.sendError(HttpServletResponse.SC_SERVICE_UNAVAILABLE, "chaos: injected failure");
            return false;
        }
        return true;
    }
}
