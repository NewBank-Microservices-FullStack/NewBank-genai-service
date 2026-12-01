package com.newbank.microservices.genai;

import java.time.Duration;

import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.HttpClientSettings;
import org.springframework.cloud.client.loadbalancer.LoadBalanced;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.TaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.web.client.RestClient;

/**
 * #8: shared load-balanced RestClient with connect/read timeouts and
 * {@code X-Correlation-ID} propagation, plus a bounded executor for async
 * advisor vector store refreshes.
 */
@Configuration
public class ResilientClientConfig {

    @Bean
    @LoadBalanced
    RestClient.Builder loadBalancedRestClientBuilder() {
        HttpClientSettings settings = HttpClientSettings.defaults()
            .withConnectTimeout(Duration.ofSeconds(2))
            .withReadTimeout(Duration.ofSeconds(5));
        return RestClient.builder()
            .requestFactory(ClientHttpRequestFactoryBuilder.detect().build(settings))
            .requestInterceptor((request, body, execution) -> {
                String corrId = CorrelationIdFilter.currentCorrelationId();
                if (!"none".equals(corrId)
                        && !request.getHeaders().containsHeader(CorrelationIdFilter.HEADER_CORRELATION_ID)) {
                    request.getHeaders().add(CorrelationIdFilter.HEADER_CORRELATION_ID, corrId);
                }
                return execution.execute(request, body);
            });
    }

    @Bean(name = "advisorRefreshExecutor")
    TaskExecutor advisorRefreshExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(2);
        executor.setQueueCapacity(4);
        executor.setThreadNamePrefix("advisor-refresh-");
        executor.initialize();
        return executor;
    }
}
