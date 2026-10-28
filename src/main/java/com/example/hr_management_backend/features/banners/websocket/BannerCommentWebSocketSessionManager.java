package com.example.hr_management_backend.features.banners.websocket;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;

@Slf4j
@Component
@RequiredArgsConstructor
public class BannerCommentWebSocketSessionManager {

    private final ObjectMapper objectMapper;

    // bannerId -> Set of active WebSocket sessions watching comments for this banner
    private final Map<Long, Set<WebSocketSession>> bannerSessions = new ConcurrentHashMap<>();

    // sessionId -> bannerId
    private final Map<String, Long> sessionBanners = new ConcurrentHashMap<>();

    public void registerSession(Long bannerId, WebSocketSession session) {
        if (bannerId == null || session == null) return;
        bannerSessions.computeIfAbsent(bannerId, k -> new CopyOnWriteArraySet<>()).add(session);
        sessionBanners.put(session.getId(), bannerId);
        log.info("[BannerCommentWebSocket] Registered session {} for bannerId {}. Total sessions: {}",
                session.getId(), bannerId, bannerSessions.get(bannerId).size());
    }

    public void removeSession(WebSocketSession session) {
        if (session == null) return;
        Long bannerId = sessionBanners.remove(session.getId());
        if (bannerId != null) {
            Set<WebSocketSession> sessions = bannerSessions.get(bannerId);
            if (sessions != null) {
                sessions.remove(session);
                if (sessions.isEmpty()) {
                    bannerSessions.remove(bannerId);
                }
            }
            log.info("[BannerCommentWebSocket] Removed session {} for bannerId {}", session.getId(), bannerId);
        }
    }

    public void broadcastCommentEvent(Long bannerId, Map<String, Object> payload) {
        if (bannerId == null || payload == null) return;
        Set<WebSocketSession> sessions = bannerSessions.get(bannerId);
        if (sessions == null || sessions.isEmpty()) {
            return;
        }

        try {
            String json = objectMapper.writeValueAsString(payload);
            TextMessage message = new TextMessage(json);

            for (WebSocketSession session : sessions) {
                if (session.isOpen()) {
                    try {
                        synchronized (session) {
                            session.sendMessage(message);
                        }
                    } catch (Exception e) {
                        log.warn("[BannerCommentWebSocket] Failed to send comment event to session {}: {}",
                                session.getId(), e.getMessage());
                    }
                }
            }
            log.debug("[BannerCommentWebSocket] Broadcast event {} to {} sessions for bannerId {}",
                    payload.get("type"), sessions.size(), bannerId);
        } catch (Exception e) {
            log.error("[BannerCommentWebSocket] Error serializing comment payload: {}", e.getMessage(), e);
        }
    }
}
