package com.cinema.management.service.email;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mail.javamail.*;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

@Service
public class SpringEmailSender implements EmailSender {
    private static final ClassPathResource LOGO = new ClassPathResource("email/cosmos-logo.png");

    private final ObjectProvider<JavaMailSender> mailSenderProvider;

    public SpringEmailSender(ObjectProvider<JavaMailSender> mailSenderProvider) {
        this.mailSenderProvider = mailSenderProvider;
    }

    @Override
    public CompletableFuture<Void> sendHtmlEmail(String recipient, String subject, String htmlBody) {
        return sendHtmlEmail(recipient, subject, htmlBody, Map.of());
    }

    @Override
    public CompletableFuture<Void> sendHtmlEmail(
            String recipient, String subject, String htmlBody, Map<String, String> headers) {
        JavaMailSender mailSender = mailSenderProvider.getIfAvailable();
        if (mailSender == null) {
            return CompletableFuture.failedFuture(new IllegalStateException(
                    "Email is not configured. Set spring.mail.host and SMTP credentials."));
        }

        try {
            MimeMessage message = mailSender.createMimeMessage();
            boolean usesLogo = htmlBody.contains("cid:" + EmailTemplate.LOGO_CONTENT_ID);
            MimeMessageHelper helper = new MimeMessageHelper(message,
                    usesLogo ? MimeMessageHelper.MULTIPART_MODE_RELATED : MimeMessageHelper.MULTIPART_MODE_NO,
                    StandardCharsets.UTF_8.name());
            helper.setTo(recipient);
            helper.setSubject(subject);
            helper.setText(htmlBody, true);
            // Inline parts must be added after the text, or some clients cannot resolve them.
            if (usesLogo) helper.addInline(EmailTemplate.LOGO_CONTENT_ID, LOGO);
            for (var header : headers.entrySet()) message.setHeader(header.getKey(), header.getValue());
            mailSender.send(message);
            return CompletableFuture.completedFuture(null);
        } catch (MessagingException exception) {
            return CompletableFuture.failedFuture(exception);
        }
    }
}
