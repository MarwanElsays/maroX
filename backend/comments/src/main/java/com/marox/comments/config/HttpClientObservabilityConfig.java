package com.marox.comments.config;

import io.micrometer.context.ContextExecutorService;
import io.micrometer.context.ContextSnapshotFactory;
import io.micrometer.observation.ObservationRegistry;
import org.springframework.boot.restclient.RestClientCustomizer;
import org.springframework.boot.restclient.observation.ObservationRestClientCustomizer;
import org.springframework.cloud.circuitbreaker.resilience4j.Resilience4JCircuitBreakerFactory;
import org.springframework.cloud.client.circuitbreaker.Customizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.observation.ClientRequestObservationConvention;
import org.springframework.http.client.observation.DefaultClientRequestObservationConvention;

import java.util.concurrent.Executors;

@Configuration
public class HttpClientObservabilityConfig {

    /*
         Forces tracing instrumentation onto the outbound RestClient calls
     */
    @Bean
    RestClientCustomizer tracingRestClientCustomizer(ObservationRegistry observationRegistry) {
        ClientRequestObservationConvention convention = new DefaultClientRequestObservationConvention();
        return new ObservationRestClientCustomizer(observationRegistry, convention);
    }

    /*
    when circuit breaker blocks, it runs the protected call on a separate worker
    thread, that thread starts with no tracing context. This bean wraps the executor so it snapshots and
    carries the current trace over to that worker thread.
    */
    @Bean
    Customizer<Resilience4JCircuitBreakerFactory> contextPropagatingExecutorCustomizer() {
        ContextSnapshotFactory snapshotFactory = ContextSnapshotFactory.builder().build();
        return factory -> factory.configureExecutorService(
                ContextExecutorService.wrap(Executors.newCachedThreadPool(), snapshotFactory));
    }
}