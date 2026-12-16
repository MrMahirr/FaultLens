package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * Browser preflights: every HTTP method any controller uses must be allowed by CORS, otherwise the
 * browser never sends the real request (a PATCH once failed with 403 on its OPTIONS).
 */
class CorsPreflightIT extends AbstractIntegrationTest {
    private static final String ORIGIN = "http://localhost:3000";

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping handlerMapping;

    @Test
    void everyMethodUsedByAControllerPassesThePreflight() {
        Set<String> methods = new TreeSet<>();
        handlerMapping.getHandlerMethods().keySet().forEach(info -> info.getMethodsCondition().getMethods()
                .forEach(method -> methods.add(method.name())));
        assertThat(methods).contains("GET", "POST", "PUT", "PATCH", "DELETE");

        for (String method : methods) {
            ResponseEntity<String> response = preflight(ORIGIN, method);
            assertThat(response.getStatusCode()).as("preflight for %s", method).isEqualTo(HttpStatus.OK);
            assertThat(response.getHeaders().getFirst(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN)).isEqualTo(ORIGIN);
            assertThat(response.getHeaders().getFirst(HttpHeaders.ACCESS_CONTROL_ALLOW_METHODS))
                    .as("allowed methods for %s", method).contains(method);
        }
    }

    @Test
    void anotherOriginIsRefused() {
        ResponseEntity<String> response = preflight("http://evil.example", "PATCH");
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(response.getHeaders().getFirst(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN)).isNull();
    }

    @Test
    void exposesRetryAfterHeaderToAllowedOrigin() {
        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.ORIGIN, ORIGIN);
        ResponseEntity<String> response = rest.exchange(
                "/api/v1/auth/config", HttpMethod.GET, new HttpEntity<>(headers), String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getHeaders().getFirst(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN)).isEqualTo(ORIGIN);
        assertThat(response.getHeaders().getFirst(HttpHeaders.ACCESS_CONTROL_EXPOSE_HEADERS))
                .contains(HttpHeaders.RETRY_AFTER);
    }

    private ResponseEntity<String> preflight(String origin, String method) {
        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.ORIGIN, origin);
        headers.set(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, method);
        headers.set(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "authorization,content-type,x-faultlens-project");
        return rest.exchange("/api/v1/logs/groups/3", HttpMethod.OPTIONS, new HttpEntity<>(headers), String.class);
    }
}
