package com.example.hr_management_backend.core.security;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.*;

class JwtUtilsTest {

    private JwtUtils jwtUtils;

    @BeforeEach
    void setUp() {
        jwtUtils = new JwtUtils();
        ReflectionTestUtils.setField(jwtUtils, "jwtSecret", "404E635266556A586E3272357538782F413F4428472B4B6250645367566B5970");
        ReflectionTestUtils.setField(jwtUtils, "jwtExpirationMs", 3600000);
    }

    @Test
    void generateAndValidateJwtToken() {
        String email = "testuser@company.com";
        String token = jwtUtils.generateTokenFromEmail(email);

        assertNotNull(token);
        assertTrue(jwtUtils.validateJwtToken(token));
        assertEquals(email, jwtUtils.getUserNameFromJwtToken(token));
    }

    @Test
    void validateInvalidJwtToken() {
        assertFalse(jwtUtils.validateJwtToken("invalid.jwt.token"));
    }

    @Test
    void jtiRevocationAllowsSameSecondReLogin() {
        String email = "same.second@company.com";
        String token1 = jwtUtils.generateTokenFromEmail(email);
        String token2 = jwtUtils.generateTokenFromEmail(email);

        io.jsonwebtoken.Claims claims1 = jwtUtils.parseAndValidateClaims(token1);
        io.jsonwebtoken.Claims claims2 = jwtUtils.parseAndValidateClaims(token2);
        assertNotNull(claims1.getId());
        assertNotEquals(claims1.getId(), claims2.getId());

        // Logout / revoke ONLY token1 by jti -> token2 minted in the same second stays valid!
        jwtUtils.revokeTokenById(claims1.getId(), claims1.getExpiration());
        assertFalse(jwtUtils.validateJwtToken(token1));
        assertTrue(jwtUtils.validateJwtToken(token2));
    }
}
