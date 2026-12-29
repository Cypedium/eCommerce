import { expect, test } from "@playwright/test";
import { emailsWithSubject } from "../support/mailbox.ts";
import { checkOut, pay, type Product } from "../support/shopper.ts";
import { availableStock, openEmptyPickQueue, pack } from "../support/staff.ts";

const TOWELS: Product = { id: "prod-1002", slug: "linen-tea-towels", name: "Linen tea towels, 2-pack" };
const PAN: Product = { id: "prod-1001", slug: "cast-iron-pan-28", name: "Cast iron pan 28 cm" };

/** MVP acceptance criterion (CLAUDE.md §10): stock is released within 30 s of a failed payment. */
const RELEASED_WITHIN_MS = 30_000;

test("an order ships by itself once the warehouse has packed it", async ({ browser }) => {
  const shopper = await (await browser.newContext()).newPage();
  const warehouse = await (await browser.newContext()).newPage();
  await openEmptyPickQueue(warehouse);

  await checkOut(shopper, "anna", TOWELS);
  const order = await pay(shopper, "Approve");
  await pack(warehouse, order.number);

  // The page refreshes itself: nobody reloads it, and nobody but the warehouse has done anything.
  await expect(shopper.getByText("Your order is on its way.")).toBeVisible({ timeout: 60_000 });
  await expect(shopper.getByText(/^\s*Tracking number\s+PN\w+/)).toBeVisible();

  for (const subject of [`Your order ${order.number} is confirmed`, `Your order ${order.number} has shipped`]) {
    await expect.poll(() => emailsWithSubject(subject), { message: `Email "${subject}"` }).toBe(1);
  }
});

test("a declined payment stops the order and releases the stock", async ({ browser }) => {
  const shopper = await (await browser.newContext()).newPage();
  const admin = await (await browser.newContext()).newPage();
  const before = await availableStock(admin, PAN.id);

  await checkOut(shopper, "bertil", PAN);
  expect(await availableStock(admin, PAN.id), "The unit is reserved while the shopper pays").toBe(before - 1);

  const declinedAt = Date.now();
  await pay(shopper, "Decline");
  await expect(shopper.getByText("Payment failed", { exact: true }).first()).toBeVisible();
  await expect
    .poll(() => availableStock(admin, PAN.id), {
      message: "The unit is released within 30 s of the declined payment",
      timeout: Math.max(1, declinedAt + RELEASED_WITHIN_MS - Date.now()),
    })
    .toBe(before);
});
