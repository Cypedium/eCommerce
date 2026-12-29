package se.aurellgoods.notification.email;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import jakarta.mail.MessagingException;
import jakarta.mail.SendFailedException;
import jakarta.mail.internet.MimeMessage;

import lombok.RequiredArgsConstructor;

import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;

import se.aurellgoods.notification.NotificationProperties;
import se.aurellgoods.platform.work.PermanentFailure;

/**
 * Hands an email to the SMTP server. An address that is malformed, or that the server refuses for good, is a
 * {@link PermanentFailure}; anything else can heal and is retried. The address is personal data: never logged, and not
 * in the exception messages written here.
 */
@Component
@RequiredArgsConstructor
public class EmailSender {

    private final JavaMailSender mail;
    private final NotificationProperties properties;

    void send(String to, EmailTemplates.Email email) {
        MimeMessage message = mail.createMimeMessage();
        try {
            MimeMessageHelper helper = new MimeMessageHelper(message, true, StandardCharsets.UTF_8.name());
            helper.setValidateAddresses(true);
            helper.setFrom(properties.from());
            helper.setSubject(email.subject());
            helper.setText(email.text(), email.html());
            setRecipient(helper, to);
        } catch (MessagingException e) {
            throw new IllegalStateException("Could not build the email", e);
        }
        try {
            mail.send(message);
        } catch (MailSendException e) {
            if (refusedForGood(e)) {
                throw new PermanentFailure("the mail server refused the address");
            }
            throw e;
        }
    }

    private static void setRecipient(MimeMessageHelper helper, String to) {
        try {
            helper.setTo(to);
        } catch (MessagingException e) {
            throw new PermanentFailure("the order's email address is malformed");
        }
    }

    /** JavaMail lists addresses refused with a permanent (5xx) answer as invalid, temporary (4xx) ones as unsent. */
    private static boolean refusedForGood(MailSendException e) {
        return Arrays.stream(e.getMessageExceptions())
                .anyMatch(cause -> cause instanceof SendFailedException failed
                        && failed.getInvalidAddresses() != null && failed.getInvalidAddresses().length > 0);
    }
}
