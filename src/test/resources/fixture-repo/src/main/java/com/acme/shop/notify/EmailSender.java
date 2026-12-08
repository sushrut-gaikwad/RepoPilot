package com.acme.shop.notify;

import java.util.logging.Logger;

import com.acme.shop.order.Order;

/** Sends transactional emails through the SMTP relay configured by {@code SMTP_HOST}. */
public class EmailSender {

    private static final Logger LOG = Logger.getLogger(EmailSender.class.getName());
    private static final int MAX_ATTEMPTS = 3;

    private final SmtpTransport transport;

    public EmailSender(SmtpTransport transport) {
        this.transport = transport;
    }

    /** Emails the order summary. Retries up to three times, then logs and gives up without failing checkout. */
    public void sendOrderConfirmation(String to, Order order) {
        String subject = "Your Acme order " + order.id();
        String body = "Thanks for your order! Total: " + order.total() + " (" + order.lines().size() + " items)";
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            try {
                transport.send(to, subject, body);
                return;
            } catch (RuntimeException e) {
                LOG.warning("Email attempt " + attempt + " failed: " + e.getMessage());
            }
        }
        LOG.severe("Giving up on confirmation email for order " + order.id());
    }

    public interface SmtpTransport {
        void send(String to, String subject, String body);
    }
}
