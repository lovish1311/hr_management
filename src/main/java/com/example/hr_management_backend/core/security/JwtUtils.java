package com.example.hr_management_backend.core.security;

import io.jsonwebtoken.*;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.util.Date;

@Component
public class JwtUtils {

    @Value("${app.jwt.secret}")
    private String jwtSecret;

    @Value("${app.jwt.expiration-ms}")
    private int jwtExpirationMs;

    private final java.util.concurrent.ConcurrentHashMap<String, Long> userRevocationTimeMap =
            new java.util.concurrent.ConcurrentHashMap<>();

    private final java.util.concurrent.ConcurrentHashMap<String, Long> revokedJtiMap =
            new java.util.concurrent.ConcurrentHashMap<>();

    private SecretKey key() {
        return Keys.hmacShaKeyFor(Decoders.BASE64.decode(jwtSecret));
    }

    public void revokeTokenById(String jti, Date expiresAt) {
        if (jti == null || jti.isBlank()) return;
        long now = System.currentTimeMillis();
        if (revokedJtiMap.size() > 1000) {
            revokedJtiMap.entrySet().removeIf(e -> e.getValue() < now);
        }
        long expMs = expiresAt != null ? expiresAt.getTime() : (now + Math.max(jwtExpirationMs, 86_400_000L));
        revokedJtiMap.put(jti, expMs);
    }

    public void revokeUserTokens(String email) {
        if (email != null && !email.isBlank()) {
            long now = System.currentTimeMillis();
            if (userRevocationTimeMap.size() > 500) {
                long expiryCutoff = now - Math.max(jwtExpirationMs, 86_400_000L);
                userRevocationTimeMap.entrySet().removeIf(e -> e.getValue() < expiryCutoff);
            }
            userRevocationTimeMap.put(email.trim().toLowerCase(), now);
        }
    }

    public boolean isTokenRevoked(String email, Date issuedAt) {
        return isTokenRevoked(email, issuedAt, null);
    }

    public boolean isTokenRevoked(String email, Date issuedAt, String jti) {
        if (jti != null && revokedJtiMap.containsKey(jti)) {
            return true;
        }
        if (email == null || issuedAt == null) return false;
        Long revokedAt = userRevocationTimeMap.get(email.trim().toLowerCase());
        return revokedAt != null && issuedAt.getTime() < revokedAt;
    }

    public String generateJwtToken(Authentication authentication) {
        UserDetails userPrincipal = (UserDetails) authentication.getPrincipal();
        java.util.List<String> authorities = authentication.getAuthorities().stream()
                .map(org.springframework.security.core.GrantedAuthority::getAuthority)
                .toList();

        var builder = Jwts.builder()
                .id(java.util.UUID.randomUUID().toString())
                .subject(userPrincipal.getUsername())
                .claim("authorities", authorities)
                .issuedAt(new Date())
                .expiration(new Date((new Date()).getTime() + jwtExpirationMs));

        if (userPrincipal instanceof UserPrincipal up) {
            if (up.getId() != null) builder.claim("userId", up.getId());
            if (up.getEmployeeId() != null) builder.claim("employeeId", up.getEmployeeId());
            if (up.getRole() != null) builder.claim("role", up.getRole());
            if (up.getSystemRole() != null) builder.claim("systemRole", up.getSystemRole());
        }

        return builder.signWith(key(), Jwts.SIG.HS256).compact();
    }

    public String generateTokenFromEmail(String email) {
        return Jwts.builder()
                .id(java.util.UUID.randomUUID().toString())
                .subject(email)
                .issuedAt(new Date())
                .expiration(new Date((new Date()).getTime() + jwtExpirationMs))
                .signWith(key(), Jwts.SIG.HS256)
                .compact();
    }

    public String getUserNameFromJwtToken(String token) {
        return Jwts.parser()
                .verifyWith(key())
                .build()
                .parseSignedClaims(token)
                .getPayload()
                .getSubject();
    }

    public Date getIssuedAtFromJwtToken(String token) {
        try {
            return Jwts.parser()
                    .verifyWith(key())
                    .build()
                    .parseSignedClaims(token)
                    .getPayload()
                    .getIssuedAt();
        } catch (Exception ignored) {
            return null;
        }
    }

    public Long getClaimLong(String token, String claimName) {
        try {
            Claims claims = Jwts.parser().verifyWith(key()).build().parseSignedClaims(token).getPayload();
            Object val = claims.get(claimName);
            if (val instanceof Number n) {
                return n.longValue();
            } else if (val != null) {
                return Long.parseLong(val.toString());
            }
        } catch (Exception ignored) {}
        return null;
    }

    public String getClaimString(String token, String claimName) {
        try {
            Claims claims = Jwts.parser().verifyWith(key()).build().parseSignedClaims(token).getPayload();
            Object val = claims.get(claimName);
            return val != null ? val.toString() : null;
        } catch (Exception ignored) {}
        return null;
    }

    @SuppressWarnings("unchecked")
    public java.util.List<String> getAuthoritiesFromJwtToken(String token) {
        try {
            Claims claims = Jwts.parser()
                    .verifyWith(key())
                    .build()
                    .parseSignedClaims(token)
                    .getPayload();
            Object authObj = claims.get("authorities");
            if (authObj instanceof java.util.List<?> list) {
                return list.stream().map(Object::toString).toList();
            }
        } catch (Exception ignored) {}
        return java.util.List.of();
    }

    public Claims parseAndValidateClaims(String token) {
        if (token == null || token.isBlank()) {
            throw new JwtException("Token is null or blank");
        }
        Claims claims = Jwts.parser().verifyWith(key()).build().parseSignedClaims(token).getPayload();
        if (isTokenRevoked(claims.getSubject(), claims.getIssuedAt(), claims.getId())) {
            throw new JwtException("Token revoked");
        }
        return claims;
    }

    public boolean validateJwtToken(String authToken) {
        try {
            parseAndValidateClaims(authToken);
            return true;
        } catch (JwtException | IllegalArgumentException e) {
            // Invalid JWT signature, expired, revoked or malformed
        }
        return false;
    }
}
