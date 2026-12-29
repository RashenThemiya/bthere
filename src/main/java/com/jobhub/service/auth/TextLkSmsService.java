package com.jobhub.service.auth;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.jobhub.entity.auth.SmsGatewaySettings;
import com.jobhub.service.admin.SmsGatewaySettingsService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.util.Locale;

@Service
@RequiredArgsConstructor
public class TextLkSmsService {

    private final SmsGatewaySettingsService settingsService;
    private final RestClient.Builder restClientBuilder;

    @Value("${app.security.otp.textlk-endpoint:https://app.text.lk/api/v3/sms/send}")
    private String endpoint;

    public void sendOtp(String phoneNumber, String otp, long expirySeconds) {
        long expiryMinutes = Math.max(1, (expirySeconds + 59) / 60);
        String message = "Your CareHub verification code is " + otp
                + ". It expires in " + expiryMinutes + " minutes. Do not share this code.";

        send(phoneNumber, message);
    }

    /** Sends one plain-text SMS through the configured Text.lk gateway. Throws when it is disabled or refuses it. */
    public void send(String phoneNumber, String message) {
        SmsGatewaySettings settings = settingsService.requireEnabledSettings();
        TextLkResponse response = restClientBuilder.build()
                .post()
                .uri(endpoint)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + settings.getApiToken())
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .body(new TextLkRequest(normalizeRecipient(phoneNumber), settings.getSenderId(), "plain", message))
                .retrieve()
                .onStatus(org.springframework.http.HttpStatusCode::isError, (request, reply) -> {
                    throw new IllegalStateException("SMS gateway could not accept the message");
                })
                .body(TextLkResponse.class);
        if (response == null || !"success".equalsIgnoreCase(response.status())) {
            throw new IllegalStateException("SMS gateway could not accept the message");
        }
    }

    private String normalizeRecipient(String phoneNumber) {
        String normalized = phoneNumber.trim().replace(" ", "");
        return normalized.startsWith("+") ? normalized.substring(1) : normalized;
    }

    private record TextLkRequest(String recipient, String sender_id, String type, String message) {
        @Override public String toString() { return "TextLkRequest[REDACTED]"; }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record TextLkResponse(String status, String message) {
        @Override public String toString() { return "TextLkResponse[REDACTED]"; }
    }
}
