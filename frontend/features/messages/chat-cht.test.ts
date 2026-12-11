import { describe, expect, it } from "vitest";
import { docNumbers, fileProblem, mentionedIds } from "./api";
import { filterPeople, mentionQuery } from "./composer";
import { tokenize } from "./rich-text";
import { formatDuration, voiceMime } from "./voice";

const person = (id: number, fullName: string) => ({ id, fullName, roleCode: null, roleName: null, branchId: null, branchName: null });

describe("CHT-2: @belgilash va hujjat raqami", () => {
  it("kursor oldidagi @soʻrovni topadi", () => {
    expect(mentionQuery("salom @Mal", 10)).toEqual({ start: 6, query: "Mal" });
    expect(mentionQuery("@", 1)).toEqual({ start: 0, query: "" });
    expect(mentionQuery("email@test", 10)).toBeNull();
    expect(mentionQuery("salom", 5)).toBeNull();
  });

  it("xodimlarni ism boʻyicha filtrlaydi (koʻpi bilan 6)", () => {
    const list = [person(1, "Malika Karimova"), person(2, "Dilnoza Aliyeva"), person(3, "Azizbek Malikov")];
    expect(filterPeople(list, "mal").map((p) => p.id)).toEqual([1, 3]);
    expect(filterPeople(list, "").length).toBe(3);
  });

  it("faqat matnda qolgan belgilashlar yuboriladi", () => {
    const chosen = [person(1, "Malika Karimova"), person(2, "Dilnoza Aliyeva")];
    expect(mentionedIds("@Malika Karimova tekshiring", chosen)).toEqual([1]);
  });

  it("hujjat raqamlarini ajratadi (takrorsiz)", () => {
    expect(docNumbers("BY-TSH-001290 va KR-TSH-000012, yana BY-TSH-001290")).toEqual(["BY-TSH-001290", "KR-TSH-000012"]);
    expect(docNumbers("BY-001 emas")).toEqual([]);
    expect(docNumbers(null)).toEqual([]);
  });

  it("matnni @belgilash va hujjat boʻlaklariga ajratadi", () => {
    const parts = tokenize("@Malika, BY-TSH-001290 ni tekshirib bering", [{ id: 7, fullName: "Malika" }]);
    expect(parts.map((p) => p.kind)).toEqual(["mention", "text", "doc", "text"]);
    expect(parts[0]).toMatchObject({ value: "@Malika", id: 7 });
    expect(parts[2].value).toBe("BY-TSH-001290");
  });
});

describe("CHT-6: ovozli xabar", () => {
  it("brauzer qoʻllaydigan formatni tanlaydi", () => {
    expect(voiceMime((t) => t === "audio/mp4")).toBe("audio/mp4");
    expect(voiceMime((t) => t.startsWith("audio/webm"))).toBe("audio/webm;codecs=opus");
    expect(voiceMime(() => false)).toBeNull();
  });

  it("davomiylik va 5 MB chegarasi", () => {
    expect(formatDuration(125_000)).toBe("2:05");
    expect(fileProblem({ size: 5 * 1024 * 1024 + 1, type: "audio/webm" })).toBe("size");
    expect(fileProblem({ size: 5 * 1024 * 1024 + 1, type: "image/png" })).toBeNull();
  });
});
