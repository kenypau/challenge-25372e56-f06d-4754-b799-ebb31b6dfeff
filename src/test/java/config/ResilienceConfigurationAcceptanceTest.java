package config;
import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.ratelimiter.RateLimiter;
import io.github.resilience4j.reactor.circuitbreaker.operator.CircuitBreakerOperator;
import io.github.resilience4j.reactor.retry.RetryOperator;
import io.github.resilience4j.retry.Retry;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
public class ResilienceConfigurationAcceptanceTest {

    @Test
    void pomShouldDeclareResilience4jReactorAndWebFluxDependencies() throws IOException {
        String pomContent = Files.readString(Path.of("pom.xml"));

        assertTrue(pomContent.contains("<artifactId>resilience4j-reactor</artifactId>"),
                "Debe incluir resilience4j-reactor");
        assertTrue(pomContent.contains("<artifactId>resilience4j-spring-boot3</artifactId>"),
                "Debe incluir resilience4j-spring-boot3");
        assertTrue(pomContent.contains("<artifactId>reactor-core</artifactId>"),
                "Debe incluir reactor-core");
        assertTrue(pomContent.contains("<artifactId>reactor-test</artifactId>"),
                "Debe incluir reactor-test");
        assertTrue(pomContent.contains("<artifactId>spring-boot-starter-webflux</artifactId>"),
                "Debe incluir spring-boot-starter-webflux");
    }

    @Test
    void resilience4jAndProjectReactorOperatorsShouldBeCompatible() {
        Retry retry = Retry.ofDefaults("acceptance-retry");
        CircuitBreaker circuitBreaker = CircuitBreaker.ofDefaults("acceptance-cb");
        Bulkhead bulkhead = Bulkhead.ofDefaults("acceptance-bulkhead");
        RateLimiter rateLimiter = RateLimiter.ofDefaults("acceptance-rl");

        assertNotNull(bulkhead);
        assertNotNull(rateLimiter);

        Mono<String> pipeline = Mono.just("ok")
                .transformDeferred(CircuitBreakerOperator.of(circuitBreaker))
                .transformDeferred(RetryOperator.of(retry));

        StepVerifier.create(pipeline)
                .expectNext("ok")
                .verifyComplete();
    }
}
