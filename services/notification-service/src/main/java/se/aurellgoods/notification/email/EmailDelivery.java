package se.aurellgoods.notification.email;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** One email the mail server accepted. Never holds the address: that stays in order-service. */
@Entity
@Table(name = "email_delivery")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class EmailDelivery {

    @Id
    private UUID id;

    @Column(name = "order_id")
    private UUID orderId;

    @Enumerated(EnumType.STRING)
    private EmailType type;

    @Column(name = "sent_at")
    private Instant sentAt;
}
