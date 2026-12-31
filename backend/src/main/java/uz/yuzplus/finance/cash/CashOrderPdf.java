package uz.yuzplus.finance.cash;

import java.util.HashMap;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.finance.cash.CashModels.CashOp;
import uz.yuzplus.finance.cash.CashModels.Direction;
import uz.yuzplus.finance.cash.CashModels.OpStatus;
import uz.yuzplus.shared.money.Money;
import uz.yuzplus.shared.money.MoneyWords;
import uz.yuzplus.shared.pdf.PdfDocument;
import uz.yuzplus.shared.pdf.PdfFormat;
import uz.yuzplus.shared.pdf.PdfRenderer;
import uz.yuzplus.shared.pdf.PrintSettings;
import uz.yuzplus.shared.security.Actor;

/** Kassa (bank, terminal) kirim / chiqim orderi — server PDF: summa so'z bilan, imzo joylari (frontend {@code /print/cash-op}). */
@Service
class CashOrderPdf {

    private static final Map<OpStatus, String> MARK = Map.of(
            OpStatus.PENDING, "TASDIQLANMAGAN — pul harakati hali yozilmagan",
            OpStatus.REJECTED, "RAD ETILGAN",
            OpStatus.CANCELLED, "BEKOR QILINGAN");

    private final CashOps ops;
    private final PdfRenderer pdf;
    private final JdbcClient jdbc;
    private final PrintSettings print;

    CashOrderPdf(CashOps ops, PdfRenderer pdf, JdbcClient jdbc, PrintSettings print) {
        this.ops = ops;
        this.pdf = pdf;
        this.jdbc = jdbc;
        this.print = print;
    }

    @Transactional(readOnly = true)
    PdfDocument render(Actor actor, long id) {
        CashOp o = ops.find(actor, id);
        Map<String, Object> org = jdbc.sql("SELECT legal_name, tin FROM branch WHERE id = :b").param("b", o.branchId()).query().singleRow();
        boolean incoming = o.direction() == Direction.IN;
        String prefix = switch (o.accountKind()) {
            case "CASH" -> "Kassa";
            case "BANK" -> "Bank";
            default -> "Terminal";
        };
        Money amount = Money.ofStored(o.amount());
        String words = MoneyWords.of(amount);

        Map<String, Object> vars = new HashMap<>();
        vars.put("orgName", org.get("legal_name"));
        vars.put("orgTin", org.get("tin"));
        vars.put("title", prefix + (incoming ? " kirim" : " chiqim") + " orderi");
        vars.put("number", o.number());
        vars.put("date", PdfFormat.date(o.opDate()));
        vars.put("mark", MARK.get(o.status()));
        vars.put("partyLabel", incoming ? "Kimdan qabul qilindi" : "Kimga berildi");
        vars.put("party", PdfFormat.orDash(o.party()));
        vars.put("item", o.item());
        vars.put("account", o.account());
        vars.put("amount", amount.format() + " soʻm");
        vars.put("words", Character.toUpperCase(words.charAt(0)) + words.substring(1));
        vars.put("note", o.note());
        vars.put("createdBy", o.createdBy());
        vars.put("approvedBy", o.approvedBy());
        vars.put("lastSign", incoming ? "Topshirdi" : "Oldi");
        PrintSettings.Signers signers = print.signers(o.branchId());
        vars.put("head", signers.head());
        vars.put("accountant", signers.accountant());
        vars.put("reprint", print.registerPrint("KO", o.number(), actor.employeeId()));
        return new PdfDocument(o.number(), pdf.render("cash-order", vars));
    }
}
