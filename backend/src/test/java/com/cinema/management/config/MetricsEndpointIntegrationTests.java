package com.cinema.management.config;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:metrics;MODE=MSSQLServer;DB_CLOSE_DELAY=-1",
        "management.server.port=0",
        "management.endpoints.web.exposure.include=health,prometheus",
        "management.metrics.distribution.slo.http.server.requests=50ms,1s"
})
class MetricsEndpointIntegrationTests {
    @LocalServerPort private int publicPort;
    @LocalManagementPort private int managementPort;
    @Autowired private JdbcTemplate jdbc;

    @Test
    void metricsUsedByTheDashboardAreServedOnlyOnTheManagementPort() throws Exception {
        jdbc.queryForObject("select 1", Integer.class);
        assertEquals(200, get(publicPort, "/ticket-pricing").statusCode());

        String metrics = get(managementPort, "/actuator/prometheus").body();
        assertTrue(metrics.contains("http_server_requests_seconds_bucket{"));
        assertTrue(metrics.contains("uri=\"/ticket-pricing\""));
        assertTrue(metrics.contains("hikaricp_connections_pending{"));
        assertTrue(metrics.contains("jvm_memory_used_bytes{"));

        assertEquals(404, get(publicPort, "/actuator/prometheus").statusCode());
    }

    private HttpResponse<String> get(int port, String path) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).build();
        try (var client = HttpClient.newHttpClient()) {
            return client.send(request, HttpResponse.BodyHandlers.ofString());
        }
    }
}
