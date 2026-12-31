package com.cinema.management.service.email;

import java.util.Map;
import java.util.concurrent.CompletableFuture;

public interface EmailSender {
    CompletableFuture<Void> sendHtmlEmail(String recipient, String subject, String htmlBody);

    /** With extra mail headers; a sender that knows none sends the email without them. */
    default CompletableFuture<Void> sendHtmlEmail(String recipient, String subject, String htmlBody, Map<String, String> headers) {
        return sendHtmlEmail(recipient, subject, htmlBody);
    }
}

