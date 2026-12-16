package se.aurellgoods.catalog.product;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;

@Embeddable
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

    protected ProductImage() {
    }

    public ProductImage(String url, String alt, String creditCreator, String creditLicense, String creditLicenseUrl,
            String creditSourceUrl) {
        this.url = url;
        this.alt = alt;
        this.creditCreator = creditCreator;
        this.creditLicense = creditLicense;
        this.creditLicenseUrl = creditLicenseUrl;
        this.creditSourceUrl = creditSourceUrl;
    }

    public String getUrl() {
        return url;
    }

    public String getAlt() {
        return alt;
    }

    /** The credit is all four fields or none (contract: ImageCredit fields are non-null). */
    public boolean hasCredit() {
        return creditCreator != null && creditLicense != null && creditLicenseUrl != null && creditSourceUrl != null;
    }

    public String getCreditCreator() {
        return creditCreator;
    }

    public String getCreditLicense() {
        return creditLicense;
    }

    public String getCreditLicenseUrl() {
        return creditLicenseUrl;
    }

    public String getCreditSourceUrl() {
        return creditSourceUrl;
    }
}
