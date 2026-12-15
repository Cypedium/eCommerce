import { mount } from "@vue/test-utils";
import { describe, expect, it } from "vitest";
import StatusBadge from "../src/components/StatusBadge.vue";

describe("StatusBadge", () => {
  it("shows the label and tone for a status", () => {
    const wrapper = mount(StatusBadge, { props: { status: "PAYMENT_FAILED" } });
    expect(wrapper.text()).toBe("Payment failed");
    expect(wrapper.classes()).toContain("tone-danger");
  });
});
