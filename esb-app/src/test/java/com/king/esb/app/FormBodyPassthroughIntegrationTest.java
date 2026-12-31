package com.king.esb.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.ActiveProfiles;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Reproduces the form-body loss (issue #3) against a real servlet container. A MockMvc-based test
 * cannot catch it: Spring's mock request does not consume the body on parameter access the way
 * real containers do. Boots the app on a random port, forwards requests through the gateway to an
 * echo backend, and asserts the upstream received the original bytes.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class FormBodyPassthroughIntegrationTest {

    private static HttpServer backend;
    private static int backendPort;

    @LocalServerPort
    private int port;

    @Autowired
    private ObjectMapper objectMapper;

    private final TestRestTemplate rest = new TestRestTemplate();

    @BeforeAll
    static void startBackend() throws IOException {
        backend = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        backend.createContext("/echo", exchange -> {
            byte[] requestBody = exchange.getRequestBody().readAllBytes();
            exchange.getResponseHeaders().add("Content-Type", "application/x-www-form-urlencoded");
            exchange.sendResponseHeaders(200, requestBody.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(requestBody);
            }
        });
        backend.start();
        backendPort = backend.getAddress().getPort();
    }

    @AfterAll
    static void stopBackend() {
        backend.stop(0);
    }

    @Test
    void formUrlencodedBodySurvivesGatewayForwarding() throws Exception {
        String token = login();
        createAndPublishRoute(token, "form-passthrough", "/gw/form");

        String form = "a=1&b=hello+world&c=%E4%B8%AD%E6%96%87&z=";
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
        ResponseEntity<String> response = rest.postForEntity(
                "http://127.0.0.1:" + port + "/gw/form", new HttpEntity<>(form, headers), String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isEqualTo(form);
    }

    @Test
    void jsonBodyStillForwardsThroughRealServer() throws Exception {
        String token = login();
        createAndPublishRoute(token, "json-passthrough", "/gw/json");

        String json = "{\"hi\":1}";
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<String> response = rest.postForEntity(
                "http://127.0.0.1:" + port + "/gw/json", new HttpEntity<>(json, headers), String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isEqualTo(json);
    }

    // ---------------------------------------------------------------- helpers

    private String login() throws Exception {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setAccept(List.of(MediaType.APPLICATION_JSON));
        ResponseEntity<String> response = rest.postForEntity(
                "http://127.0.0.1:" + port + "/admin/api/v1/auth/login",
                new HttpEntity<>(objectMapper.writeValueAsString(
                        Map.of("username", "admin", "password", "admin1234")), headers), String.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode node = objectMapper.readTree(response.getBody());
        return node.path("token").asText();
    }

    private void createAndPublishRoute(String token, String name, String path) throws Exception {
        Map<String, Object> endpoint = new LinkedHashMap<>();
        endpoint.put("id", "e1");
        endpoint.put("uri", "http://127.0.0.1:" + backendPort + "/echo");
        endpoint.put("type", "HTTP");
        endpoint.put("method", "POST");

        Map<String, Object> target = new LinkedHashMap<>();
        target.put("id", "echo");
        target.put("endpoints", List.of(endpoint));
        target.put("strategy", "ROUND_ROBIN");
        target.put("isDefault", true);

        Map<String, Object> processor = new LinkedHashMap<>();
        processor.put("id", "call");
        processor.put("type", "SERVICE_CALL");
        processor.put("config", Map.of("target", target));

        Map<String, Object> definition = new LinkedHashMap<>();
        definition.put("name", name);
        definition.put("description", "passthrough test route");
        definition.put("path", path);
        definition.put("method", "*");
        definition.put("priority", 100);
        definition.put("enabled", true);
        definition.put("pipeline", List.of(processor));

        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setAccept(List.of(MediaType.APPLICATION_JSON));
        ResponseEntity<String> created = rest.postForEntity(
                "http://127.0.0.1:" + port + "/admin/api/v1/routes",
                new HttpEntity<>(objectMapper.writeValueAsString(definition), headers), String.class);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.OK);
        String id = objectMapper.readTree(created.getBody()).path("id").asText();

        ResponseEntity<String> published = rest.postForEntity(
                "http://127.0.0.1:" + port + "/admin/api/v1/routes/" + id + "/publish",
                new HttpEntity<>(null, authHeaders(token)), String.class);
        assertThat(published.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    private HttpHeaders authHeaders(String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        return headers;
    }
}
