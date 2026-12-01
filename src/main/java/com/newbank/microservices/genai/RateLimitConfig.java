package com.newbank.microservices.genai;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import io.github.resilience4j.ratelimiter.RateLimiter;
import io.github.resilience4j.ratelimiter.RateLimiterConfig;
import io.github.resilience4j.ratelimiter.RateLimiterRegistry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * #1: bounded per-user rate limiting. One Resilience4j limiter per caller id
 * (JWT subject), bounded to prevent unbounded heap growth under identity rotation.
 */
@Configuration
public class RateLimitConfig {

    public static final int MAX_TRACKED_USERS = 10_000;

    @Bean
    RateLimiterRegistry rateLimiterRegistry(
            @Value("${newbank.genai.rate-limit-per-minute:30}") int perMinute) {
        RateLimiterConfig cfg = RateLimiterConfig.custom()
            .limitForPeriod(perMinute)
            .limitRefreshPeriod(Duration.ofMinutes(1))
            .timeoutDuration(Duration.ZERO)
            .build();
        return RateLimiterRegistry.of(cfg);
    }

    @Bean
    ConcurrentHashMap<String, RateLimiter> perUserLimiters() {
        return new BoundedRateLimiterMap(MAX_TRACKED_USERS);
    }

    static final class BoundedRateLimiterMap extends ConcurrentHashMap<String, RateLimiter> {
        private final int maxSize;

        BoundedRateLimiterMap(int maxSize) {
            this.maxSize = maxSize;
        }

        @Override
        public RateLimiter computeIfAbsent(String key,
                java.util.function.Function<? super String, ? extends RateLimiter> mappingFunction) {
            if (!containsKey(key) && size() >= maxSize) {
                String victim = keySet().stream().findFirst().orElse(null);
                if (victim != null) {
                    remove(victim);
                }
            }
            return super.computeIfAbsent(key, mappingFunction);
        }

        @Override
        public RateLimiter put(String key, RateLimiter value) {
            if (!containsKey(key) && size() >= maxSize) {
                Map.Entry<String, RateLimiter> victim = entrySet().stream().findFirst().orElse(null);
                if (victim != null) {
                    remove(victim.getKey());
                }
            }
            return super.put(key, value);
        }
    }
}
