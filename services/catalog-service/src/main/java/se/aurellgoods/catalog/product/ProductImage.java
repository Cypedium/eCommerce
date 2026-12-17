package se.aurellgoods.catalog.product;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;

import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Embeddable
@Getter
@AllArgsConstructor
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ProductImage {

    private String url;

    private String alt;

    @Column(name = "credit_creator")
    private String creditCreator;

    @Column(name = "credit_license")
    private String creditLicense;

    @Column(name = "credit_license_url")
    private String creditLicenseUrl;

    @Column(name = "credit_source_url")
    private String creditSourceUrl;

    /** The credit is all four fields or none (contract: ImageCredit fields are non-null). */
    public boolean hasCredit() {
        return creditCreator != null && creditLicense != null && creditLicenseUrl != null && creditSourceUrl != null;
    }
}
