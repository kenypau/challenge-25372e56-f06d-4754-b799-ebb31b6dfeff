// TODO(reto): archivo stubbeado; implementa los cuerpos.
package application.service;

import domain.model.CircuitBreakerConfig;
import domain.model.Response;
import domain.port.FallbackService;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.reactor.circuitbreaker.operator.CircuitBreakerOperator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.util.function.Supplier;

@Service
public class CircuitBreakerService {

    private static final Logger log = LoggerFactory.getLogger(CircuitBreakerService.class);
    private static final String DEFAULT_CB_NAME = "banking-circuit-breaker";

    private final FallbackService<?> fallbackService;
    private final CircuitBreakerRegistry circuitBreakerRegistry;

    public CircuitBreakerService(FallbackService<?> fallbackService) {
        this.fallbackService = fallbackService;
        this.circuitBreakerRegistry = CircuitBreakerRegistry.ofDefaults();
    }

    public Mono<Response> executeWithCircuitBreaker(
            Supplier<Mono<Response>> operation,
            io.github.resilience4j.circuitbreaker.CircuitBreakerConfig config) {
        return executeInternal(operation, DEFAULT_CB_NAME, config);
    }

    public Mono<Response> executeWithCircuitBreakerConfig(
            Supplier<Mono<Response>> operation,
            CircuitBreakerConfig config) {

        io.github.resilience4j.circuitbreaker.CircuitBreakerConfig.Builder builder =
                io.github.resilience4j.circuitbreaker.CircuitBreakerConfig.custom()
                        .failureRateThreshold(config.failureRateThreshold())
                        .waitDurationInOpenState(config.waitDurationInOpenState())
                        .slidingWindowType(io.github.resilience4j.circuitbreaker.CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                        .slidingWindowSize(config.ringBufferSizeInClosedState())
                        .minimumNumberOfCalls(config.ringBufferSizeInClosedState())
                        .permittedNumberOfCallsInHalfOpenState(config.ringBufferSizeInHalfOpenState())
                        .recordExceptions(config.recordExceptions());

        if (config.ignoreExceptions() != null && config.ignoreExceptions().length > 0) {
            builder.ignoreExceptions(config.ignoreExceptions());
        }

        return executeInternal(operation, DEFAULT_CB_NAME, builder.build());
    }

    private Mono<Response> executeInternal(
            Supplier<Mono<Response>> operation,
            String name,
            io.github.resilience4j.circuitbreaker.CircuitBreakerConfig resilienceConfig) {

        boolean isNew = circuitBreakerRegistry.find(name).isEmpty();
        CircuitBreaker circuitBreaker = circuitBreakerRegistry.circuitBreaker(name, resilienceConfig);

        if (isNew) {
            circuitBreaker.getEventPublisher().onStateTransition(event ->
                    log.warn("CircuitBreaker '{}' cambió de estado: {}",
                            event.getCircuitBreakerName(),
                            event.getStateTransition()));
        }

        return Mono.defer(operation)
                .transformDeferred(CircuitBreakerOperator.of(circuitBreaker))
                .onErrorResume(this::applyFallback);
    }

    @SuppressWarnings("rawtypes")
    private Mono<Response> applyFallback(Throwable error) {
        if (error instanceof CallNotPermittedException) {
            log.warn("CircuitBreaker ABIERTO: solicitud rechazada rápido sin invocar al servicio externo");
        } else {
            log.error("Fallo en servicio externo capturado por CircuitBreaker: {}", error.getMessage());
        }
        return fallbackService.executeFallback(error).map(response -> (Response) response);
    }

    public CircuitBreaker.State getCircuitBreakerState() {
        return circuitBreakerRegistry.find(DEFAULT_CB_NAME)
                .map(CircuitBreaker::getState)
                .orElse(CircuitBreaker.State.CLOSED);
    }
}