package com.example.hr_management_backend.features.banners.websocket;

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
public class BannerCommentWebSocketHandler extends TextWebSocketHandler {

    private final BannerCommentWebSocketSessionManager sessionManager;
    private final ObjectMapper objectMapper;
    private final com.example.hr_management_backend.core.security.JwtUtils jwtUtils;

    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws Exception {
        URI uri = session.getUri();
        if (uri == null || uri.getQuery() == null) {
            log.warn("[BannerCommentWebSocket] Rejected connection: missing query parameters");
            session.close(CloseStatus.BAD_DATA);
            return;
        }

        Map<String, String> params = parseQueryParams(uri.getQuery());
        String token = params.get("token");
        if (token == null || token.isBlank()) {
            log.warn("[BannerCommentWebSocket] Rejected unauthenticated connection: missing JWT token");
            session.close(CloseStatus.POLICY_VIOLATION);
            return;
        }

        try {
            io.jsonwebtoken.Claims claims = jwtUtils.parseAndValidateClaims(token);
            if (jwtUtils.isTokenRevoked(claims.getSubject(), claims.getIssuedAt())) {
                log.warn("[BannerCommentWebSocket] Rejected connection: JWT token has been revoked");
                session.close(CloseStatus.POLICY_VIOLATION);
                return;
            }
        } catch (Exception e) {
            log.warn("[BannerCommentWebSocket] Rejected unauthorized connection: invalid JWT token: {}", e.getMessage());
            session.close(CloseStatus.POLICY_VIOLATION);
            return;
        }

        String bannerIdStr = params.get("bannerId");

        if (bannerIdStr == null || bannerIdStr.isBlank()) {
            log.warn("[BannerCommentWebSocket] Rejected connection: missing bannerId parameter");
            session.close(CloseStatus.BAD_DATA);
            return;
        }

        try {
            Long bannerId = Long.parseLong(bannerIdStr.trim());
            WebSocketSession safeSession = new org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator(session, 10_000, 512 * 1024);
            sessionManager.registerSession(bannerId, safeSession);

            Map<String, Object> ack = Map.of(
                    "type", "CONNECTED",
                    "bannerId", bannerId,
                    "sessionId", safeSession.getId()
            );
            safeSession.sendMessage(new TextMessage(objectMapper.writeValueAsString(ack)));
        } catch (NumberFormatException e) {
            log.warn("[BannerCommentWebSocket] Invalid bannerId '{}'", bannerIdStr);
            session.close(CloseStatus.BAD_DATA);
        }
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) throws Exception {
        // Heartbeat / ping message
        String payload = message.getPayload();
        if ("PING".equalsIgnoreCase(payload.trim())) {
            session.sendMessage(new TextMessage("PONG"));
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        sessionManager.removeSession(session);
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        log.warn("[BannerCommentWebSocket] Transport error for session {}: {}", session.getId(), exception.getMessage());
        sessionManager.removeSession(session);
    }

    private Map<String, String> parseQueryParams(String query) {
        Map<String, String> params = new HashMap<>();
        if (query == null || query.isBlank()) return params;
        String[] pairs = query.split("&");
        for (String pair : pairs) {
            int idx = pair.indexOf("=");
            if (idx > 0 && idx < pair.length() - 1) {
                params.put(pair.substring(0, idx), pair.substring(idx + 1));
            } else if (idx > 0) {
                params.put(pair.substring(0, idx), "");
            }
        }
        return params;
    }
}
