package com.example.hr_management_backend.features.banners.websocket;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

import java.util.List;

@Configuration
@EnableWebSocket
@RequiredArgsConstructor
public class BannerCommentWebSocketConfig implements WebSocketConfigurer {

    private final BannerCommentWebSocketHandler bannerCommentWebSocketHandler;

    @Value("${app.cors.allowed-origins:http://localhost:*,http://127.0.0.1:*,http://10.*,http://192.168.*,https://*}")
    private List<String> allowedOriginPatterns;

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(bannerCommentWebSocketHandler, "/ws/banners/comments")
                .setAllowedOriginPatterns(allowedOriginPatterns.toArray(new String[0]));
    }
}
