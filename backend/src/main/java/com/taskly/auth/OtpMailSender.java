package com.taskly.auth;

import org.springframework.beans.factory.annotation.Value;
import com.taskly.common.exception.DomainException;
import org.springframework.http.HttpStatus;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;

@Service
public class OtpMailSender {
    private final JavaMailSender mailSender;
    private final String from;
    private final int ttlMinutes;
    private final String provider;
    private final GmailOtpTransport gmail;

    public OtpMailSender(JavaMailSender mailSender, @Value("${app.mail.from}") String from,
                         @Value("${app.auth.otp-ttl-minutes}") int ttlMinutes,
                         @Value("${MAIL_PROVIDER:smtp}") String provider, GmailOtpTransport gmail) {
        this.mailSender = mailSender;
        this.from = from;
        this.ttlMinutes = ttlMinutes;
        this.provider = provider.trim().toLowerCase(java.util.Locale.ROOT);
        this.gmail = gmail;
    }

    public void sendVerification(String email, String code) {
        send(email, "Xác minh tài khoản TaskLy", "Mã xác minh TaskLy của bạn là " + code);
    }

    public void sendPasswordReset(String email, String code) {
        send(email, "Khôi phục mật khẩu TaskLy", "Mã khôi phục mật khẩu TaskLy của bạn là " + code);
    }

    private void send(String email, String subject, String body) {
        String text = body + ".\nMã có hiệu lực trong " + ttlMinutes
                + " phút. Không chia sẻ mã này với bất kỳ ai.\nNếu bạn không yêu cầu, hãy bỏ qua email này.";
        switch (provider) {
            case "gmail" -> gmail.send(from, email, subject, text);
            case "smtp" -> {
                var message = new SimpleMailMessage();
                message.setFrom(from);
                message.setTo(email);
                message.setSubject(subject);
                message.setText(text);
                try {
                    mailSender.send(message);
                } catch (MailException failure) {
                    throw deliveryFailed();
                }
            }
            default -> throw deliveryFailed();
        }
    }

    static DomainException deliveryFailed() {
        return new DomainException("EMAIL_DELIVERY_FAILED",
                "Chưa gửi được email xác minh. Vui lòng thử lại sau.", HttpStatus.SERVICE_UNAVAILABLE);
    }
}
