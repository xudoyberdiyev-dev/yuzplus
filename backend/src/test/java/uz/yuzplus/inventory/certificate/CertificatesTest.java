package uz.yuzplus.inventory.certificate;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class CertificatesTest {

    @Test
    void typeIsDetectedByContentOnly() {
        assertThat(Certificates.detect("%PDF-1.7".getBytes(StandardCharsets.US_ASCII))).contains("application/pdf");
        assertThat(Certificates.detect(new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 1})).contains("image/jpeg");
        assertThat(Certificates.detect(new byte[] {(byte) 0x89, 'P', 'N', 'G'})).contains("image/png");
        assertThat(Certificates.detect("<html>".getBytes(StandardCharsets.US_ASCII))).isEmpty();
        assertThat(Certificates.detect("RIFF0000WEBP".getBytes(StandardCharsets.US_ASCII))).isEmpty();
        assertThat(Certificates.detect(new byte[0])).isEmpty();
        assertThat(Certificates.detect(null)).isEmpty();
    }

    @Test
    void fileNameIsCleanAndExtensionFollowsRealType() {
        assertThat(Certificates.fileName("paratsetamol-sertifikat.pdf", "application/pdf")).isEqualTo("paratsetamol-sertifikat.pdf");
        assertThat(Certificates.fileName("C:\\x\\..\\sert.exe", "image/png")).isEqualTo("sert.png");
        assertThat(Certificates.fileName("../../etc/a\r\nX: 1\".html", "image/jpeg")).isEqualTo("aX_ 1_.jpg");
        assertThat(Certificates.fileName(null, "application/pdf")).isEqualTo("sertifikat.pdf");
        assertThat(Certificates.fileName(".pdf", "application/pdf")).isEqualTo("sertifikat.pdf");
        assertThat(Certificates.fileName("a".repeat(500) + ".pdf", "application/pdf")).hasSize(200).endsWith(".pdf");
    }
}
