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

    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws Exception {
        URI uri = session.getUri();
        if (uri == null || uri.getQuery() == null) {
            log.warn("[BannerCommentWebSocket] Rejected connection: missing query parameters");
            session.close(CloseStatus.BAD_DATA);
            return;
        }

        Map<String, String> params = parseQueryParams(uri.getQuery());
        String bannerIdStr = params.get("bannerId");

        if (bannerIdStr == null || bannerIdStr.isBlank()) {
            log.warn("[BannerCommentWebSocket] Rejected connection: missing bannerId parameter");
            session.close(CloseStatus.BAD_DATA);
            return;
        }

        try {
            Long bannerId = Long.parseLong(bannerIdStr.trim());
            sessionManager.registerSession(bannerId, session);

            Map<String, Object> ack = Map.of(
                    "type", "CONNECTED",
                    "bannerId", bannerId,
                    "sessionId", session.getId()
            );
            session.sendMessage(new TextMessage(objectMapper.writeValueAsString(ack)));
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
