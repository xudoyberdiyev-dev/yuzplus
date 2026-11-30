import { describe, expect, it } from "vitest";
import nextConfig from "../next.config";
import { metadata } from "./layout";
import robots from "./robots";

describe("EQ6 — dastur Google’da indekslanmaydi", () => {
  it("robots.txt hamma sahifani yopadi", () => {
    expect(robots()).toEqual({ rules: { userAgent: "*", disallow: "/" } });
  });
  it("sahifa metamaʼlumoti: noindex, nofollow", () => {
    expect(metadata.robots).toMatchObject({ index: false, follow: false });
  });
  it("har javobda X-Robots-Tag: noindex", async () => {
    const rules = (await nextConfig.headers?.()) ?? [];
    const all = rules.find((r) => r.source === "/:path*");
    expect(all?.headers).toContainEqual({ key: "X-Robots-Tag", value: "noindex, nofollow" });
  });
});
