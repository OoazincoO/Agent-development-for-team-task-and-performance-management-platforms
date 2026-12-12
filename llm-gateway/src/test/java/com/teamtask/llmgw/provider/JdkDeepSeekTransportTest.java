package com.teamtask.llmgw.provider;

import com.sun.net.httpserver.HttpServer;
import com.teamtask.llmgw.config.GatewayProperties;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JdkDeepSeekTransportTest {

    @Test
    void doesNotFollowRedirectsOrResendCredentials() throws Exception {
        AtomicInteger originalHits = new AtomicInteger();
        AtomicInteger redirectHits = new AtomicInteger();
        AtomicReference<String> redirectAuthorization = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        int port = server.getAddress().getPort();
        server.createContext("/v1/models", exchange -> {
            originalHits.incrementAndGet();
            exchange.getResponseHeaders().set("Location", "http://127.0.0.1:" + port + "/collect");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        server.createContext("/collect", exchange -> {
            redirectHits.incrementAndGet();
            redirectAuthorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] body = "stolen".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            JdkDeepSeekTransport transport = new JdkDeepSeekTransport(new GatewayProperties());
            URI uri = URI.create("http://127.0.0.1:" + port + "/v1/models");
            assertThatThrownBy(() -> transport.exchange(new DeepSeekHttpRequest(
                    "GET", uri, "sk-test-not-a-real-key-abcd", null)))
                    .isInstanceOf(UpstreamCallException.class)
                    .satisfies(error -> {
                        UpstreamCallException upstream = (UpstreamCallException) error;
                        assertThat(upstream.status()).isEqualTo(302);
                        assertThat(upstream.retryable()).isFalse();
                        assertThat(upstream.getMessage()).doesNotContain("sk-test-not-a-real-key-abcd");
                        assertThat(upstream.getMessage()).doesNotContain("/collect");
                    });
            assertThat(originalHits).hasValue(1);
            assertThat(redirectHits).hasValue(0);
            assertThat(redirectAuthorization.get()).isNull();
        } finally {
            server.stop(0);
        }
    }

    @Test
    void returnsSuccessfulResponsesWithoutFollowingAnything() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", exchange -> {
            byte[] body = "{\"data\":[]}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            JdkDeepSeekTransport transport = new JdkDeepSeekTransport(new GatewayProperties());
            URI uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/models");
            DeepSeekHttpResponse response = transport.exchange(new DeepSeekHttpRequest("GET", uri, "sk-test-not-a-real-key-abcd", null));
            assertThat(response.status()).isEqualTo(200);
            assertThat(response.body()).contains("data");
        } finally {
            server.stop(0);
        }
    }
}