import { expect, type Page } from "@playwright/test";
import { signIn } from "./sign-in.ts";
import { ADMIN_URL } from "./stack.ts";

/** Signs in as the warehouse worker. Fails if other orders wait, since a worker can only claim the oldest. */
export const openEmptyPickQueue = async (page: Page): Promise<void> => {
  await page.goto(`${ADMIN_URL}/warehouse`);
  await signIn(page, "warehouse");
  await expect(page.getByRole("heading", { name: "Queue", exact: true })).toBeVisible();
  await expect(
    page.getByRole("cell", { name: "The queue is empty." }),
    "Other orders wait in the pick queue. The test would pack them, so pack them yourself first (admin app, user warehouse).",
  ).toBeVisible();
};

export const pack = async (page: Page, orderNumber: string): Promise<void> => {
  await expect(page.getByRole("cell", { name: orderNumber })).toBeVisible({ timeout: 60_000 });
  await page.getByRole("button", { name: "Claim oldest order" }).click();
  await expect(page.getByRole("heading", { name: `Your job: order ${orderNumber}` })).toBeVisible();
  for (const line of await page.getByRole("checkbox").all()) await line.check();
  await page.getByRole("button", { name: "Mark packed" }).click();
  await expect(page.getByText(`Order ${orderNumber} is packed.`)).toBeVisible();
};

/** Opens a product as admin and returns how many units can be sold, as inventory-service answers the page. */
export const availableStock = async (page: Page, productId: string): Promise<number> => {
  const answer = page.waitForResponse(
    (response) => response.url().endsWith(`/v1/admin/stock/${productId}`) && response.request().method() === "GET",
  );
  await page.goto(`${ADMIN_URL}/products/${productId}`);
  // Only the first visit asks for a password; after that Keycloak remembers the session.
  const form = page.locator("#username");
  await Promise.race([answer, form.waitFor().then(() => signIn(page, "admin"))].map((step) => step.catch(() => undefined)));
  const stock = (await (await answer).json()) as { available: number };
  return stock.available;
};
