package com.example.hr_management_backend.features.tambola.websocket;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.*;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.net.URI;
import java.util.HashMap;
import java.util.Map;

@Slf4j
@Component
@RequiredArgsConstructor
public class TambolaWebSocketHandler extends TextWebSocketHandler {

    private final TambolaWebSocketSessionManager sessionManager;
    private final ObjectMapper objectMapper;
    private final com.example.hr_management_backend.core.security.JwtUtils jwtUtils;
    private final com.example.hr_management_backend.core.security.CustomUserDetailsService userDetailsService;

    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws Exception {
        URI uri = session.getUri();
        if (uri == null || uri.getQuery() == null) {
            log.warn("Rejected Tambola WebSocket connection: missing query parameters");
            session.close(CloseStatus.BAD_DATA);
            return;
        }

        Map<String, String> params = parseQueryParams(uri.getQuery());
        String token = params.get("token");
        if (token == null || token.isBlank()) {
            log.warn("Rejected unauthenticated Tambola WebSocket connection: missing JWT token");
            session.close(CloseStatus.POLICY_VIOLATION);
            return;
        }

        try {
            io.jsonwebtoken.Claims claims = jwtUtils.parseAndValidateClaims(token);
            if (jwtUtils.isTokenRevoked(claims.getSubject(), claims.getIssuedAt(), claims.getId())
                    || !userDetailsService.isAccountActive(claims.getSubject())) {
                log.warn("Rejected Tambola WebSocket connection: token revoked or account inactive");
                session.close(CloseStatus.POLICY_VIOLATION);
                return;
            }
        } catch (Exception e) {
            log.warn("Rejected unauthorized Tambola WebSocket connection: invalid JWT token: {}", e.getMessage());
            session.close(CloseStatus.POLICY_VIOLATION);
            return;
        }

        String roomCode = params.get("roomCode");

        if (roomCode == null || roomCode.isBlank()) {
            log.warn("Rejected Tambola WebSocket connection: missing roomCode parameter");
            session.close(CloseStatus.BAD_DATA);
            return;
        }

        WebSocketSession safeSession = new org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator(session, 10_000, 512 * 1024);
        sessionManager.registerSession(roomCode, safeSession);

        // Send connection acknowledgement
        Map<String, Object> ack = Map.of(
                "type", "CONNECTED",
                "roomCode", roomCode.toUpperCase(),
                "sessionId", safeSession.getId()
        );
        safeSession.sendMessage(new TextMessage(objectMapper.writeValueAsString(ack)));
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) throws Exception {
        try {
            JsonNode root = objectMapper.readTree(message.getPayload());
            String type = root.path("type").asText();

            if ("PING".equalsIgnoreCase(type)) {
                Map<String, Object> pong = Map.of(
                        "type", "PONG",
                        "timestamp", System.currentTimeMillis()
                );
                session.sendMessage(new TextMessage(objectMapper.writeValueAsString(pong)));
            }
        } catch (Exception e) {
            log.debug("Received non-JSON or unsupported message: {}", message.getPayload());
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) throws Exception {
        sessionManager.removeSession(session);
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) throws Exception {
        log.warn("Transport error on Tambola WebSocket session {}: {}", session.getId(), exception.getMessage());
        sessionManager.removeSession(session);
    }

    private Map<String, String> parseQueryParams(String query) {
        Map<String, String> map = new HashMap<>();
        String[] pairs = query.split("&");
        for (String pair : pairs) {
            int idx = pair.indexOf("=");
            if (idx > 0 && idx < pair.length() - 1) {
                map.put(pair.substring(0, idx), pair.substring(idx + 1));
            } else if (idx > 0) {
                map.put(pair.substring(0, idx), "");
            }
        }
        return map;
    }
}
