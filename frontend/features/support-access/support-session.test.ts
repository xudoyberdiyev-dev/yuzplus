import { describe, expect, it } from "vitest";
import { bannerTone, minutesLeft, navPermissions, supportSessionUrl, tokenFromHash } from "./support-session";
import { navigationFor } from "@/components/shell/nav";

describe("support session helpers", () => {
  const now = Date.parse("2026-12-27T10:00:00Z");

  it("rounds minutes up and never goes negative", () => {
    expect(minutesLeft("2026-12-27T10:59:01Z", now)).toBe(60);
    expect(minutesLeft("2026-12-27T10:00:30Z", now)).toBe(1);
    expect(minutesLeft("2026-12-27T09:59:00Z", now)).toBe(0);
    expect(minutesLeft("notoʻgʻri", now)).toBe(0);
  });

  it("switches to danger in the last five minutes", () => {
    expect(bannerTone(59)).toBe("warning");
    expect(bannerTone(6)).toBe("warning");
    expect(bannerTone(5)).toBe("danger");
    expect(bannerTone(0)).toBe("danger");
  });

  it("reads only a well-formed token from the fragment", () => {
    const token = "abcdefghijklmnopqrstuvwxyzABCDEFGH_-0123";
    expect(tokenFromHash(`#t=${token}`)).toBe(token);
    expect(tokenFromHash(`t=${token}`)).toBe(token);
    expect(tokenFromHash("#t=short")).toBeNull();
    expect(tokenFromHash("#t=<script>alert(1)</script>aaaaaaaaaaaa")).toBeNull();
    expect(tokenFromHash("")).toBeNull();
  });

  it("puts the token into the fragment", () => {
    expect(supportSessionUrl("https://app.example", "tok")).toBe("https://app.example/support-session#t=tok");
  });

  it("hides private messages from the menu during a support session", () => {
    const perms = ["messages.use", "orders.view"];
    expect(navPermissions(perms, false)).toBe(perms);
    expect(navPermissions(perms, true)).toEqual(["orders.view"]);
    expect(navPermissions(undefined, true)).toBeUndefined();
    const keys = (p: string[] | undefined) => navigationFor(p, "", true).flatMap((g) => g.items.map((i) => i.key));
    expect(keys(navPermissions(perms, false))).toContain("messages");
    expect(keys(navPermissions(perms, true))).not.toContain("messages");
  });
});
