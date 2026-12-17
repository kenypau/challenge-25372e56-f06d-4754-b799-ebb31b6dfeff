package config;
import application.service.BulkheadService;
import application.service.CircuitBreakerService;
import domain.model.BulkheadConfig;
import domain.model.CircuitBreakerConfig;
import domain.model.Response;
import infrastructure.adapter.FallbackClient;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
public class CircuitBreakerAndBulkheadAcceptanceTest {
    private CircuitBreakerService circuitBreakerService;
    private BulkheadService bulkheadService;

    @BeforeEach
    void setUp() {
        FallbackClient fallbackClient = new FallbackClient();
        circuitBreakerService = new CircuitBreakerService(fallbackClient);
        bulkheadService = new BulkheadService();
    }

    @Test
    void circuitBreakerShouldOpenAfterFailuresRejectFastAndCloseUponRecovery() throws InterruptedException {
        AtomicInteger externalServiceCalls = new AtomicInteger(0);

        @SuppressWarnings("unchecked")
        CircuitBreakerConfig config = new CircuitBreakerConfig(
                50,                         // 50% de fallos abre el circuito
                Duration.ofMillis(150),     // permanece OPEN 150ms antes de pasar a HALF_OPEN
                2,                          // 2 llamadas exitosas en HALF_OPEN para volver a CLOSED
                4,                          // ventana de 4 llamadas en CLOSED
                new Class[]{IOException.class},
                new Class[]{IllegalArgumentException.class}
        );

        // 1. Provocamos 4 fallos consecutivos (100% > 50%) -> el circuito debe abrirse
        for (int i = 0; i < 4; i++) {
            StepVerifier.create(circuitBreakerService.executeWithCircuitBreakerConfig(() -> {
                        externalServiceCalls.incrementAndGet();
                        return Mono.error(new IOException("Core bancario no responde"));
                    }, config))
                    .assertNext(response -> {
                        assertFalse(response.isSuccess());
                        assertEquals("DEGRADED", response.errorCode());
                    })
                    .verifyComplete();
        }

        assertEquals(4, externalServiceCalls.get());
        assertEquals(CircuitBreaker.State.OPEN, circuitBreakerService.getCircuitBreakerState());

        // 2. Con el circuito OPEN, una nueva solicitud NO debe invocar al servicio externo (fail-fast)
        StepVerifier.create(circuitBreakerService.executeWithCircuitBreakerConfig(() -> {
                    externalServiceCalls.incrementAndGet();
                    return Mono.just(Response.success("NO-DEBERIA-EJECUTARSE", "OK"));
                }, config))
                .assertNext(response -> {
                    assertFalse(response.isSuccess());
                    assertEquals("DEGRADED", response.errorCode());
                })
                .verifyComplete();

        // Confirmamos que el contador sigue en 4 (la llamada fue bloqueada por el Circuit Breaker)
        assertEquals(4, externalServiceCalls.get());

        // 3. Esperamos a que pase waitDurationInOpenState para permitir pruebas en HALF_OPEN
        Thread.sleep(200);

        // 4. Ejecutamos 2 llamadas exitosas -> pasa por HALF_OPEN y vuelve a CLOSED
        for (int i = 0; i < 2; i++) {
            StepVerifier.create(circuitBreakerService.executeWithCircuitBreakerConfig(() -> {
                        externalServiceCalls.incrementAndGet();
                        return Mono.just(Response.success("TX-RECUPERADA", "Servicio restaurado"));
                    }, config))
                    .assertNext(response -> {
                        assertTrue(response.isSuccess());
                        assertEquals("TX-RECUPERADA", response.data());
                    })
                    .verifyComplete();
        }

        assertEquals(6, externalServiceCalls.get());
        assertEquals(CircuitBreaker.State.CLOSED, circuitBreakerService.getCircuitBreakerState());
    }

    @Test
    void circuitBreakerShouldIgnoreBusinessExceptionsAndStayClosed() {
        @SuppressWarnings("unchecked")
        CircuitBreakerConfig config = new CircuitBreakerConfig(
                50,
                Duration.ofSeconds(10),
                2,
                4,
                new Class[]{IOException.class},
                new Class[]{IllegalArgumentException.class}
        );

        // 4 errores de validación no deben abrir el circuito porque están en ignoreExceptions
        for (int i = 0; i < 4; i++) {
            StepVerifier.create(circuitBreakerService.executeWithCircuitBreakerConfig(
                            () -> Mono.error(new IllegalArgumentException("Monto negativo")),
                            config))
                    .assertNext(response -> assertFalse(response.isSuccess()))
                    .verifyComplete();
        }

        assertEquals(CircuitBreaker.State.CLOSED, circuitBreakerService.getCircuitBreakerState());
    }

    @Test
    void bulkheadShouldRejectExcessConcurrentCallsAndRecoverWhenSlotsRelease() {
        // Solo permite 2 llamadas simultáneas y 0ms de espera -> la 3ra se rechaza al instante
        BulkheadConfig config = new BulkheadConfig(2, 0);

        Mono<Response> call1 = bulkheadService.executeWithBulkhead(
                () -> Mono.delay(Duration.ofMillis(250))
                        .thenReturn(Response.success("PAGO-1", "Procesado")),
                config);

        Mono<Response> call2 = bulkheadService.executeWithBulkhead(
                () -> Mono.delay(Duration.ofMillis(250))
                        .thenReturn(Response.success("PAGO-2", "Procesado")),
                config);

        Mono<Response> call3 = bulkheadService.executeWithBulkhead(
                () -> Mono.delay(Duration.ofMillis(250))
                        .thenReturn(Response.success("PAGO-3", "Procesado")),
                config);

        // Flux.merge suscribe las 3 operaciones en paralelo al mismo tiempo
        Mono<List<Response>> concurrentExecution = Flux.merge(call1, call2, call3).collectList();

        StepVerifier.create(concurrentExecution)
                .assertNext(responses -> {
                    assertEquals(3, responses.size());
                    long succeeded = responses.stream().filter(Response::isSuccess).count();
                    long rejected = responses.stream()
                            .filter(r -> !r.isSuccess() && BulkheadService.BULKHEAD_FULL_CODE.equals(r.errorCode()))
                            .count();

                    assertEquals(2, succeeded, "Deben completarse exactamente 2 llamadas concurrentes");
                    assertEquals(1, rejected, "La 3ra llamada debe ser rechazada por saturación del Bulkhead");
                })
                .verifyComplete();

        // Una vez liberados los cupos, una nueva llamada debe procesarse sin problemas
        StepVerifier.create(bulkheadService.executeWithBulkhead(
                        () -> Mono.just(Response.success("PAGO-4", "Cupo liberado")),
                        config))
                .assertNext(response -> {
                    assertTrue(response.isSuccess());
                    assertEquals("PAGO-4", response.data());
                })
                .verifyComplete();
    }
}
