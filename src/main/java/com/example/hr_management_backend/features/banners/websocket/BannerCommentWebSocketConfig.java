package com.example.hr_management_backend.features.banners.websocket;

import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

@Configuration
@EnableWebSocket
@RequiredArgsConstructor
public class BannerCommentWebSocketConfig implements WebSocketConfigurer {

    private final BannerCommentWebSocketHandler bannerCommentWebSocketHandler;

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(bannerCommentWebSocketHandler, "/ws/banners/comments")
                .setAllowedOrigins("*");
    }
}
