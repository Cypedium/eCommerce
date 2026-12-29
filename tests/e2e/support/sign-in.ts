import type { Page } from "@playwright/test";
import { ISSUER_URL, testUserPassword } from "./stack.ts";

export type Shopper = "anna" | "bertil";
export type Staff = "admin" | "warehouse";

/** Fills in Keycloak's sign-in page and waits until it sends the browser back to the app. */
export const signIn = async (page: Page, user: Shopper | Staff): Promise<void> => {
  await page.waitForURL(`${ISSUER_URL}/**`);
  await page.locator("#username").fill(user);
  await page.locator("#password").fill(testUserPassword());
  await page.locator("#kc-login").click();
  await page.waitForURL((url) => !url.href.startsWith(ISSUER_URL));
};
