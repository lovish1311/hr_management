package com.example.hr_management_backend.features.email.client;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.Map;

@Component
@Slf4j
public class PostmarkClient {

    @Value("${app.postmark.server-token:}")
    private String serverToken;

    @Value("${app.postmark.sender-email:lovishsharma@grootsoftwares.com}")
    private String senderEmail;

    @Value("${app.postmark.message-stream:outbound}")
    private String messageStream;

    @Value("${app.postmark.enabled:true}")
    private boolean enabled;

    private final RestClient restClient;
    private final ObjectMapper objectMapper;

    public PostmarkClient(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;

        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofSeconds(5));
        requestFactory.setReadTimeout(Duration.ofSeconds(10));

        this.restClient = RestClient.builder()
                .requestFactory(requestFactory)
                .baseUrl("https://api.postmarkapp.com")
                .build();
    }

    public PostmarkSendResult sendEmail(String recipient, String subject, String htmlBody) {
        if (!enabled) {
            log.info("[Postmark Disabled] Mocking send for email (domain={})", maskEmail(recipient));
            return new PostmarkSendResult(true, "MOCK-MSG-ID", "Postmark sending disabled");
        }
        if (serverToken == null || serverToken.isBlank()) {
            log.error("[Postmark] Configuration error: app.postmark.enabled=true but serverToken is blank");
            return new PostmarkSendResult(false, null, "Postmark server token is not configured");
        }

        if (recipient == null || recipient.isBlank() || subject == null || subject.isBlank() || htmlBody == null || htmlBody.isBlank()) {
            log.warn("[Postmark] Skipping email with blank recipient, subject, or body");
            return new PostmarkSendResult(false, null, "Email recipient, subject, and body must not be blank", true);
        }
        try {
            Map<String, Object> payload = Map.of(
                    "From", senderEmail,
                    "To", recipient,
                    "Subject", subject,
                    "HtmlBody", htmlBody,
                    "MessageStream", messageStream != null && !messageStream.isBlank() ? messageStream : "outbound"
            );

            log.info("[Postmark] Dispatching email to recipient={}", maskEmail(recipient));

            String responseBody = restClient.post()
                    .uri("/email")
                    .header("Accept", "application/json")
                    .header("Content-Type", "application/json")
                    .header("X-Postmark-Server-Token", serverToken)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(payload)
                    .retrieve()
                    .body(String.class);

            Map<?, ?> json = objectMapper.readValue(responseBody, Map.class);
            String messageId = json.get("MessageID") != null ? json.get("MessageID").toString() : null;
            log.info("[Postmark] Email successfully sent! MessageID: {}", messageId);
            return new PostmarkSendResult(true, messageId, null);
        } catch (org.springframework.web.client.HttpClientErrorException ex) {
            String errorMsg = ex.getResponseBodyAsString();
            int code = ex.getStatusCode().value();
            boolean permanent = code != 408 && code != 429;
            log.warn("[Postmark API Client Error] Status: {}, Permanent: {}, Response: {}", ex.getStatusCode(), permanent, errorMsg);
            return new PostmarkSendResult(false, null, "Postmark HTTP " + ex.getStatusCode() + ": " + errorMsg, permanent);
        } catch (org.springframework.web.client.HttpServerErrorException ex) {
            String errorMsg = ex.getResponseBodyAsString();
            log.warn("[Postmark API Server Error] Status: {}, Response: {}", ex.getStatusCode(), errorMsg);
            return new PostmarkSendResult(false, null, "Postmark HTTP " + ex.getStatusCode() + ": " + errorMsg, false);
        } catch (Exception e) {
            log.error("[Postmark Error] Unexpected exception sending email to {}: {}", recipient, e.getMessage(), e);
            return new PostmarkSendResult(false, null, e.getMessage());
        }
    }

    private String maskEmail(String email) {
        if (email == null || !email.contains("@")) return "***";
        int at = email.indexOf('@');
        return (at > 1 ? email.charAt(0) + "***" : "***") + email.substring(at);
    }

    @Data
    @AllArgsConstructor
    @NoArgsConstructor
    public static class PostmarkSendResult {
        private boolean success;
        private String messageId;
        private String errorMessage;
        private boolean permanentFailure;

        public PostmarkSendResult(boolean success, String messageId, String errorMessage) {
            this(success, messageId, errorMessage, false);
        }
    }
}
