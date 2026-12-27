import { describe, expect, it } from "vitest";
import { mergeColumnPrefs } from "./columns-menu";

describe("mergeColumnPrefs: keyin qoʻshilgan ustunlar", () => {
  it("saqlanganda yoʻq kalit — defaultHidden boʻlsa yashirin, aks holda koʻrinadi", () => {
    const saved = [{ key: "a", visible: false }];
    expect(mergeColumnPrefs(saved, ["a", "b", "c"], ["c"])).toEqual([
      { key: "a", visible: false },
      { key: "b", visible: true },
      { key: "c", visible: false },
    ]);
  });
  it("saqlangan tanlov defaultHidden dan ustun", () => {
    expect(mergeColumnPrefs([{ key: "c", visible: true }], ["c"], ["c"])).toEqual([{ key: "c", visible: true }]);
  });
});
