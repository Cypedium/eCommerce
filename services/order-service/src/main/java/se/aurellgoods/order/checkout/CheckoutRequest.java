package se.aurellgoods.order.checkout;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** POST /v1/checkout body; the ShippingAddress rules come from libs/contracts/openapi/common.v1.yaml. */
public record CheckoutRequest(@NotNull @Valid Address shippingAddress, @NotBlank @Size(max = 1000) String returnUrl) {

    public record Address(
            @NotBlank @Size(max = 120) String fullName,
            @NotBlank @Size(max = 200) String street,
            @NotNull @Pattern(regexp = "^[0-9]{3} ?[0-9]{2}$") String postalCode,
            @NotBlank @Size(max = 100) String city,
            @NotNull @Pattern(regexp = "SE") String country,
            @NotBlank @Email @Size(max = 254) String email,
            @Size(max = 30) @Pattern(regexp = "^[0-9 +()-]*$") String phone) {
    }
}
