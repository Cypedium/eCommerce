package se.aurellgoods.order.order;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;

import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** Personal data: never logged, never in events (ADR 0004). */
@Embeddable
@Getter
@AllArgsConstructor
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ShippingAddress {

    @Column(name = "ship_full_name")
    private String fullName;

    @Column(name = "ship_street")
    private String street;

    @Column(name = "ship_postal_code")
    private String postalCode;

    @Column(name = "ship_city")
    private String city;

    @Column(name = "ship_country")
    private String country;

    @Column(name = "ship_email")
    private String email;

    @Column(name = "ship_phone")
    private String phone;
}
