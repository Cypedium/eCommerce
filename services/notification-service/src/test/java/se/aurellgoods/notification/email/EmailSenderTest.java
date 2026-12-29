package se.aurellgoods.notification.email;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSenderImpl;

import se.aurellgoods.notification.NotificationProperties;
import se.aurellgoods.platform.work.PermanentFailure;

/** Failures before the mail server is reached. Its answers are covered by NotificationServiceIT. */
class EmailSenderTest {

    private static final EmailTemplates.Email EMAIL = new EmailTemplates.Email("Subject", "<p>Hi</p>", "Hi");

    @Test
    void aMailServerThatIsDownCanBeRetried() throws IOException {
        EmailSender sender = senderTo(freePort());

        assertThatThrownBy(() -> sender.send("anna@example.test", EMAIL)).isInstanceOf(MailSendException.class);
    }

    @Test
    void aMalformedAddressCannotAndIsNotRepeatedInTheError() throws IOException {
        EmailSender sender = senderTo(freePort());

        for (String address : new String[] {"not an address", "anna@example.test\r\nBcc: eve@example.test"}) {
            assertThatThrownBy(() -> sender.send(address, EMAIL)).isInstanceOf(PermanentFailure.class)
                    .hasMessage("the order's email address is malformed").hasNoCause();
        }
    }

    private static EmailSender senderTo(int port) {
        JavaMailSenderImpl mail = new JavaMailSenderImpl();
        mail.setHost("127.0.0.1");
        mail.setPort(port);
        return new EmailSender(mail, new NotificationProperties(URI.create("http://orders.test"),
                URI.create("https://shop.example"), "Aurell Goods <orders@aurellgoods.example>", Duration.ofHours(24), null));
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }
}
