# Análisis de Requisitos de Resiliencia — Sistema de Banca

## 1. Contexto y Fuentes de Fallo
En un sistema bancario reactivo basado en **Java 21**, **Spring Boot** y **Spring WebFlux (Project Reactor)**, las operaciones críticas (pagos, transferencias y consultas de cuentas) dependen de servicios internos y proveedores externos expuestos a cuatro tipos principales de fallos:

- **Fallos transitorios:** microcortes de red, latencia puntual, `IOException`, `TimeoutException` o respuestas HTTP `503 Service Unavailable`.
- **Degradación prolongada de dependencias:** caídas totales o respuestas lentas sostenidas en pasarelas de pago o servicios de cuentas que provocan fallos en cascada.
- **Saturación de recursos:** picos de concurrencia (quincenas, cierres contables, campañas) que agotan conexiones y degradan servicios no relacionados.
- **Sobrecarga hacia terceros:** exceso de solicitudes por segundo que dispara bloqueos de cuota o rechazos masivos en APIs externas.

---

## 2. Mecanismos de Resiliencia Requeridos

Los patrones de resiliencia son mecanismos de tolerancia a fallos que aíslan errores, protegen recursos compartidos y evitan el colapso de funcionalidades críticas del banco.

| Patrón | ¿Para qué sirve en banca? | ¿Cómo se implementa en este proyecto? |
| :--- | :--- | :--- |
| **Retry** | Recuperarse automáticamente de fallos temporales sin interrumpir la transacción del cliente. | `Resilience4j Retry` integrado mediante `RetryOperator.of(retry)` sobre `Mono.defer(...)`, con intentos máximos, tiempo de espera configurable y filtrado de excepciones. |
| **Fallback** | Entregar una respuesta degradada y controlada cuando el servicio externo no logra responder tras agotar las protecciones. | Puerto de dominio `FallbackService` implementado por el adaptador `FallbackClient`, invocado con `.onErrorResume(...)` en el flujo reactivo. |
| **Circuit Breaker** | Detener temporalmente llamadas a un servicio que falla de forma repetida, evitando fallos en cascada y dándole margen de recuperación. | `Resilience4j CircuitBreaker` con `CircuitBreakerOperator.of(circuitBreaker)` envolviendo llamadas reactivas (`WebClient` no incluye Circuit Breaker nativo; requiere una librería como Resilience4j para gestionar los estados `CLOSED`, `OPEN` y `HALF_OPEN`). |
| **Bulkhead** | Aislar la concurrencia por servicio externo para que la saturación de un módulo (ej. pagos) no bloquee recursos de otro (ej. cuentas). | `Resilience4j Bulkhead` (basado en semáforo) con `BulkheadOperator.of(bulkhead)`, limitando llamadas concurrentes (`maxConcurrentCalls`) y espera máxima (`maxWaitDuration`). |
| **RateLimit** | Proteger servicios externos e internos contra sobrecarga limitando el volumen de peticiones en una ventana de tiempo fija. | `Resilience4j RateLimiter` con `RateLimiterOperator.of(rateLimiter)`, rechazando el exceso con un error controlado (`RATE_LIMIT_EXCEEDED` / estado HTTP `429 Too Many Requests` en capa web). |

---

## 3. Configuración del Entorno y Arquitectura

### Stack y dependencias verificadas (`pom.xml`)
- **Lenguaje y Runtime:** Java 21.
- **Framework reactivo:** `spring-boot-starter-webflux`, `reactor-core` y `reactor-test`.
- **Resiliencia:** `io.github.resilience4j:resilience4j-reactor:2.4.0` y `io.github.resilience4j:resilience4j-spring-boot3:2.4.0`.
- **Observabilidad y validación:** `spring-boot-starter-actuator` (exponiendo `health`, `metrics`, `circuitbreakers`, `retry`, `bulkhead`, `ratelimiter`) y `spring-boot-starter-validation`.

### Arquitectura Hexagonal / Clean Reactiva
- **Dominio (`domain.model`, `domain.port`):** define modelos inmutables (`Response`, `RetryConfig`, `CircuitBreakerConfig`, `BulkheadConfig`, `RateLimiterConfig`) y el puerto `FallbackService`. No depende de infraestructura.
- **Aplicación (`application.service`):** concentra la orquestación de resiliencia (`RetryService`, `CircuitBreakerService`, `BulkheadService`, `RateLimiterService`).
- **Infraestructura (`infrastructure.adapter`):** implementa los puertos de salida (`FallbackClient`) y la configuración externa en `src/main/resources/application.yml`.

---

## 4. Decisiones Técnicas y Errores Comunes en Banca

### Decisiones clave que implica su implementación
1. **Idempotencia antes de reintentar:** solo se deben reintentar operaciones de lectura o mutaciones bancarias protegidas con clave de idempotencia para evitar cobros o transferencias duplicadas.
2. **Clasificación de excepciones:** registrar y reintentar únicamente fallos técnicos (`IOException`, `TimeoutException`, errores `5xx`), ignorando errores de negocio o validación (`IllegalArgumentException`, `400 Bad Request`).
3. **Orden de composición de operadores:** al combinar patrones en un pipeline reactivo, definir explícitamente si cada reintento cuenta como fallo individual para el Circuit Breaker y garantizar que el Fallback quede como última red de contención.
4. **Calibración de umbrales por criticidad:** configurar instancias diferenciadas en `application.yml` (`paymentService` más estricto en concurrencia y tasa de error que `accountService`).

### Errores comunes a evitar
- **Asumir que `WebClient` trae Circuit Breaker nativo:** `WebClient` gestiona llamadas HTTP no bloqueantes, pero no mantiene máquinas de estado de circuito; siempre debe combinarse con Resilience4j.
- **Bloquear hilos de WebFlux:** usar `.block()` o decoradores síncronos en lugar de `.transformDeferred(...)` con los operadores de `resilience4j-reactor`.
- **Olvidar `Mono.defer(...)`:** sin evaluación diferida, `RetryOperator` vuelve a suscribirse al mismo error cacheado sin re-ejecutar el `Supplier`.
- **Reintentos sin límite ni backoff (retry storms):** multiplicar la carga sobre un servicio externo que ya está degradado, empeorando el incidente.
- **Ocultar errores críticos en el Fallback:** devolver respuestas silenciosas de éxito en transacciones financieras en lugar de marcar claramente el estado degradado (`DEGRADED` / `PENDING`) y registrar logs y métricas.

---

## 5. Estrategia de Verificación
- **Fase 1 (Entorno):** `ResilienceConfigurationAcceptanceTest` valida las dependencias en `pom.xml` y la compatibilidad en ejecución entre Resilience4j y Project Reactor.
- **Fases 2 a 4 (Comportamiento):** pruebas reactivas con `StepVerifier` cubriendo éxito, fallo transitorio, fallo permanente con Fallback, transición `CLOSED -> OPEN -> HALF_OPEN` del Circuit Breaker, saturación del Bulkhead y rechazo por exceso en RateLimit.