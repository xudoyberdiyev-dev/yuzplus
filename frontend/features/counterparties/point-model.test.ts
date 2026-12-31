import { describe, expect, it } from "vitest";
import { mapHref, parseCoords } from "./point-model";

describe("HT-1 koordinata", () => {
  it("xaritadan nusxa: vergul yoki boʻsh joy bilan", () => {
    expect(parseCoords("39.654200, 66.959700")).toEqual({ lat: "39.654200", lng: "66.959700" });
    expect(parseCoords(" 41.31 69.24 ")).toEqual({ lat: "41.31", lng: "69.24" });
    expect(parseCoords("41.31;69.24")).toEqual({ lat: "41.31", lng: "69.24" });
  });

  it("notoʻgʻri yoki chegaradan tashqari — null", () => {
    expect(parseCoords("")).toBeNull();
    expect(parseCoords("Samarqand")).toBeNull();
    expect(parseCoords("91, 66")).toBeNull();
    expect(parseCoords("39.6, 181")).toBeNull();
  });

  it("xarita havolasi", () => {
    expect(mapHref("39.6542", "66.9597")).toContain("mlat=39.6542&mlon=66.9597");
  });
});
