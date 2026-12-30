package com.teamtask.aiassistant.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.teamtask.aiassistant.config.AiProperties;
import com.teamtask.aiassistant.error.AiException;
import io.jsonwebtoken.Jwts;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LocalAccessTokenVerifierTest {

    @TempDir
    Path temp;

    @Test
    void acceptsBackendRs256WhenPublicKeyIsConfigured() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair keys = generator.generateKeyPair();
        Path pem = temp.resolve("jwt-public.pem");
        Files.writeString(pem, "-----BEGIN PUBLIC KEY-----\n"
                + Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(keys.getPublic().getEncoded())
                + "\n-----END PUBLIC KEY-----\n");

        AiProperties properties = properties(pem.toString());
        LocalAccessTokenVerifier verifier = verifier(properties);

        String token = Jwts.builder()
                .issuer("teamtask")
                .subject("42")
                .claim("tid", "1")
                .claim("dept", "7")
                .claim("roles", List.of("EMPLOYEE"))
                .claim("scope_ver", 1)
                .id("jti-local")
                .expiration(Date.from(Instant.now().plusSeconds(300)))
                .signWith(keys.getPrivate())
                .compact();
        UserPrincipal user = verifier.verify(token, Instant.now());
        assertEquals(42L, user.userId());
        assertEquals(1L, user.tenantId());
    }

    @Test
    void hmacDemoTokenStillWorksWithoutPublicKey() {
        AiProperties properties = properties("");
        LocalAccessTokenVerifier verifier = verifier(properties);
        HmacTokens hmacTokens = new HmacTokens(new ObjectMapper());
        UserPrincipal principal = new UserPrincipal(42, 1, 7, "EMPLOYEE", 1, "张三", "SELF", Set.of(7L));
        String token = hmacTokens.issue(principal, properties.getSecurity().getHmacSecret(), Instant.now().plusSeconds(300));
        assertEquals(42L, verifier.verify(token, Instant.now()).userId());
        assertThrows(AiException.class, () -> verifier.verify("not-a-token", Instant.now()));
    }

    private static AiProperties properties(String publicKeyPath) {
        AiProperties properties = new AiProperties();
        properties.getSecurity().setHmacSecret("local-demo-only-auth-secret");
        properties.getSecurity().getJwt().setPublicKeyPath(publicKeyPath);
        return properties;
    }

    private static LocalAccessTokenVerifier verifier(AiProperties properties) {
        HmacTokens hmacTokens = new HmacTokens(new ObjectMapper());
        return new LocalAccessTokenVerifier(new HmacAccessTokenVerifier(hmacTokens, properties), properties);
    }
}
