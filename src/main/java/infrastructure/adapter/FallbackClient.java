// TODO(reto): archivo stubbeado; implementa los cuerpos.
package infrastructure.adapter;

import domain.model.Response;
import domain.port.FallbackService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

import java.util.Map;

@Component
public class FallbackClient implements FallbackService<Object> {

    private static final Logger log = LoggerFactory.getLogger(FallbackClient.class);
    private static final String FALLBACK_STATUS = "DEGRADED";
    private static final String FALLBACK_MESSAGE = "Service temporarily unavailable. Using fallback response.";

    public Mono<Response> getFallbackResponse() {
        log.info("Devolviendo respuesta de fallback por defecto");
        Map<String, Object> fallbackPayload = Map.of("status", FALLBACK_STATUS);
        return Mono.just(new Response<>(false, FALLBACK_MESSAGE, fallbackPayload, FALLBACK_STATUS));
    }

    public <T> Mono<Response<T>> getFallbackResponseFor(Class<T> dataType) {
        String typeName = dataType != null ? dataType.getSimpleName() : "Unknown";
        log.warn("Devolviendo respuesta de fallback tipada para: {}", typeName);
        return Mono.just(Response.failure(
                FALLBACK_MESSAGE + " (type: " + typeName + ")",
                FALLBACK_STATUS
        ));
    }

    @Override
    public Mono<Response<Object>> executeFallback(Throwable throwable) {
        String cause = (throwable != null && throwable.getMessage() != null)
                ? throwable.getMessage()
                : "External service failure";
        log.warn("Ejecutando fallback reactivo por error: {}", cause);

        Map<String, Object> fallbackPayload = Map.of(
                "status", FALLBACK_STATUS,
                "reason", cause
        );
        return Mono.just(new Response<>(false, FALLBACK_MESSAGE, fallbackPayload, FALLBACK_STATUS));
    }
}