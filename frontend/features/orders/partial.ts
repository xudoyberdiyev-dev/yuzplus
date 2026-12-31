import { parseQuantity } from "@/lib/format";

/** Qaytgan qism: har sotuv qatori uchun miqdor; QM asl sotuv narxida yoziladi, naqd — qolgan summagacha. */
export function partialTotals(
  lines: { id: number; qty: number; price: string; productId?: number }[],
  back: Record<number, string>,
  total: string,
  scaleOf: (productId: number) => number = () => 0,
) {
  let returned = 0n;
  let units = 0;
  let sold = 0;
  let invalid = false;
  for (const l of lines) {
    const raw = back[l.id] ?? "";
    // KS5-4: kasr birlikda «1,25» — butun kichik birlikka (× 10^scale); summa qator boʻyicha HALF_UP (server bilan bir xil)
    const sc = l.productId === undefined ? 0 : scaleOf(l.productId);
    const q = raw === "" ? 0 : parseQuantity(raw, sc);
    sold += l.qty;
    if (q === null || q < 0 || q > l.qty) {
      invalid = true;
      continue;
    }
    units += q;
    const raw2 = BigInt(l.price.replace(".", "")) * BigInt(q);
    const div = 10n ** BigInt(sc);
    returned += sc === 0 ? raw2 : (raw2 * 2n + div) / (2n * div);
  }
  const net = BigInt(total.replace(".", "")) - returned;
  const fmt = (v: bigint) => {
    const neg = v < 0n;
    const a = (neg ? -v : v).toString().padStart(3, "0");
    return `${neg ? "-" : ""}${a.slice(0, -2)}.${a.slice(-2)}`;
  };
  return { returned: fmt(returned), net: fmt(net), units, invalid, all: units === sold && sold > 0 };
}
