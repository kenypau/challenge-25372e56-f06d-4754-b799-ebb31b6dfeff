// TODO(reto): archivo stubbeado; implementa los cuerpos.
package application.service;

import domain.model.BulkheadConfig;
import domain.model.Response;
import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.reactor.bulkhead.operator.BulkheadOperator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.function.Supplier;

@Service
public class BulkheadService {

    private static final Logger log = LoggerFactory.getLogger(BulkheadService.class);
    private static final String DEFAULT_BULKHEAD_NAME = "banking-bulkhead";
    public static final String BULKHEAD_FULL_CODE = "BULKHEAD_FULL";

    private final BulkheadRegistry bulkheadRegistry;

    public BulkheadService() {
        this.bulkheadRegistry = BulkheadRegistry.ofDefaults();
    }

    public Mono<Response> executeWithBulkhead(Supplier<Mono<Response>> operation, BulkheadConfig config) {
        return executeWithBulkheadConfig(operation, config);
    }

    public Mono<Response> executeWithBulkheadConfig(Supplier<Mono<Response>> operation, BulkheadConfig config) {
        io.github.resilience4j.bulkhead.BulkheadConfig resilienceConfig =
                io.github.resilience4j.bulkhead.BulkheadConfig.custom()
                        .maxConcurrentCalls(config.maxConcurrentCalls())
                        .maxWaitDuration(Duration.ofMillis(config.maxWaitDurationMillis()))
                        .build();

        boolean isNew = bulkheadRegistry.find(DEFAULT_BULKHEAD_NAME).isEmpty();
        Bulkhead bulkhead = bulkheadRegistry.bulkhead(DEFAULT_BULKHEAD_NAME, resilienceConfig);

        if (isNew) {
            bulkhead.getEventPublisher().onCallRejected(event ->
                    log.warn("Bulkhead '{}' saturado: solicitud rechazada por exceso de concurrencia",
                            event.getBulkheadName()));
        }

        return Mono.defer(operation)
                .transformDeferred(BulkheadOperator.of(bulkhead))
                .onErrorResume(BulkheadFullException.class, ex -> {
                    log.warn("Límite de concurrencia alcanzado: {}", ex.getMessage());
                    return Mono.just(Response.failure(
                            "Servicio saturado temporalmente. Demasiadas solicitudes concurrentes.",
                            BULKHEAD_FULL_CODE
                    ));
                });
    }

    public int getAvailableConcurrentCalls() {
        return bulkheadRegistry.find(DEFAULT_BULKHEAD_NAME)
                .map(bulkhead -> bulkhead.getMetrics().getAvailableConcurrentCalls())
                .orElse(0);
    }
}