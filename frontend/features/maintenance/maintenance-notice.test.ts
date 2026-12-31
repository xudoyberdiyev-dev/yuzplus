import { describe, expect, it } from "vitest";
import { ApiError } from "@/lib/api/errors";
import { maintenanceWindow } from "./maintenance-notice";

describe("SA6-5: texnik ishlar sahifasi (kompaniya tomoni)", () => {
  it("503 maintenance.active — administrator matni va davr ApiError da", () => {
    const info = { message: "Baza yangilanadi", startsAt: "2026-11-28T21:00:00Z", endsAt: "2026-11-28T23:00:00Z" };
    const e = new ApiError(503, { code: "maintenance.active", detail: "Tizimda texnik ishlar", maintenance: info });
    expect(e.maintenance).toEqual(info);
    expect(maintenanceWindow(info)).toBe("29.11.2026 · 02:00–04:00");
  });

  it("boshqa xatoda maintenance maydoni eʼtiborga olinmaydi", () => {
    const e = new ApiError(500, { code: "error.internal", maintenance: { message: "x", startsAt: "", endsAt: "" } });
    expect(e.maintenance).toBeUndefined();
  });
});
