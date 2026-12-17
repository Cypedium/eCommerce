package se.aurellgoods.catalog.product;

/** Same rule as {@code applyDiscount} in frontend/packages/shared/src/money.ts, so all clients show one price. */
public final class Pricing {

    private static final long PERCENT_TIMES_ORE_PER_KRONA = 100L * 100L;

    private Pricing() {
    }

    /** What the shopper pays: the list price less the discount, rounded half-up to whole kronor. */
    public static int salePrice(int listPriceAmount, Integer discountPercent) {
        if (discountPercent == null || discountPercent == 0) {
            return listPriceAmount;
        }
        long discounted = (long) listPriceAmount * (100 - discountPercent);
        return Math.toIntExact((discounted + PERCENT_TIMES_ORE_PER_KRONA / 2) / PERCENT_TIMES_ORE_PER_KRONA * 100);
    }
}
