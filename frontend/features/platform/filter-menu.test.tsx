import { screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { useState } from "react";
import { describe, expect, it, vi } from "vitest";
import { renderIntl as render } from "@/test/render";
import { AddFilterMenu, AppliedFilters, FilterMenu, FilterSearch, panelShift } from "./filter-menu";

const OPTIONS = [
  { value: "BANK", label: "Bank oʻtkazmasi" },
  { value: "CASH", label: "Naqd" },
];

function Harness({ multiple = false, onChange }: { multiple?: boolean; onChange: (v: string[]) => void }) {
  const [value, setValue] = useState<string[]>([]);
  return (
    <FilterMenu
      label="Usul"
      multiple={multiple}
      options={OPTIONS}
      value={value}
      onChange={(v) => {
        setValue(v);
        onChange(v);
      }}
    />
  );
}

describe("SA-KARKAS 3: filtr chiplari", () => {
  it("bitta tanlov: tanlash bilan yopiladi, qayta bosilsa — filtr olinadi", async () => {
    const onChange = vi.fn();
    render(<Harness onChange={onChange} />);
    const chip = screen.getByRole("button", { name: "Usul" });
    await userEvent.click(chip);
    await userEvent.click(screen.getByRole("radio", { name: "Naqd" }));
    expect(onChange).toHaveBeenLastCalledWith(["CASH"]);
    expect(screen.queryByRole("dialog")).not.toBeInTheDocument();
    expect(chip).toHaveFocus();
    await userEvent.click(chip);
    expect(screen.getByRole("radio", { name: "Naqd" })).toHaveAttribute("aria-checked", "true");
    await userEvent.click(screen.getByRole("radio", { name: "Naqd" }));
    expect(onChange).toHaveBeenLastCalledWith([]);
  });

  it("koʻp tanlov: oyna ochiq qoladi; Esc yopadi va fokus chipga qaytadi", async () => {
    const onChange = vi.fn();
    render(<Harness multiple onChange={onChange} />);
    const chip = screen.getByRole("button", { name: "Usul" });
    await userEvent.click(chip);
    await userEvent.click(screen.getByRole("checkbox", { name: "Naqd" }));
    await userEvent.click(screen.getByRole("checkbox", { name: "Bank oʻtkazmasi" }));
    expect(onChange).toHaveBeenLastCalledWith(["CASH", "BANK"]);
    await userEvent.keyboard("{ArrowDown}");
    expect(screen.getByRole("checkbox", { name: "Naqd" })).toHaveFocus();
    await userEvent.keyboard("{Escape}");
    expect(screen.queryByRole("dialog")).not.toBeInTheDocument();
    expect(chip).toHaveFocus();
  });

  it("«Filtr qoʻshish»: avval filtr, keyin qiymat; orqaga qaytish", async () => {
    const onChange = vi.fn();
    render(<AddFilterMenu label="Filtr qoʻshish" groups={[{ key: "m", label: "Usul", options: OPTIONS, value: null, onChange }]} />);
    await userEvent.click(screen.getByRole("button", { name: "Filtr qoʻshish" }));
    await userEvent.click(screen.getByRole("button", { name: "Usul" }));
    await userEvent.click(screen.getByRole("button", { name: "Filtrlar roʻyxatiga qaytish" }));
    await userEvent.click(screen.getByRole("button", { name: "Usul" }));
    await userEvent.click(screen.getByRole("radio", { name: "Naqd" }));
    expect(onChange).toHaveBeenCalledWith("CASH");
  });

  it("tanlangan filtrlar: × bittasini, «Filtrlarni tozalash» hammasini oladi (bittadan koʻp boʻlsa)", async () => {
    const clearA = vi.fn();
    const clearAll = vi.fn();
    const a = { key: "a", label: "Usul", value: "Naqd", onClear: clearA };
    const { rerender } = render(<AppliedFilters items={[a]} onClearAll={clearAll} />);
    expect(screen.queryByRole("button", { name: "Filtrlarni tozalash" })).not.toBeInTheDocument();
    await userEvent.click(screen.getByRole("button", { name: "Usul filtrini olib tashlash" }));
    expect(clearA).toHaveBeenCalledOnce();
    rerender(<AppliedFilters items={[a, { ...a, key: "b", label: "Holat" }]} onClearAll={clearAll} />);
    await userEvent.click(within(screen.getByTestId("applied-filters")).getByRole("button", { name: "Filtrlarni tozalash" }));
    expect(clearAll).toHaveBeenCalledOnce();
    rerender(<AppliedFilters items={[]} onClearAll={clearAll} />);
    expect(screen.queryByTestId("applied-filters")).not.toBeInTheDocument();
  });

  it("ochilganda fokus oyna ichida; Tab bilan chiqilsa — yopiladi; «/» ochiq oynada qidiruvga oʻtmaydi", async () => {
    render(
      <>
        <FilterSearch label="Qidiruv" placeholder="Nomi" value="" onChange={vi.fn()} />
        <Harness multiple onChange={vi.fn()} />
        <button type="button">Keyingi</button>
      </>,
    );
    await userEvent.click(screen.getByRole("button", { name: "Usul" }));
    expect(screen.getByRole("checkbox", { name: "Bank oʻtkazmasi" })).toHaveFocus();
    await userEvent.keyboard("/");
    expect(screen.getByRole("searchbox", { name: "Qidiruv" })).not.toHaveFocus();
    await userEvent.tab();
    expect(screen.getByRole("checkbox", { name: "Naqd" })).toHaveFocus();
    await userEvent.tab();
    expect(screen.getByRole("button", { name: "Keyingi" })).toHaveFocus();
    expect(screen.queryByRole("dialog")).not.toBeInTheDocument();
    await userEvent.keyboard("/");
    expect(screen.getByRole("searchbox", { name: "Qidiruv" })).toHaveFocus();
  });

  it("oyna 360 px ekrandan chiqmaydi", () => {
    expect(panelShift(16, 360)).toBe(0);
    expect(panelShift(200, 360)).toBe(-152); // 200 − 152 + 300 = 348 = 360 − 12
    expect(panelShift(600, 1440)).toBe(0);
    expect(panelShift(100, 300)).toBe(-88); // tor ekran: chap chet 12 px
  });
});
