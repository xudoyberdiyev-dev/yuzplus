package uz.yuzplus.pricing.reference;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class ReferenceSheetReaderTest {

    @Test
    void csvQuotePrefixAddedOnExportIsStripped() {
        byte[] csv = "\uFEFFNomi;Narx\r\n'=Paracetamol;'+12500\r\n'abc;100\r\n".getBytes(StandardCharsets.UTF_8);
        var rows = ReferenceSheetReader.read("r.csv", csv.length, new ByteArrayInputStream(csv)).sheets().getFirst().rows();
        assertThat(rows.get(1)).containsExactly("=Paracetamol", "+12500");
        assertThat(rows.get(2)).containsExactly("'abc", "100");
    }
}
