package uz.yuzplus.identity.company;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import uz.yuzplus.shared.money.Money;

/**
 * SA3-1: billing hisoblari (Spring’siz, birlik testi — {@code BillingMathTest}): hisob-faktura raqami, summa qatorlari (tarif + limitdan oshish),
 * toʻlovni ochiq hisob-fakturalarga taqsimlash rejasi (FIFO), hisob-faktura holati. Pul — faqat {@link Money} (HALF_UP), float/double yoʻq.
 */
final class BillingMath {

    /** NUMERIC(18,2) chegarasi: butun qismi 16 xonadan oshmaydi. */
    private static final BigDecimal MAX_AMOUNT = new BigDecimal("9999999999999999.99");

    private BillingMath() {}

    /** Yillik raqamning eng kattasi (HF-YYYY-999999); undan keyingisi — 409 «billing.numberExhausted». */
    static final int MAX_SEQ = 999_999;

    /** {@code HF-2026-0412}; 9999 dan keyin 5–6 xona ({@code HF-2027-10000}). */

    static String invoiceNumber(int year, int seq) {
        if (year < 2000 || year > 9999 || seq < 1 || seq > MAX_SEQ) {
            throw new IllegalArgumentException("raqam: " + year + "/" + seq);
        }
        return String.format("HF-%04d-%04d", year, seq);
    }

    /**
     * Kiritilgan summa: musbat, koʻpi bilan 2 xona tiyin (yaxlitlanmaydi — «1,005» xato), NUMERIC(18,2) ga sigʻadi.
     * Notoʻgʻri boʻlsa — boʻsh.
     */
    static Optional<Money> parseAmount(String text) {
        if (text == null) {
            return Optional.empty();
        }
        String s = text.strip().replace('\u00A0', ' ').replace(" ", "").replace(',', '.');
        if (!s.matches("[0-9]{1,16}(\\.[0-9]{1,2})?")) {
            return Optional.empty();
        }
        BigDecimal v = new BigDecimal(s);
        if (v.signum() <= 0 || v.compareTo(MAX_AMOUNT) > 0) {
            return Optional.empty();
        }
        return Optional.of(new Money(v));
    }

    enum LineKind {
        TARIFF, EXTRA_BRANCH, EXTRA_USER
    }

    record Line(LineKind kind, int qty, Money unitPrice, Money amount) {}

    /** Tarif qatori va limitdan oshish qatorlari (oshish boʻlmasa — qator yoʻq). */
    static List<Line> lines(Money price, int maxBranches, long branches, Money extraBranchPrice, int maxUsers, long users, Money extraUserPrice) {
        List<Line> out = new ArrayList<>();
        out.add(new Line(LineKind.TARIFF, 1, price, price));
        long extraBranches = Math.max(0, branches - maxBranches);
        if (extraBranches > 0) {
            out.add(new Line(LineKind.EXTRA_BRANCH, Math.toIntExact(extraBranches), extraBranchPrice, extraBranchPrice.times(extraBranches)));
        }
        long extraUsers = Math.max(0, users - maxUsers);
        if (extraUsers > 0) {
            out.add(new Line(LineKind.EXTRA_USER, Math.toIntExact(extraUsers), extraUserPrice, extraUserPrice.times(extraUsers)));
        }
        return out;
    }

    static Money total(List<Line> lines) {
        Money sum = Money.ZERO;
        for (Line l : lines) {
            sum = sum.plus(l.amount());
        }
        return sum;
    }

    /** Taqsimlash uchun: hisob-faktura yoki toʻlov va undagi qoldiq. */
    record Open(long id, Money remaining) {}

    record Allocation(long paymentId, long invoiceId, Money amount) {}

    /**
     * Toʻlovlar qoldigʻini (tartib bilan — avval eskisi) ochiq hisob-fakturalarga (tartib bilan — avval koʻrsatilgani, soʻng eng eski muddat)
     * taqsimlash. Hech bir toʻlov va hisob-faktura oʻz qoldigʻidan ortiq olmaydi.
     */
    static List<Allocation> plan(List<Open> payments, List<Open> invoices) {
        List<Allocation> out = new ArrayList<>();
        int i = 0;
        Money invoiceLeft = invoices.isEmpty() ? Money.ZERO : invoices.get(0).remaining();
        for (Open p : payments) {
            Money payLeft = p.remaining();
            while (payLeft.isPositive() && i < invoices.size()) {
                if (!invoiceLeft.isPositive()) {
                    i++;
                    if (i < invoices.size()) {
                        invoiceLeft = invoices.get(i).remaining();
                    }
                    continue;
                }
                Money take = payLeft.compareTo(invoiceLeft) <= 0 ? payLeft : invoiceLeft;
                out.add(new Allocation(p.id(), invoices.get(i).id(), take));
                payLeft = payLeft.minus(take);
                invoiceLeft = invoiceLeft.minus(take);
            }
        }
        return out;
    }

    enum Status {
        ISSUED, PARTIAL, PAID, OVERDUE, CANCELLED
    }

    /** Holat saqlanmaydi — summa, toʻlangan qism, bekor qilinganmi va muddatdan hisoblanadi. */
    static Status status(Money amount, Money paid, boolean cancelled, LocalDate due, LocalDate today) {
        if (cancelled) {
            return Status.CANCELLED;
        }
        if (paid.compareTo(amount) >= 0) {
            return Status.PAID;
        }
        if (today.isAfter(due)) {
            return Status.OVERDUE;
        }
        return paid.isPositive() ? Status.PARTIAL : Status.ISSUED;
    }
}
