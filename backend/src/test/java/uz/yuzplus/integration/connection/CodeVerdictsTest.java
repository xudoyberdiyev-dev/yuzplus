package uz.yuzplus.integration.connection;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import uz.yuzplus.integration.connection.AslBelgisiClient.CodeInfo;
import uz.yuzplus.integration.connection.CodeVerdicts.Issue;

/** INT-1: kod xulosasi — har tasnif va «noaniq javob = tekshirib boʻlmadi» (hech qachon «toʻgʻri» emas). */
class CodeVerdictsTest {

    private static final String TIN = "301234567";
    private static final Set<String> GTINS = Set.of("04601234567893");

    private static Optional<CodeInfo> info(Boolean found, String status, String owner, String gtin) {
        return Optional.of(new CodeInfo("c", Optional.ofNullable(found), Optional.ofNullable(status), Optional.ofNullable(owner),
                Optional.ofNullable(gtin)));
    }

    private static Issue unit(Optional<CodeInfo> i) {
        return CodeVerdicts.classify(i, TIN, GTINS, false, false);
    }

    @Test
    void definiteAnswers() {
        assertThat(unit(info(null, "INTRODUCED", TIN, "04601234567893"))).isEqualTo(Issue.OK);
        assertThat(unit(info(true, "IN_CIRCULATION", "301 234 567", "4601234567893"))).isEqualTo(Issue.OK); // EAN-13 → GTIN-14
        assertThat(unit(info(false, null, null, null))).isEqualTo(Issue.NOT_FOUND);
        assertThat(unit(info(null, "INTRODUCED", "309999999", "04601234567893"))).isEqualTo(Issue.FOREIGN_OWNER);
        assertThat(unit(info(null, "RETIRED", TIN, "04601234567893"))).isEqualTo(Issue.BAD_STATUS);
        assertThat(unit(info(null, "APPLIED", TIN, "04601234567893"))).isEqualTo(Issue.BAD_STATUS);
        assertThat(unit(info(null, "INTRODUCED", TIN, "04601234567894"))).isEqualTo(Issue.GTIN_MISMATCH);
        assertThat(CodeVerdicts.classify(info(null, "INTRODUCED", TIN, "04601234567893"), TIN, GTINS, false, true)).isEqualTo(Issue.DUPLICATE);
    }

    @Test
    void ambiguousIsNeverOk() {
        assertThat(unit(Optional.empty())).isEqualTo(Issue.UNVERIFIED); // javobda yoʻq
        assertThat(unit(info(null, "SOMETHING_NEW", TIN, "04601234567893"))).isEqualTo(Issue.UNVERIFIED); // notanish holat
        assertThat(unit(info(null, null, TIN, "04601234567893"))).isEqualTo(Issue.UNVERIFIED); // holat yoʻq
        assertThat(unit(info(null, "INTRODUCED", null, "04601234567893"))).isEqualTo(Issue.UNVERIFIED); // egasi yoʻq
        assertThat(unit(info(null, "INTRODUCED", TIN, null))).isEqualTo(Issue.UNVERIFIED); // GTIN yoʻq
        assertThat(unit(info(true, null, null, null))).isEqualTo(Issue.UNVERIFIED); // faqat «topildi»
        assertThat(CodeVerdicts.classify(info(null, "INTRODUCED", TIN, "04601234567893"), "", GTINS, false, false))
                .isEqualTo(Issue.UNVERIFIED); // filial STIR’i yoʻq
        assertThat(CodeVerdicts.classify(info(null, "INTRODUCED", TIN, "04601234567893"), TIN, Set.of(), false, false))
                .isEqualTo(Issue.UNVERIFIED); // kartada GTIN yoʻq
    }

    @Test
    void aggregateSkipsGtin() {
        assertThat(CodeVerdicts.classify(info(null, "INTRODUCED", TIN, null), TIN, Set.of(), true, false)).isEqualTo(Issue.OK);
        assertThat(CodeVerdicts.classify(info(null, "INTRODUCED", "309999999", null), TIN, Set.of(), true, false)).isEqualTo(Issue.FOREIGN_OWNER);
    }

    @Test
    void onlyDefiniteIssuesAreProblems() {
        assertThat(Issue.UNVERIFIED.problem()).isFalse();
        assertThat(Issue.OK.problem()).isFalse();
        assertThat(Issue.NOT_FOUND.problem()).isTrue();
        assertThat(Issue.DUPLICATE.problem()).isTrue();
    }

    @Test
    void externalStatusIsSanitized() {
        assertThat(CodeVerdicts.safeStatus("RETIRED<script>")).isEqualTo("RETIRED");
        assertThat(CodeVerdicts.safeStatus("A".repeat(80))).hasSize(40);
    }

    @Test
    void cardWithoutBarcodeFallsBackToGtinInsideCode() {
        // kartada shtrix-kod yoʻq → kod ichidagi GTIN bilan solishtiriladi
        Set<String> expected = CodeVerdicts.expectedGtins(Set.of(), "04601234567893");
        assertThat(expected).containsExactly("04601234567893");
        assertThat(CodeVerdicts.classify(info(null, "INTRODUCED", TIN, "04601234567893"), TIN, expected, false, false)).isEqualTo(Issue.OK);
        assertThat(CodeVerdicts.classify(info(null, "INTRODUCED", TIN, "04601234567894"), TIN, expected, false, false))
                .isEqualTo(Issue.GTIN_MISMATCH);
        // karta ustun; ikkalasi ham boʻlmasa — boʻsh
        assertThat(CodeVerdicts.expectedGtins(GTINS, "04601234567894")).isEqualTo(GTINS);
        assertThat(CodeVerdicts.expectedGtins(Set.of(), null)).isEmpty();
    }
}
