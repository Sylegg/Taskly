package com.taskly.auth;

import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.Map;
import java.util.Properties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

@Component
class GmailOtpTransport {
    private static final Logger LOG = LoggerFactory.getLogger(GmailOtpTransport.class);
    private static final String TOKEN_URL = "https://oauth2.googleapis.com/token";
    private static final String SEND_URL = "https://gmail.googleapis.com/gmail/v1/users/me/messages/send";
    private final RestClient client;
    private final Clock clock;
    private final String clientId;
    private final String clientSecret;
    private final String refreshToken;
    private String accessToken;
    private Instant refreshAt = Instant.MIN;

    @Autowired
    GmailOtpTransport(Clock clock,
            @Value("${GMAIL_CLIENT_ID:}") String clientId,
            @Value("${GMAIL_CLIENT_SECRET:}") String clientSecret,
            @Value("${GMAIL_REFRESH_TOKEN:}") String refreshToken) {
        this(mailApiClient(), clock, clientId, clientSecret, refreshToken);
    }

    GmailOtpTransport(RestClient client, Clock clock, String clientId, String clientSecret, String refreshToken) {
        this.client = client;
        this.clock = clock;
        this.clientId = clientId.trim();
        this.clientSecret = clientSecret.trim();
        this.refreshToken = refreshToken.trim();
    }

    private static RestClient mailApiClient() {
        var httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        var factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(Duration.ofSeconds(10));
        return RestClient.builder().requestFactory(factory).build();
    }

    void send(String from, String recipient, String subject, String text, String html) {
        if (clientId.isEmpty() || clientSecret.isEmpty() || refreshToken.isEmpty() || from.isBlank()
                || from.equals("no-reply@taskly.local")) {
            LOG.warn("Gmail OTP configuration is incomplete");
            throw OtpMailSender.deliveryFailed();
        }
        final String raw;
        try {
            var message = new MimeMessage(Session.getInstance(new Properties()));
            message.setFrom(new InternetAddress(from, true));
            message.setRecipient(Message.RecipientType.TO, new InternetAddress(recipient, true));
            message.setSubject(subject, "UTF-8");
            OtpMailSender.setContent(message, text, html);
            message.setSentDate(Date.from(clock.instant()));
            message.saveChanges();
            var buffer = new ByteArrayOutputStream();
            message.writeTo(buffer);
            raw = Base64.getUrlEncoder().withoutPadding().encodeToString(buffer.toByteArray());
        } catch (MessagingException | IOException failure) {
            LOG.warn("Could not prepare Gmail OTP message");
            throw OtpMailSender.deliveryFailed();
        }

        String token = accessToken(null);
        try {
            try {
                sendRaw(token, raw);
            } catch (HttpClientErrorException.Unauthorized unauthorized) {
                sendRaw(accessToken(token), raw);
            }
        } catch (RestClientException failure) {
            logFailure("send", failure);
            throw OtpMailSender.deliveryFailed();
        }
    }

    private void sendRaw(String token, String raw) {
        client.post().uri(SEND_URL)
                .headers(headers -> headers.setBearerAuth(token))
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("raw", raw))
                .retrieve().toBodilessEntity();
    }

    private synchronized String accessToken(String rejectedToken) {
        Instant now = clock.instant();
        if (accessToken != null && !accessToken.equals(rejectedToken) && now.isBefore(refreshAt)) {
            return accessToken;
        }
        accessToken = null;
        var form = new LinkedMultiValueMap<String, String>();
        form.add("client_id", clientId);
        form.add("client_secret", clientSecret);
        form.add("refresh_token", refreshToken);
        form.add("grant_type", "refresh_token");
        try {
            var response = client.post().uri(TOKEN_URL)
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form)
                    .retrieve().body(TokenResponse.class);
            if (response == null || response.access_token() == null || response.access_token().isBlank()
                    || response.expires_in() <= 0) {
                LOG.warn("Gmail OAuth token response was incomplete");
                throw OtpMailSender.deliveryFailed();
            }
            accessToken = response.access_token();
            long lifetime = response.expires_in();
            refreshAt = now.plusSeconds(lifetime - Math.min(60, lifetime / 2));
            return accessToken;
        } catch (RestClientException failure) {
            logFailure("token refresh", failure);
            throw OtpMailSender.deliveryFailed();
        }
    }

    private static void logFailure(String stage, RestClientException failure) {
        if (failure instanceof RestClientResponseException response) {
            LOG.warn("Gmail OTP {} failed with HTTP {}", stage, response.getStatusCode().value());
        } else {
            LOG.warn("Gmail OTP {} could not complete the HTTPS request", stage);
        }
    }

    private record TokenResponse(String access_token, long expires_in) {}
}
