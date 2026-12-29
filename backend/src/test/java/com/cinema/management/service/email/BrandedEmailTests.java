package com.cinema.management.service.email;

import com.cinema.management.model.entity.account.User;
import com.cinema.management.service.authentication.DefaultPasswordResetService;
import jakarta.mail.BodyPart;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mail.javamail.JavaMailSender;

import java.util.Properties;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BrandedEmailTests {
    private static final String LINK = "https://cinema.example/account/confirm-email?userId=42&token=abc";
    private final JavaMailSender mail = mock(JavaMailSender.class);
    private final User user = new User();
    private SpringEmailSender sender;

    @BeforeEach
    void setUp() {
        @SuppressWarnings("unchecked")
        ObjectProvider<JavaMailSender> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(mail);
        when(mail.createMimeMessage()).thenAnswer(call -> new MimeMessage(Session.getInstance(new Properties())));
        sender = new SpringEmailSender(provider);
        user.setEmail("a@example.com");
        user.setFullName("Đàm Xuân Bắc");
    }

    @Test
    void verificationEmailCarriesInlineLogoAndClickableLink() throws Exception {
        new EmailVerificationService(sender).sendVerificationEmail(user, LINK).join();

        MimeMultipart related = sentParts();
        String html = html(related);
        assertTrue(html.contains("src=\"cid:cosmos-logo\""));
        assertTrue(html.contains("Xin chào Đàm Xuân Bắc,"));
        assertEquals(2, html.split(Pattern.quote("href=\"" + LINK.replace("&", "&amp;") + "\""), -1).length - 1);

        BodyPart logo = related.getBodyPart(1);
        assertEquals("<cosmos-logo>", logo.getHeader("Content-ID")[0]);
        assertEquals("inline", logo.getDisposition());
        assertTrue(logo.isMimeType("image/png"));
        assertTrue(logo.getInputStream().readAllBytes().length > 1000);
    }

    @Test
    void recoveryEmailsShareTheLayoutAndGoogleHelpLinksToThePublicLoginPage() throws Exception {
        var recovery = new DefaultPasswordResetService(sender, "https://cinema.example");
        recovery.sendPasswordResetEmail(user, LINK).join();
        String reset = html(sentParts());
        assertTrue(reset.contains("cid:cosmos-logo"));
        assertTrue(reset.contains("30 phút và chỉ dùng được 1 lần"));

        clearInvocations(mail);
        recovery.sendGoogleOnlyPasswordHelpEmail(user).join();
        String google = html(sentParts());
        assertTrue(google.contains("cid:cosmos-logo"));
        assertTrue(google.contains("href=\"https://cinema.example/account/login\""));
        assertFalse(google.contains("Nút không hoạt động?"));
    }

    @Test
    void templateEscapesNamesAndLinks() {
        String html = EmailTemplate.action("T", "<script>x</script> 100%s", "M", "B",
                "https://cinema.example/?a=\"><img src=x>", "N", "D");
        assertFalse(html.contains("<script>"));
        assertFalse(html.contains("<img src=x>"));
        assertTrue(html.contains("&lt;script&gt;x&lt;/script&gt; 100%s"));
    }

    @Test
    void plainHtmlEmailHasNoAttachment() throws Exception {
        sender.sendHtmlEmail("a@example.com", "Subject", "<p>Hello</p>").join();
        assertInstanceOf(String.class, sentMessage().getContent());
    }

    private MimeMessage sentMessage() throws Exception {
        var sent = ArgumentCaptor.forClass(MimeMessage.class);
        verify(mail).send(sent.capture());
        sent.getValue().saveChanges();
        return sent.getValue();
    }

    private MimeMultipart sentParts() throws Exception {
        MimeMessage message = sentMessage();
        assertTrue(message.isMimeType("multipart/related"));
        return (MimeMultipart) message.getContent();
    }

    private String html(MimeMultipart parts) throws Exception {
        assertTrue(parts.getBodyPart(0).isMimeType("text/html"));
        return (String) parts.getBodyPart(0).getContent();
    }
}
