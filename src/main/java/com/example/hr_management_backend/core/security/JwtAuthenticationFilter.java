package com.example.hr_management_backend.core.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.lang.NonNull;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

@Component
@RequiredArgsConstructor
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private final JwtUtils jwtUtils;
    private final CustomUserDetailsService userDetailsService;

    @Override
    protected void doFilterInternal(
            @NonNull HttpServletRequest request,
            @NonNull HttpServletResponse response,
            @NonNull FilterChain filterChain
    ) throws ServletException, IOException {
        try {
            String jwt = parseJwt(request);
            if (jwt != null) {
                io.jsonwebtoken.Claims claims;
                try {
                    claims = jwtUtils.parseAndValidateClaims(jwt);
                } catch (Exception e) {
                    claims = null;
                }

                if (claims != null) {
                    String username = claims.getSubject();
                    if (!userDetailsService.isAccountActive(username)) {
                        logger.warn("Blocked JWT fast-path request for inactive or deactivated account: " + username);
                        SecurityContextHolder.clearContext();
                        filterChain.doFilter(request, response);
                        return;
                    }
                    Object authObj = claims.get("authorities");
                    java.util.List<String> authStrings = null;
                    if (authObj instanceof java.util.List<?> list) {
                        authStrings = list.stream().map(Object::toString).toList();
                    }

                    java.util.List<org.springframework.security.core.GrantedAuthority> authorities;
                    UserPrincipal principal;

                    if (authStrings != null && !authStrings.isEmpty()) {
                        // ZERO-QUERY FAST PATH: Direct in-memory authentication from single verified claims payload
                        Object uidVal = claims.get("userId");
                        Long userId = uidVal instanceof Number n ? n.longValue() : (uidVal != null ? Long.parseLong(uidVal.toString()) : null);

                        Object empIdVal = claims.get("employeeId");
                        Long employeeId = empIdVal instanceof Number n ? n.longValue() : (empIdVal != null ? Long.parseLong(empIdVal.toString()) : null);

                        Object roleVal = claims.get("role");
                        String role = roleVal != null ? roleVal.toString() : null;

                        Object sysRoleVal = claims.get("systemRole");
                        String systemRole = sysRoleVal != null ? sysRoleVal.toString() : null;

                        java.util.Set<String> resolvedAuths = new java.util.LinkedHashSet<>();
                        for (String a : authStrings) {
                            if (a != null && a.startsWith("ROLE_")) {
                                resolvedAuths.add(a.trim());
                            }
                        }

                        if (employeeId != null) {
                            try {
                                java.util.List<String> dynamicAuths = userDetailsService.getDynamicAuthorities(employeeId);
                                if (dynamicAuths != null) {
                                    for (String da : dynamicAuths) {
                                        if (da != null && !da.isBlank()) {
                                            resolvedAuths.add(da.trim().toUpperCase());
                                        }
                                    }
                                }
                            } catch (Exception e) {
                                logger.warn("Failed to load dynamic authorities for employeeId " + employeeId, e);
                            }
                        } else {
                            resolvedAuths.addAll(authStrings);
                        }

                        authorities = resolvedAuths.stream()
                                .map(org.springframework.security.core.authority.SimpleGrantedAuthority::new)
                                .collect(java.util.stream.Collectors.toList());

                        principal = UserPrincipal.builder()
                                .id(userId)
                                .email(username)
                                .password("")
                                .employeeId(employeeId)
                                .role(role != null ? role : "EMPLOYEE")
                                .systemRole(systemRole != null ? systemRole : "NONE")
                                .authorities(authorities)
                                .accountStatus("ACTIVE")
                                .isActivated(true)
                                .build();
                    } else {
                    // Fallback to DB for legacy tokens
                    UserDetails userDetails = userDetailsService.loadUserByUsername(username);
                    authorities = new java.util.ArrayList<>(userDetails.getAuthorities());
                    if (userDetails instanceof UserPrincipal up) {
                        principal = up;
                    } else {
                        principal = UserPrincipal.builder()
                                .email(username)
                                .password("")
                                .authorities(authorities)
                                .accountStatus("ACTIVE")
                                .isActivated(true)
                                .build();
                    }
                }

                    UsernamePasswordAuthenticationToken authentication =
                            new UsernamePasswordAuthenticationToken(
                                    principal,
                                    null,
                                    authorities
                            );
                    authentication.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));

                    SecurityContextHolder.getContext().setAuthentication(authentication);
                }
            }
        } catch (Exception e) {
            logger.error("Cannot set user authentication: {}", e);
        }

        filterChain.doFilter(request, response);
    }

    private String parseJwt(HttpServletRequest request) {
        String headerAuth = request.getHeader("Authorization");

        if (StringUtils.hasText(headerAuth) && headerAuth.startsWith("Bearer ")) {
            return headerAuth.substring(7);
        }

        return null;
    }
}
