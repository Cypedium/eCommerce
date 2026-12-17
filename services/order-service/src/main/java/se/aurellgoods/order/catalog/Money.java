package se.aurellgoods.order.catalog;

/** Amount in minor units (öre for SEK), as in libs/contracts. */
public record Money(long amount, String currency) {

    public static final String SEK = "SEK";

    public static Money sek(long amount) {
        return new Money(amount, SEK);
    }

    public Money times(int quantity) {
        return new Money(Math.multiplyExact(amount, quantity), currency);
    }
}
