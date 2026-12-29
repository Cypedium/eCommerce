package se.aurellgoods.notification.email;

import java.net.URI;
import java.text.NumberFormat;
import java.util.Currency;
import java.util.List;
import java.util.Locale;

import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;
import org.thymeleaf.ITemplateEngine;
import org.thymeleaf.context.Context;

import se.aurellgoods.notification.NotificationProperties;
import se.aurellgoods.notification.clients.OrderClient.Address;
import se.aurellgoods.notification.clients.OrderClient.Money;
import se.aurellgoods.notification.clients.OrderClient.Order;
import se.aurellgoods.notification.messaging.NotifyEmail;

/** Fills in an email's subject, HTML and plain text. The HTML templates escape everything that comes from the order. */
@Component
public class EmailTemplates {

    /** Prices look as in the shop, for example "199,00 kr". */
    private static final Locale PRICES = Locale.of("sv", "SE");
    private static final double MINOR_UNITS_PER_MAJOR = 100;

    private final ITemplateEngine templates;
    private final URI storefrontUrl;

    public EmailTemplates(ITemplateEngine templates, NotificationProperties properties) {
        this.templates = templates;
        this.storefrontUrl = properties.storefrontUrl();
    }

    public record Email(String subject, String html, String text) {
    }

    /** One order line as the templates show it. */
    public record Line(String name, int quantity, String price) {
    }

    Email render(Order order, NotifyEmail request) {
        EmailType type = request.type();
        Context context = new Context(Locale.ENGLISH);
        Address address = order.shippingAddress();
        context.setVariable("subject", type.subject(order.number()));
        context.setVariable("number", order.number());
        context.setVariable("lines", lines(order));
        context.setVariable("total", price(order.total(), 1));
        context.setVariable("address", List.of(address.fullName(), address.street(),
                address.postalCode() + " " + address.city()));
        context.setVariable("orderUrl", UriComponentsBuilder.fromUri(storefrontUrl)
                .pathSegment("orders", request.orderId()).toUriString());
        context.setVariable("carrier", request.carrier());
        context.setVariable("trackingNumber", request.trackingNumber());
        context.setVariable("trackingUrl", https(request.trackingUrl()));
        return new Email(type.subject(order.number()), templates.process("html/" + type.getTemplate(), context),
                templates.process("text/" + type.getTemplate(), context));
    }

    private static List<Line> lines(Order order) {
        return order.lines().stream()
                .map(line -> new Line(line.name(), line.quantity(), price(line.unitPrice(), line.quantity())))
                .toList();
    }

    private static String price(Money money, int quantity) {
        NumberFormat format = NumberFormat.getCurrencyInstance(PRICES);
        format.setCurrency(Currency.getInstance(money.currency()));
        return format.format(money.amount() * quantity / MINOR_UNITS_PER_MAJOR);
    }

    /** Null unless it is an https link, so a bad event cannot put another kind of link in an email. */
    private static String https(String url) {
        return url != null && url.startsWith("https://") ? url : null;
    }
}
