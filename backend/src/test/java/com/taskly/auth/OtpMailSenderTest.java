package com.taskly.auth;

import com.taskly.common.exception.DomainException;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import java.io.ByteArrayInputStream;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class OtpMailSenderTest {
    private static final String TOKEN = "https://oauth2.googleapis.com/token";
    private static final String SEND = "https://gmail.googleapis.com/gmail/v1/users/me/messages/send";

    @Test
    void verificationEmailContainsCodeRecipientAndExpiry() {
        JavaMailSender mail = mock(JavaMailSender.class);
        new OtpMailSender(mail, "sender@gmail.com", 5, "smtp", mock(GmailOtpTransport.class))
                .sendVerification("customer@gmail.com", "012345");
        ArgumentCaptor<SimpleMailMessage> message = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(mail).send(message.capture());
        assertEquals("sender@gmail.com", message.getValue().getFrom());
        assertArrayEquals(new String[]{"customer@gmail.com"}, message.getValue().getTo());
        assertTrue(message.getValue().getText().contains("012345"));
        assertTrue(message.getValue().getText().contains("5 phút"));
    }

    @Test
    void deliveryFailureReturnsUsefulErrorWithoutSmtpDetails() {
        JavaMailSender mail = mock(JavaMailSender.class);
        doThrow(new MailSendException("private SMTP details")).when(mail).send(any(SimpleMailMessage.class));
        DomainException error = assertThrows(DomainException.class,
                () -> new OtpMailSender(mail, "sender@gmail.com", 5, "smtp", mock(GmailOtpTransport.class))
                        .sendVerification("customer@gmail.com", "012345"));
        assertEquals("EMAIL_DELIVERY_FAILED", error.getCode());
        assertFalse(error.getMessage().contains("private SMTP details"));
    }

    @Test
    void gmailSendsUtf8VerificationAndResetEmailsAndRefreshesExpiredToken() {
        var builder = RestClient.builder();
        var server = MockRestServiceServer.bindTo(builder).build();
        var mail = mock(JavaMailSender.class);
        var clock = mock(Clock.class);
        var now = Instant.parse("2026-12-01T00:00:00Z");
        when(clock.instant()).thenReturn(now);
        var sender = new OtpMailSender(mail, "TaskLy <sender@gmail.com>", 5, "gmail", transport(builder, clock));
        expectRefresh(server, "token-1");
        expectMessage(server, "token-1", "Xác minh tài khoản TaskLy");
        expectMessage(server, "token-1", "Khôi phục mật khẩu TaskLy");
        expectRefresh(server, "token-2");
        expectMessage(server, "token-2", "Xác minh tài khoản TaskLy");
        sender.sendVerification("customer@gmail.com", "012345");
        sender.sendPasswordReset("customer@gmail.com", "012345");
        when(clock.instant()).thenReturn(now.plusSeconds(3600));
        sender.sendVerification("customer@gmail.com", "012345");
        verifyNoInteractions(mail);
        server.verify();
    }

    @Test
    void retriesOnlyAnExplicitUnauthorizedSendAndSanitizesProviderErrors() {
        var builder = RestClient.builder();
        var server = MockRestServiceServer.bindTo(builder).build();
        var mail = mock(JavaMailSender.class);
        var sender = new OtpMailSender(mail, "sender@gmail.com", 5, "gmail",
                transport(builder, Clock.fixed(Instant.EPOCH, ZoneOffset.UTC)));
        expectRefresh(server, "old-token");
        server.expect(requestTo(SEND)).andExpect(header("Authorization", "Bearer old-token"))
                .andRespond(withUnauthorizedRequest());
        expectRefresh(server, "fresh-token");
        expectMessage(server, "fresh-token", "Xác minh tài khoản TaskLy");
        server.expect(requestTo(SEND)).andRespond(withServerError().body("provider diagnostic"));
        sender.sendVerification("customer@gmail.com", "012345");
        var failure = assertThrows(DomainException.class,
                () -> sender.sendPasswordReset("customer@gmail.com", "012345"));
        assertEquals("EMAIL_DELIVERY_FAILED", failure.getCode());
        assertFalse(failure.getMessage().contains("provider diagnostic"));
        verifyNoInteractions(mail);
        server.verify();
    }

    private GmailOtpTransport transport(RestClient.Builder builder, Clock clock) {
        return new GmailOtpTransport(builder.build(), clock, "test-client", "test-secret", "test-refresh");
    }

    private void expectRefresh(MockRestServiceServer server, String token) {
        server.expect(requestTo(TOKEN))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_FORM_URLENCODED))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("grant_type=refresh_token")))
                .andRespond(withSuccess("{\"access_token\":\"" + token + "\",\"expires_in\":3600}", MediaType.APPLICATION_JSON));
    }

    private void expectMessage(MockRestServiceServer server, String token, String subject) {
        server.expect(requestTo(SEND)).andExpect(header("Authorization", "Bearer " + token))
                .andExpect(request -> {
                    var json = new ObjectMapper().readTree(((MockClientHttpRequest) request).getBodyAsString());
                    var raw = Base64.getUrlDecoder().decode(json.get("raw").asText());
                    try {
                        var message = new MimeMessage(Session.getInstance(new Properties()), new ByteArrayInputStream(raw));
                        assertTrue(message.getFrom()[0].toString().contains("sender@gmail.com"));
                        assertEquals("customer@gmail.com", message.getAllRecipients()[0].toString());
                        assertEquals(subject, message.getSubject());
                        assertTrue(message.getContent().toString().contains("012345"));
                        assertTrue(message.getContent().toString().contains("5 phút"));
                    } catch (jakarta.mail.MessagingException invalid) {
                        throw new AssertionError("Cannot parse test MIME message", invalid);
                    }
                }).andRespond(withSuccess("{\"id\":\"test-message\"}", MediaType.APPLICATION_JSON));
    }
}
