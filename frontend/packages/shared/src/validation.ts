import type { ShippingAddress } from "./types.ts";

/**
 * Request rules shared by the browser, the storefront BFF and the mock API. The address rules mirror order-service's
 * `CheckoutRequest.Address` (Bean Validation), so a mistake is caught before the request leaves the browser; the
 * services still enforce their own rules.
 */

/** Input that breaks a rule. The message is written for the person who typed it and never repeats the input. */
export class InvalidInput extends Error {
  override name = "InvalidInput";
}

/** Most units of one product in a cart line. */
export const MAX_LINE_QUANTITY = 99;

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const POSTAL_CODE = /^[0-9]{3} ?[0-9]{2}$/;
const EMAIL = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;
const PHONE = /^[0-9 +()-]*$/;
/** order-service accepts only Sweden in the MVP. */
const SHIPPING_COUNTRY = "SE";

// ---- request bodies sent to the storefront BFF ----

export interface AddCartItemRequest {
  productId: string;
  quantity: number;
}

export interface SetCartQuantityRequest {
  quantity: number;
}

export interface CheckoutRequest {
  /** A UUID per checkout attempt: a double click or retry cannot create two orders. */
  idempotencyKey: string;
  shippingAddress: ShippingAddress;
}

// ---- single values ----

export const isQuantity = (value: unknown): value is number =>
  Number.isInteger(value) && (value as number) >= 1 && (value as number) <= MAX_LINE_QUANTITY;

export const parseQuantity = (value: unknown): number => {
  if (!isQuantity(value)) throw new InvalidInput(`quantity must be a whole number from 1 to ${MAX_LINE_QUANTITY}`);
  return value;
};

// ---- shipping address ----

export type AddressErrors = Partial<Record<keyof ShippingAddress, string>>;

type AddressInput = Partial<Record<keyof ShippingAddress, unknown>>;

const isBlank = (value: unknown): boolean => value === undefined || value === null || (typeof value === "string" && value.trim() === "");

/** One message per invalid field; empty when the address is valid. */
export const shippingAddressErrors = (address: AddressInput): AddressErrors => {
  const errors: AddressErrors = {};

  const text = (field: keyof ShippingAddress, label: string, max: number, required = true): string | undefined => {
    const value = address[field];
    if (isBlank(value)) {
      if (required) errors[field] = `Enter your ${label}.`;
      return undefined;
    }
    if (typeof value !== "string") {
      errors[field] = `Enter your ${label}.`;
      return undefined;
    }
    if (value.trim().length > max) {
      errors[field] = `Use at most ${max} characters.`;
      return undefined;
    }
    return value.trim();
  };

  text("fullName", "full name", 120);
  text("street", "street address", 200);
  text("city", "city", 100);

  const postalCode = text("postalCode", "postal code", 6);
  if (postalCode !== undefined && !POSTAL_CODE.test(postalCode)) errors.postalCode = "Enter a postal code like 111 22.";

  const email = text("email", "email address", 254);
  if (email !== undefined && !EMAIL.test(email)) errors.email = "Enter an email address like name@example.com.";

  const phone = text("phone", "phone number", 30, false);
  if (phone !== undefined && !PHONE.test(phone)) errors.phone = "Use only digits, spaces and + ( ) -.";

  if (address.country !== SHIPPING_COUNTRY) errors.country = "We only ship to Sweden.";

  return errors;
};

/** A valid address with surrounding spaces removed and an empty phone left out. Throws on the first invalid field. */
export const parseShippingAddress = (value: unknown): ShippingAddress => {
  const address = asObject(value, "shippingAddress is required");
  const [invalid] = Object.entries(shippingAddressErrors(address));
  if (invalid) throw new InvalidInput(`shippingAddress.${invalid[0]}: ${invalid[1]}`);
  const trimmed = (field: keyof ShippingAddress) => (address[field] as string).trim();
  const result: ShippingAddress = {
    fullName: trimmed("fullName"),
    street: trimmed("street"),
    postalCode: trimmed("postalCode"),
    city: trimmed("city"),
    country: trimmed("country"),
    email: trimmed("email"),
  };
  if (!isBlank(address.phone)) result.phone = trimmed("phone");
  return result;
};

// ---- whole request bodies ----

const asObject = (value: unknown, message: string): Record<string, unknown> => {
  if (typeof value !== "object" || value === null || Array.isArray(value)) throw new InvalidInput(message);
  return value as Record<string, unknown>;
};

const BODY_REQUIRED = "The request body must be a JSON object";

export const parseAddCartItem = (body: unknown): AddCartItemRequest => {
  const { productId, quantity } = asObject(body, BODY_REQUIRED);
  if (typeof productId !== "string" || productId.trim() === "") throw new InvalidInput("productId is required");
  return { productId, quantity: parseQuantity(quantity) };
};

export const parseSetCartQuantity = (body: unknown): SetCartQuantityRequest => ({
  quantity: parseQuantity(asObject(body, BODY_REQUIRED).quantity),
});

export const parseCheckoutRequest = (body: unknown): CheckoutRequest => {
  const { idempotencyKey, shippingAddress } = asObject(body, BODY_REQUIRED);
  if (typeof idempotencyKey !== "string" || !UUID.test(idempotencyKey)) throw new InvalidInput("idempotencyKey must be a UUID");
  return { idempotencyKey, shippingAddress: parseShippingAddress(shippingAddress) };
};
