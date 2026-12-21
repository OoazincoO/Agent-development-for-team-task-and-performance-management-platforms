package com.teamtask.aiassistant.security;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.teamtask.aiassistant.config.AiProperties;
import com.teamtask.aiassistant.error.AiException;
import java.time.Clock;
import java.time.Duration;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class HttpOboTokenProviderTest {

    private WireMockServer wireMock;

    @BeforeEach
    void start() {
        wireMock = new WireMockServer(0);
        wireMock.start();
    }

    @AfterEach
    void stop() {
        wireMock.stop();
    }

    @Test
    void httpModeUsesSignedTokenAndNeverEchoesTheAccessToken() {
        wireMock.stubFor(post(urlEqualTo("/api/v1/auth/token-exchange")).willReturn(aResponse()
                .withHeader("Content-Type", "application/json")
                .withBody("{\"access_token\":\"eyJhbGciOiJSUzI1NiJ9.obo\",\"expires_in\":60,\"reexchangeable\":false}")));
        HttpOboTokenProvider provider = provider();
        DelegationToken token = provider.exchange(user(), "user-access-token", Set.of("task:write"), "trace", Duration.ofSeconds(60));
        assertEquals("eyJhbGciOiJSUzI1NiJ9.obo", token.raw());
        assertFalse(token.raw().startsWith("mock-obo"));
        assertFalse(token.raw().equals("user-access-token"));
        wireMock.verify(postRequestedFor(urlEqualTo("/api/v1/auth/token-exchange"))
                .withRequestBody(containing("user-access-token"))
                .withRequestBody(containing("\"reexchangeable\":false")));
    }

    @Test
    void echoedOrUnsignedTokenIsRejected() {
        wireMock.stubFor(post(urlEqualTo("/api/v1/auth/token-exchange")).willReturn(aResponse()
                .withHeader("Content-Type", "application/json")
                .withBody("{\"access_token\":\"user-access-token\",\"expires_in\":60,\"reexchangeable\":false}")));
        assertThrows(AiException.class, () -> provider().exchange(user(), "user-access-token", Set.of("task:read"), "t", Duration.ofSeconds(30)));
        wireMock.stubFor(post(urlEqualTo("/api/v1/auth/token-exchange")).willReturn(aResponse()
                .withHeader("Content-Type", "application/json")
                .withBody("{\"access_token\":\"mock-obo.unsigned\",\"expires_in\":60,\"reexchangeable\":false}")));
        assertThrows(AiException.class, () -> provider().exchange(user(), "user-access-token", Set.of("task:read"), "t", Duration.ofSeconds(30)));
    }

    private HttpOboTokenProvider provider() {
        AiProperties properties = new AiProperties();
        properties.getObo().setTokenExchangeUrl(wireMock.baseUrl() + "/api/v1/auth/token-exchange");
        return new HttpOboTokenProvider(properties, new ObjectMapper(), Clock.systemUTC());
    }

    private static UserPrincipal user() {
        return new UserPrincipal(42, 1, 7, "EMPLOYEE", 1, "", "SELF", Set.of(7L));
    }
}
