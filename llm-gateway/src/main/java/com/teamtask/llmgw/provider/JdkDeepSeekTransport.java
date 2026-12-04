package com.teamtask.llmgw.provider;

import com.teamtask.llmgw.config.GatewayProperties;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

public final class JdkDeepSeekTransport implements DeepSeekTransport {

    private final HttpClient client;
    private final Duration timeout;

    public JdkDeepSeekTransport(GatewayProperties properties) {
        this.timeout = Duration.ofMillis(properties.getUpstreamTimeoutMs());
        this.client = HttpClient.newBuilder()
                .connectTimeout(timeout)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    @Override
    public DeepSeekHttpResponse exchange(DeepSeekHttpRequest request) {
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(request.uri())
                    .timeout(timeout)
                    .header("Authorization", "Bearer " + request.apiKey())
                    .header("Accept", "application/json");
            if ("GET".equals(request.method())) {
                builder.GET();
            } else {
                builder.header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(request.body() == null ? "" : request.body()));
            }
            HttpResponse<String> response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            int status = response.statusCode();
            if (status >= 300 && status < 400) {
                throw UpstreamCallException.fromStatus(status);
            }
            return new DeepSeekHttpResponse(status, response.body());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw UpstreamCallException.io();
        } catch (UpstreamCallException ex) {
            throw ex;
        } catch (Exception ex) {
            throw UpstreamCallException.io();
        }
    }
}