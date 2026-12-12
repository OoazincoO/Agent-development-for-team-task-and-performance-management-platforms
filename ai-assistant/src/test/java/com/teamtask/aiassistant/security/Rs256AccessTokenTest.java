package com.teamtask.aiassistant.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teamtask.aiassistant.config.Profiles;
import com.teamtask.aiassistant.error.AiException;
import io.jsonwebtoken.Jwts;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.StandardEnvironment;

class Rs256AccessTokenTest {

    @Test
    void rs256AcceptsBackendClaimsAndRejectsHs256() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair keys = generator.generateKeyPair();
        Rs256AccessTokenVerifier verifier = new Rs256AccessTokenVerifier(keys.getPublic(), "teamtask");
        String token = Jwts.builder()
                .issuer("teamtask")
                .subject("42")
                .claim("tid", "7")
                .claim("dept", "3")
                .claim("roles", List.of("EMPLOYEE", "PLATFORM_ADMIN"))
                .claim("scope_ver", 4)
                .id("jti-1")
                .expiration(Date.from(Instant.now().plusSeconds(300)))
                .signWith(keys.getPrivate())
                .compact();
        UserPrincipal user = verifier.verify(token, Instant.now());
        assertEquals(42L, user.userId());
        assertEquals(7L, user.tenantId());
        assertEquals(3L, user.deptId());
        assertEquals("SELF", user.dataScope());
        assertTrue(user.roles().contains("PLATFORM_ADMIN"));
        assertFalse(user.dataScope().equals("ALL"));
        SecretKey hmac = new SecretKeySpec("0123456789abcdef0123456789abcdef".getBytes(), "HmacSHA256");
        String hs = Jwts.builder().issuer("teamtask").subject("42").claim("tid", "7").claim("dept", "3")
                .claim("roles", List.of("SUPER_ADMIN")).expiration(Date.from(Instant.now().plusSeconds(60)))
                .signWith(hmac, Jwts.SIG.HS256).compact();
        assertThrows(AiException.class, () -> verifier.verify(hs, Instant.now()));
    }

    @Test
    void prodAndLocalTogetherDoesNotCountAsLocal() {
        StandardEnvironment environment = new StandardEnvironment();
        environment.setActiveProfiles("prod", "local");
        assertFalse(Profiles.localOrTestOnly(environment));
        environment.setActiveProfiles("local");
        assertTrue(Profiles.localOrTestOnly(environment));
        environment.setActiveProfiles("test");
        assertTrue(Profiles.localOrTestOnly(environment));
        environment.setActiveProfiles();
        assertFalse(Profiles.localOrTestOnly(environment));
        assertEquals(LocalOrTestOnly.class, HmacAccessTokenVerifier.class.getAnnotation(
                org.springframework.context.annotation.Conditional.class).value()[0]);
    }

    @Test
    void platformAdminDoesNotWidenScope() {
        assertEquals("SELF", Rs256AccessTokenVerifier.dataScope(java.util.Set.of("EMPLOYEE", "PLATFORM_ADMIN")));
        assertEquals("ALL", Rs256AccessTokenVerifier.dataScope(java.util.Set.of("SUPER_ADMIN", "PLATFORM_ADMIN")));
        assertEquals("DEPT_AND_SUB", Rs256AccessTokenVerifier.dataScope(java.util.Set.of("DEPT_LEADER")));
    }
}
