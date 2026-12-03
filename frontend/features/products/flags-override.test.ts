import { describe, expect, it } from "vitest";
import { parseOrderFilters } from "@/features/orders/url-state";
import { ACTIVE_MARKING_ORDERS_HREF } from "./flags-override";

describe("V1T-3 belgilar", () => {
  it("«Buyurtmalarni ochish» havolasi markirovka…hujjatlashtirish holatlarini filtrlaydi", () => {
    const q = new URLSearchParams(ACTIVE_MARKING_ORDERS_HREF.split("?")[1]);
    expect(parseOrderFilters(q, { customer: "", operator: "" }).statuses).toEqual(["MARKING", "CHECKING", "DOCUMENTING"]);
  });
});
