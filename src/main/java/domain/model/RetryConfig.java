// TODO(reto): archivo stubbeado; implementa los cuerpos.
package domain.model;

import java.io.IOException;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.TimeoutException;

public record RetryConfig(
        int maxAttempts,
        Duration waitDuration,
        Class<? extends Throwable>[] retryExceptions) {

    public RetryConfig {
        Objects.requireNonNull(waitDuration, "Wait duration cannot be null");
        if (maxAttempts <= 0) {
            throw new IllegalArgumentException("Max attempts must be positive");
        }
        if (retryExceptions == null || retryExceptions.length == 0) {
            throw new IllegalArgumentException("At least one retry exception must be specified");
        }
    }

    public static RetryConfig defaultConfig() {
        return new RetryConfig(
                3,
                Duration.ofMillis(500),
                new Class[]{IOException.class, TimeoutException.class, RuntimeException.class}
        );
    }
}