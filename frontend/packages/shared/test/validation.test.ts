import { describe, expect, it } from "vitest";
import {
  InvalidInput,
  isQuantity,
  parseAddCartItem,
  parseCheckoutRequest,
  parseQuantity,
  parseSetCartQuantity,
  parseShippingAddress,
  shippingAddressErrors,
} from "../src/validation.ts";

const address = {
  fullName: "Anna Andersson",
  street: "Storgatan 1",
  postalCode: "111 22",
  city: "Stockholm",
  country: "SE",
  email: "anna@example.com",
};

const KEY = "0b7c6f1e-3c4d-4a5b-9e8f-1a2b3c4d5e6f";

describe("quantity", () => {
  it("accepts whole numbers from 1 to 99", () => {
    expect([1, 99].map(isQuantity)).toEqual([true, true]);
    expect([0, 100, 1.5, "2", null].map(isQuantity)).toEqual([false, false, false, false, false]);
    expect(parseQuantity(3)).toBe(3);
    expect(() => parseQuantity(0)).toThrow(new InvalidInput("quantity must be a whole number from 1 to 99"));
  });
});

describe("shipping address", () => {
  it("has no errors for a valid address", () => {
    expect(shippingAddressErrors(address)).toEqual({});
  });

  it("names every field that breaks a rule", () => {
    expect(
      shippingAddressErrors({ ...address, fullName: "  ", street: "x".repeat(201), postalCode: "11122x", email: "anna", phone: "070-abc", country: "NO" }),
    ).toEqual({
      fullName: "Enter your full name.",
      street: "Use at most 200 characters.",
      postalCode: "Enter a postal code like 111 22.",
      email: "Enter an email address like name@example.com.",
      phone: "Use only digits, spaces and + ( ) -.",
      country: "We only ship to Sweden.",
    });
    expect(shippingAddressErrors({ ...address, city: 42 }).city).toBe("Enter your city.");
  });

  it("trims fields, keeps a phone number and leaves out an empty one", () => {
    expect(parseShippingAddress({ ...address, fullName: " Anna Andersson ", phone: " 070-123 45 67 " })).toEqual({
      ...address,
      phone: "070-123 45 67",
    });
    expect(parseShippingAddress({ ...address, phone: "  " })).toEqual(address);
  });

  it("throws the first invalid field with its path", () => {
    expect(() => parseShippingAddress({ ...address, postalCode: "1" })).toThrow("shippingAddress.postalCode: Enter a postal code like 111 22.");
    expect(() => parseShippingAddress(undefined)).toThrow("shippingAddress is required");
  });
});

describe("request bodies", () => {
  it("parses a cart item and a new quantity", () => {
    expect(parseAddCartItem({ productId: "p1", quantity: 2 })).toEqual({ productId: "p1", quantity: 2 });
    expect(() => parseAddCartItem({ productId: " ", quantity: 2 })).toThrow("productId is required");
    expect(() => parseAddCartItem([])).toThrow("The request body must be a JSON object");
    expect(parseSetCartQuantity({ quantity: 5 })).toEqual({ quantity: 5 });
    expect(() => parseSetCartQuantity(null)).toThrow(InvalidInput);
  });

  it("parses a checkout request", () => {
    expect(parseCheckoutRequest({ idempotencyKey: KEY, shippingAddress: address })).toEqual({ idempotencyKey: KEY, shippingAddress: address });
    expect(() => parseCheckoutRequest({ idempotencyKey: "1", shippingAddress: address })).toThrow("idempotencyKey must be a UUID");
  });
});
