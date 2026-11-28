package app.certeditor.auth;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;

/**
 * Sends e-mail through SMTP when MAIL_HOST is set. Without it (local runs) the message, including
 * any link, is written to the log instead so sign-in flows still work end to end.
 */
@Component
public class Mailer {
    private static final Logger log = LoggerFactory.getLogger(Mailer.class);

    public record Sent(String to, String subject, String body) { }

    private final ObjectProvider<JavaMailSender> sender;
    private final String host;
    private final String from;
    private final Deque<Sent> recent = new ArrayDeque<>();

    public Mailer(ObjectProvider<JavaMailSender> sender, @Value("${spring.mail.host:}") String host,
                  @Value("${app.mail-from}") String from) {
        this.sender = sender;
        this.host = host;
        this.from = from;
    }

    public void send(String to, String subject, String body) {
        synchronized (recent) {
            recent.addFirst(new Sent(to, subject, body));
            while (recent.size() > 20) recent.removeLast();
        }
        JavaMailSender s = host == null || host.isBlank() ? null : sender.getIfAvailable();
        if (s == null) {
            log.info("E-mail (SMTP not configured) to={} subject={}\n{}", to, subject, body);
            return;
        }
        try {
            SimpleMailMessage m = new SimpleMailMessage();
            m.setFrom(from);
            m.setTo(to);
            m.setSubject(subject);
            m.setText(body);
            s.send(m);
        } catch (Exception e) {
            log.warn("Could not send e-mail to {}: {}", to, e.getMessage());
        }
    }

    public boolean configured() { return host != null && !host.isBlank(); }

    /** Outcome of a delivery attempt: SENT, LOGGED (no SMTP configured) or FAILED with a reason. */
    public record Result(String status, String error) { }

    /**
     * Sends one message with an optional PDF attachment, reporting the outcome instead of swallowing
     * it, so certificate deliveries can be tracked and retried. {@code senderName} replaces the
     * display name of MAIL_FROM (the address stays the configured, verified one).
     */
    public Result deliver(String to, String subject, String body, String senderName, String replyTo, String filename, byte[] attachment) {
        return deliver(to, subject, body, senderName, replyTo, filename, attachment, Map.of());
    }

    /** As above, adding headers (e.g. X-CE-Delivery, which a mail provider can echo back in delivery events). */
    public Result deliver(String to, String subject, String body, String senderName, String replyTo, String filename, byte[] attachment,
                          Map<String, String> headers) {
        synchronized (recent) {
            recent.addFirst(new Sent(to, subject, body));
            while (recent.size() > 20) recent.removeLast();
        }
        JavaMailSender s = configured() ? sender.getIfAvailable() : null;
        if (s == null) {
            log.info("E-mail (SMTP not configured) to={} subject={} attachment={}\n{}", to, subject, filename, body);
            return new Result("LOGGED", null);
        }
        try {
            jakarta.mail.internet.MimeMessage m = s.createMimeMessage();
            org.springframework.mail.javamail.MimeMessageHelper h = new org.springframework.mail.javamail.MimeMessageHelper(m, attachment != null, "UTF-8");
            jakarta.mail.internet.InternetAddress fromAddr = new jakarta.mail.internet.InternetAddress(from);
            if (senderName != null && !senderName.isBlank()) fromAddr = new jakarta.mail.internet.InternetAddress(fromAddr.getAddress(), senderName, "UTF-8");
            h.setFrom(fromAddr);
            h.setTo(to);
            if (replyTo != null && !replyTo.isBlank()) h.setReplyTo(replyTo);
            h.setSubject(subject);
            h.setText(body, false);
            for (Map.Entry<String, String> e : headers.entrySet()) if (e.getValue() != null) m.setHeader(e.getKey(), e.getValue());
            if (attachment != null) h.addAttachment(filename, new org.springframework.core.io.ByteArrayResource(attachment), "application/pdf");
            s.send(m);
            return new Result("SENT", null);
        } catch (Exception e) {
            log.warn("Could not deliver e-mail to {}: {}", to, e.getMessage());
            String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            return new Result("FAILED", msg.substring(0, Math.min(400, msg.length())));
        }
    }

    /** Most recent messages (newest first); used by tests and the local setup. */
    public List<Sent> recent() {
        synchronized (recent) { return List.copyOf(recent); }
    }
}
