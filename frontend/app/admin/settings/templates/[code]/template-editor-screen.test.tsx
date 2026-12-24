import { screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import type { ReactNode } from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { renderIntl as render } from "@/test/render";
import type { MessageTemplateDetail, MessageTemplateList } from "@/features/platform/messages";
import { TemplateEditorScreen } from "./template-editor-screen";

const state: { permissions: string[] } = { permissions: ["settings.manage"] };
const saves: unknown[] = [];
const resets: unknown[] = [];
const tests: unknown[] = [];

vi.mock("@/components/ui/toast", () => ({ toast: vi.fn() }));
vi.mock("next/navigation", () => ({ useRouter: () => ({ replace: vi.fn(), push: vi.fn() }) }));
vi.mock("@/features/platform/platform-shell", () => ({ PlatformPage: ({ children }: { children: ReactNode }) => <div>{children}</div> }));
vi.mock("@/features/platform/api", async (orig) => {
  const real = await orig<typeof import("@/features/platform/api")>();
  return {
    ...real,
    usePlatformMe: () => ({ isSuccess: true, isError: false, data: { login: "egasi", permissions: state.permissions } }),
  };
});

const SMS = "{kompaniya_nomi}: qarz {summa} soʻm. {toxtatish_sanasi} kuni ERP toʻxtatiladi. Hoziroq toʻlang: {tolov_havolasi}.";
const detail: MessageTemplateDetail = {
  code: "SUSPEND_WARNING",
  group: "BILLING",
  version: 1,
  variables: ["kompaniya_nomi", "summa", "toxtatish_sanasi", "tolov_havolasi"],
  payment: true,
  buttonHosts: ["100plus.uz", "*.100plus.uz"],
  buttonVariables: ["tolov_havolasi"],
  sample: {
    kompaniya_nomi: "Shifo-Nur Farm Distribyutsiya",
    summa: "1\u00a0200\u00a0000,00",
    toxtatish_sanasi: "27.11.2026",
    tolov_havolasi: "100plus.uz/pay/0412",
  },
  texts: [
    {
      channel: "SMS",
      enabled: true,
      custom: false,
      bodyLatn: SMS,
      bodyCyrl: "авто",
      bodyRu: "{summa} сум",
      subjectCyrlAuto: true,
      bodyCyrlAuto: true,
    },
    {
      channel: "TELEGRAM",
      enabled: true,
      custom: false,
      bodyLatn: "{summa}",
      bodyCyrl: "{summa}",
      bodyRu: "{summa}",
      subjectCyrlAuto: true,
      bodyCyrlAuto: true,
    },
  ],
};
const list: MessageTemplateList = {
  autoSend: false,
  channelStates: [
    { channel: "EMAIL", state: "NOT_CONFIGURED" },
    { channel: "SMS", state: "NOT_CONNECTED" },
    { channel: "TELEGRAM", state: "READY" },
  ],
  templates: [],
};

vi.mock("@/features/platform/messages", async (orig) => {
  const real = await orig<typeof import("@/features/platform/messages")>();
  return {
    ...real,
    useMessageTemplate: () => ({ isError: false, data: detail, refetch: vi.fn() }),
    useMessageTemplates: () => ({ isError: false, data: list, refetch: vi.fn() }),
    useSaveMessageTemplate: () => ({ mutate: (v: unknown) => saves.push(v), isPending: false }),
    useResetMessageTemplate: () => ({ mutate: (v: unknown) => resets.push(v), isPending: false }),
    useSendTestMessage: () => ({ mutate: (v: unknown) => tests.push(v), isPending: false }),
    useMessageLog: () => ({ isError: false, data: [], refetch: vi.fn() }),
  };
});

describe("SA4 shablon tahriri", () => {
  beforeEach(() => {
    state.permissions = ["settings.manage"];
    saves.length = 0;
    resets.length = 0;
    tests.length = 0;
  });

  it("sinov xabari — joriy kanal va til bilan; saqlanmagan oʻzgarish boʻlsa oʻchiq; «Yuborishlar» boʻsh holati", async () => {
    const user = userEvent.setup();
    render(<TemplateEditorScreen code="SUSPEND_WARNING" />);
    expect(screen.getByRole("heading", { name: "Yuborishlar" })).toBeInTheDocument();
    expect(screen.getByText("Hali yuborish yoʻq")).toBeInTheDocument();
    expect(screen.getByText(/Avtomatik yuborish oʻchiq/)).toBeInTheDocument();
    await user.click(screen.getByRole("tab", { name: "Ruscha" }));
    await user.click(screen.getByRole("button", { name: "Sinov xabarini yuborish" }));
    expect(tests).toEqual([{ channel: "SMS", lang: "ru" }]);
    await user.type(screen.getByRole("textbox", { name: "Matn" }), " ");
    expect(screen.getByRole("button", { name: "Sinov xabarini yuborish" })).toBeDisabled();
    expect(screen.getByText(/Avval shablonni saqlang/)).toBeInTheDocument();
  });

  it("namuna, SMS hisobi va «provayder ulanmagan»", () => {
    render(<TemplateEditorScreen code="SUSPEND_WARNING" />);
    expect(screen.getByRole("heading", { name: "Avtomatik toʻxtatishdan oldin" })).toBeInTheDocument();
    expect(screen.getByTestId("template-preview")).toHaveTextContent("Shifo-Nur Farm Distribyutsiya: qarz 1 200 000,00 soʻm.");
    expect(screen.getByText("126 belgi · 2 ta SMS")).toBeInTheDocument();
    expect(screen.getByText(/SMS provayderi ulanmagan/)).toBeInTheDocument();
    // oʻzgarish yoʻq — saqlash oʻchiq
    expect(screen.getByRole("button", { name: "Shablonni saqlash" })).toBeDisabled();
  });

  it("notoʻgʻri oʻzgaruvchi — maydon xatosi va saqlash oʻchiq; toʻgʻrisi saqlanadi", async () => {
    const user = userEvent.setup();
    render(<TemplateEditorScreen code="SUSPEND_WARNING" />);
    const box = screen.getByRole("textbox", { name: "Matn" });
    await user.clear(box);
    await user.type(box, "qarz {{sumaa}");
    expect(screen.getByText("{sumaa} degan oʻzgaruvchi yoʻq. Roʻyxatdan tanlang.")).toBeInTheDocument();
    expect(screen.getByText("Toʻlov havolasi yoʻq — mijoz qayerda toʻlashini bilmaydi.")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Shablonni saqlash" })).toBeDisabled();

    await user.clear(box);
    await user.type(box, "qarz ");
    await user.click(screen.getByRole("button", { name: "{summa}" }));
    expect(box).toHaveValue("qarz {summa}");
    await user.click(screen.getByRole("button", { name: "Shablonni saqlash" }));
    expect(saves).toHaveLength(1);
    expect(saves[0]).toMatchObject({ version: 1, texts: [{ channel: "SMS", bodyLatn: "qarz {summa}" }, { channel: "TELEGRAM" }] });
  });

  it("standartga qaytarish — tasdiqlash oynasi bilan", async () => {
    const user = userEvent.setup();
    render(<TemplateEditorScreen code="SUSPEND_WARNING" />);
    await user.click(screen.getByRole("button", { name: "Standartga qaytarish" }));
    expect(screen.getByText(/barcha kanal va tillardagi matnlari standart holatga qaytadi/)).toBeInTheDocument();
    const buttons = screen.getAllByRole("button", { name: "Standartga qaytarish" });
    await user.click(buttons[buttons.length - 1]!);
    expect(resets).toEqual([1]);
  });

  it("koʻrinish namunasida kanal holati — ikonka va soʻz", async () => {
    const user = userEvent.setup();
    render(<TemplateEditorScreen code="SUSPEND_WARNING" />);
    const preview = screen.getByRole("complementary");
    expect(preview).toHaveTextContent("SMS · yoqilgan");
    await user.click(screen.getByRole("switch", { name: /Bu kanal yoqilgan/ }));
    expect(preview).toHaveTextContent("SMS · oʻchirilgan");
  });

  it("kanal yorligʻida holat ikonkasi; kalit ostida takror satr yoʻq; til yorligʻida qisqa nom", async () => {
    const user = userEvent.setup();
    render(<TemplateEditorScreen code="SUSPEND_WARNING" />);
    const smsTab = screen.getByRole("tab", { name: /SMS/ });
    expect(smsTab).toHaveTextContent("SMS · yoqilgan");
    expect(screen.getByRole("switch", { name: /Bu kanal yoqilgan/ }).closest("label")).not.toHaveTextContent("SMS · yoqilgan");
    await user.click(screen.getByRole("switch", { name: /Bu kanal yoqilgan/ }));
    expect(smsTab).toHaveTextContent("SMS · oʻchirilgan");
    expect(screen.getByRole("tab", { name: "Ruscha" })).toHaveTextContent("Rus");
  });

  it("«Namuna» paneli ochiq holati boshqa shablonga oʻtganda saqlanadi", async () => {
    window.localStorage.clear();
    const user = userEvent.setup();
    const first = render(<TemplateEditorScreen code="SUSPEND_WARNING" />);
    const toggle = screen.getByRole("button", { name: "Namuna" });
    expect(toggle).toHaveAttribute("aria-expanded", "false");
    expect(screen.getByRole("complementary")).toHaveClass("hidden");
    await user.click(toggle);
    expect(toggle).toHaveAttribute("aria-expanded", "true");
    expect(screen.getByRole("complementary")).not.toHaveClass("hidden");
    first.unmount();
    render(<TemplateEditorScreen code="SUSPEND_WARNING" />);
    expect(screen.getByRole("button", { name: "Namuna" })).toHaveAttribute("aria-expanded", "true");
    await user.click(screen.getByRole("button", { name: "Namunani yopish" }));
    expect(screen.getByRole("button", { name: "Namuna" })).toHaveAttribute("aria-expanded", "false");
    expect(window.localStorage.getItem("yuzplus.platform.templatePreview")).toBeNull();
  });

  it("Telegram tugmasi: toʻliq boʻlmasa xato, havola tekshiriladi, namunada tugma, saqlashda yuboriladi", async () => {
    const user = userEvent.setup();
    render(<TemplateEditorScreen code="SUSPEND_WARNING" />);
    await user.click(screen.getByRole("tab", { name: /Telegram/ }));
    const text = screen.getByRole("textbox", { name: /Tugma matni/ });
    await user.type(text, "Toʻlash");
    expect(screen.getAllByText(/Tugma uchun matn/).length).toBeGreaterThan(0);
    expect(screen.getByRole("button", { name: "Shablonni saqlash" })).toBeDisabled();
    const url = screen.getByRole("textbox", { name: /Tugma havolasi/ });
    await user.type(url, "100plus.uz");
    expect(screen.getByText(/Havola https:\/\/100plus\.uz manziliga yoki/)).toBeInTheDocument();
    // ruxsat etilmagan xost va oʻzgaruvchidan keyin xostni davom ettirish — xato
    for (const bad of ["https://boshqa.uz/pay", "{{tolov_havolasi}.boshqa.uz"]) {
      await user.clear(url);
      await user.type(url, bad);
      expect(screen.getByText(/Havola https:\/\/100plus\.uz manziliga yoki/)).toBeInTheDocument();
    }
    await user.clear(url);
    await user.type(url, "{{tolov_havolasi}");
    expect(screen.getByTestId("template-preview-button")).toHaveTextContent("Toʻlash");
    expect(screen.getByTestId("template-preview-url")).toHaveTextContent("https://100plus.uz/pay/0412");
    await user.click(screen.getByRole("tab", { name: "Ruscha" }));
    await user.type(screen.getByRole("textbox", { name: /Tugma matni/ }), "Оплатить");
    expect(screen.getByTestId("template-preview-button")).toHaveTextContent("Оплатить");
    await user.click(screen.getByRole("button", { name: "Shablonni saqlash" }));
    expect(saves[0]).toMatchObject({
      texts: [
        { channel: "SMS", button: undefined },
        { channel: "TELEGRAM", button: { textLatn: "Toʻlash", textRu: "Оплатить", url: "{tolov_havolasi}" } },
      ],
    });
  });

  it("ruxsatsiz — «ruxsat yoʻq» holati", () => {
    state.permissions = ["companies.view"];
    render(<TemplateEditorScreen code="SUSPEND_WARNING" />);
    expect(screen.queryByRole("textbox", { name: "Matn" })).not.toBeInTheDocument();
  });
});
