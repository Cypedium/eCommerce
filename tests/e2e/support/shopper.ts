import { expect, type Page } from "@playwright/test";
import { signIn, type Shopper } from "./sign-in.ts";
import { PAYMENT_PAGES_PATH, STOREFRONT_URL } from "./stack.ts";

export interface Product {
  id: string;
  slug: string;
  name: string;
}

export interface PlacedOrder {
  number: string;
}

/** Puts one unit in a signed-out visitor's cart, signs in on the way to checkout, and stops at the payment page. */
export const checkOut = async (page: Page, shopper: Shopper, product: Product): Promise<void> => {
  await page.goto(`${STOREFRONT_URL}/products/${product.slug}`);
  // The account menu is drawn in the browser only: once it is there, the page reacts to clicks.
  await expect(page.getByRole("link", { name: "Sign in" })).toBeVisible();
  await page.getByRole("button", { name: "Add to cart" }).click();
  await page.getByRole("link", { name: "View cart" }).click();
  await page.getByRole("link", { name: "Sign in to check out" }).click();
  await signIn(page, shopper);

  // The guest cart has become the shopper's cart.
  const summary = page.getByRole("complementary", { name: "Order summary" });
  await expect(summary.getByRole("listitem").filter({ hasText: product.name })).toBeVisible();
  await expect(
    summary.getByRole("listitem"),
    `${shopper}'s cart holds other products too. Sign in to the storefront as ${shopper}, empty the cart and run the test again.`,
  ).toHaveText([new RegExp(`^\\s*1 × ${product.name}`)]);

  await page.getByLabel("Full name").fill("Test Testsson");
  await page.getByLabel("Street address").fill("Testgatan 1");
  await page.getByLabel("Postal code").fill("111 22");
  await page.getByLabel("City").fill("Stockholm");
  await page.getByRole("button", { name: "Continue to payment" }).click();
  await page.waitForURL((url) => url.origin !== STOREFRONT_URL);
  expect(new URL(page.url()).pathname, "Not the payment simulator: does frontend/storefront-web/.env still point at the mock API?").toContain(
    PAYMENT_PAGES_PATH,
  );
};

/** Answers on the payment simulator's page and returns to the order's page in the storefront. */
export const pay = async (page: Page, decision: "Approve" | "Decline"): Promise<PlacedOrder> => {
  await page.getByRole("button", { name: decision }).click();
  await page.waitForURL(`${STOREFRONT_URL}/orders/**`);
  const heading = page.getByRole("heading", { level: 1, name: /^Order \S+$/ });
  return { number: (await heading.innerText()).replace("Order ", "") };
};
