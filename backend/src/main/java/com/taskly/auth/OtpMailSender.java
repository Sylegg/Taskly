package com.taskly.auth;

import com.taskly.common.exception.DomainException;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;
import org.springframework.web.util.HtmlUtils;

@Service
public class OtpMailSender {
    private static final String UTF_8 = StandardCharsets.UTF_8.name();
    private static final String HTML_TEMPLATE = loadTemplate();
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
        send(email, "Xác minh tài khoản TaskLy", "Xác minh tài khoản",
                "Nhập mã bên dưới trong TaskLy để hoàn tất xác minh tài khoản.", code);
    }

    public void sendPasswordReset(String email, String code) {
        send(email, "Khôi phục mật khẩu TaskLy", "Khôi phục mật khẩu",
                "Nhập mã bên dưới trong TaskLy để đặt lại mật khẩu.", code);
    }

    private void send(String email, String subject, String heading, String instruction, String code) {
        String validity = "Mã có hiệu lực trong " + ttlMinutes + " phút.";
        String safety = "Không chia sẻ mã này với bất kỳ ai. Nếu bạn không yêu cầu, hãy bỏ qua email này.";
        String text = heading + "\n\n" + instruction + "\n\n" + code + "\n" + validity + "\n\n" + safety;
        String html = HTML_TEMPLATE
                .replace("{{heading}}", heading)
                .replace("{{instruction}}", instruction)
                .replace("{{validity}}", validity)
                .replace("{{safety}}", safety)
                .replace("{{code}}", HtmlUtils.htmlEscape(code));
        switch (provider) {
            case "gmail" -> gmail.send(from, email, subject, text, html);
            case "smtp" -> {
                try {
                    var message = mailSender.createMimeMessage();
                    message.setFrom(new InternetAddress(from, true));
                    message.setRecipient(Message.RecipientType.TO, new InternetAddress(email, true));
                    message.setSubject(subject, UTF_8);
                    setContent(message, text, html);
                    mailSender.send(message);
                } catch (MailException | MessagingException failure) {
                    throw deliveryFailed();
                }
            }
            default -> throw deliveryFailed();
        }
    }

    static void setContent(MimeMessage message, String text, String html) throws MessagingException {
        var plainPart = new MimeBodyPart();
        plainPart.setText(text, UTF_8);
        var htmlPart = new MimeBodyPart();
        htmlPart.setText(html, UTF_8, "html");
        var alternatives = new MimeMultipart("alternative");
        alternatives.addBodyPart(plainPart);
        alternatives.addBodyPart(htmlPart);
        message.setContent(alternatives);
    }

    private static String loadTemplate() {
        try {
            return new ClassPathResource("mail/otp.html").getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException failure) {
            throw new IllegalStateException("Unable to load the TaskLy OTP email template.", failure);
        }
    }

    static DomainException deliveryFailed() {
        return new DomainException("EMAIL_DELIVERY_FAILED",
                "Chưa gửi được email xác minh. Vui lòng thử lại sau.", HttpStatus.SERVICE_UNAVAILABLE);
    }
}
