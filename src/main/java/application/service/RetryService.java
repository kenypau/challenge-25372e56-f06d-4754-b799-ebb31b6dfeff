// TODO(reto): archivo stubbeado; implementa los cuerpos.
package application.service;

import domain.model.Response;
import domain.model.RetryConfig;
import domain.port.FallbackService;
import io.github.resilience4j.reactor.retry.RetryOperator;
import io.github.resilience4j.retry.Retry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.function.Supplier;

@Service
public class RetryService {

    private static final Logger log = LoggerFactory.getLogger(RetryService.class);
    private final FallbackService<?> fallbackService;

    public RetryService(FallbackService<?> fallbackService) {
        this.fallbackService = fallbackService;
    }

    public Mono<Response> executeWithRetry(Supplier<Mono<Response>> operation, int maxRetries, Duration delay) {
        // En Resilience4j, maxAttempts = 1 intento inicial + N reintentos
        int totalAttempts = Math.max(1, maxRetries + 1);

        io.github.resilience4j.retry.RetryConfig resilienceConfig =
                io.github.resilience4j.retry.RetryConfig.custom()
                        .maxAttempts(totalAttempts)
                        .waitDuration(delay)
                        .ignoreExceptions(IllegalArgumentException.class)
                        .build();

        return executeInternal(operation, resilienceConfig, "banking-retry");
    }

    public Mono<Response> executeWithRetryConfig(Supplier<Mono<Response>> operation, RetryConfig config) {
        io.github.resilience4j.retry.RetryConfig resilienceConfig =
                io.github.resilience4j.retry.RetryConfig.custom()
                        .maxAttempts(config.maxAttempts())
                        .waitDuration(config.waitDuration())
                        .retryExceptions(config.retryExceptions())
                        .ignoreExceptions(IllegalArgumentException.class)
                        .build();

        return executeInternal(operation, resilienceConfig, "banking-retry-config");
    }

    @SuppressWarnings("rawtypes")
    private Mono<Response> executeInternal(
            Supplier<Mono<Response>> operation,
            io.github.resilience4j.retry.RetryConfig resilienceConfig,
            String retryName) {

        Retry retry = Retry.of(retryName, resilienceConfig);

        // Listener de eventos: deja rastro en logs cada vez que ocurre un reintento
        retry.getEventPublisher().onRetry(event ->
                log.warn("Reintento #{} para '{}' por error: {}",
                        event.getNumberOfRetryAttempts(),
                        event.getName(),
                        event.getLastThrowable().getMessage()));

        return Mono.defer(operation)
                .transformDeferred(RetryOperator.of(retry))
                .onErrorResume(error -> {
                    log.error("Operación falló tras agotar reintentos. Aplicando fallback: {}", error.getMessage());
                    return fallbackService.executeFallback(error).map(response -> (Response) response);
                });
    }
}