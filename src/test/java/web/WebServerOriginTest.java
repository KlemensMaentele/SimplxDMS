package web;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WebServerOriginTest {
    @Test
    void acceptsBothLocalLoopbackNamesOnTheConfiguredPort() {
        assertTrue(WebServer.isAllowedOrigin("http://127.0.0.1:8080", "http://localhost:8080"));
        assertTrue(WebServer.isAllowedOrigin("http://localhost:8080", "http://127.0.0.1:8080"));
        assertTrue(WebServer.isAllowedOrigin("http://127.0.0.1:8080", "http://127.0.0.1:8080"));
    }

    @Test
    void rejectsOtherPortsHostsAndSchemes() {
        assertFalse(WebServer.isAllowedOrigin("http://127.0.0.1:8080", "http://localhost:8081"));
        assertFalse(WebServer.isAllowedOrigin("http://127.0.0.1:8080", "http://evil.example:8080"));
        assertFalse(WebServer.isAllowedOrigin("http://127.0.0.1:8080", "https://localhost:8080"));
        assertFalse(WebServer.isAllowedOrigin("http://127.0.0.1:8080", null));
    }

    @Test
    void publicHttpsDeploymentOnlyAcceptsItsConfiguredOrigin() {
        assertTrue(WebServer.isAllowedOrigin("https://dms.example.org", "https://dms.example.org"));
        assertFalse(WebServer.isAllowedOrigin("https://dms.example.org", "http://localhost:8080"));
        assertFalse(WebServer.isAllowedOrigin("https://dms.example.org", "https://other.example.org"));
    }
}
