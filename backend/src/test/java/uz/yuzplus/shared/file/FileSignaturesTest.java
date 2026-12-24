package uz.yuzplus.shared.file;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class FileSignaturesTest {

    static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 16};
    static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10};
    static final byte[] WEBP = {'R', 'I', 'F', 'F', 0, 0, 0, 0, 'W', 'E', 'B', 'P'};

    @Test
    void imageTypeComesFromContent() {
        assertThat(FileSignatures.image(JPEG)).contains("image/jpeg");
        assertThat(FileSignatures.image(PNG)).contains("image/png");
        assertThat(FileSignatures.image(WEBP)).contains("image/webp");
        assertThat(FileSignatures.image("<html><script>".getBytes(StandardCharsets.UTF_8))).isEmpty();
        assertThat(FileSignatures.image("%PDF-1.7".getBytes(StandardCharsets.UTF_8))).isEmpty();
        assertThat(FileSignatures.image(new byte[] {1, 2, 3})).isEmpty();
        assertThat(FileSignatures.image(new byte[0])).isEmpty();
        assertThat(FileSignatures.image(null)).isEmpty();
    }

    @Test
    void matchesChecksDeclaredType() {
        assertThat(FileSignatures.matches("image/png", PNG)).isTrue();
        assertThat(FileSignatures.matches("image/jpeg", PNG)).isFalse();
        assertThat(FileSignatures.matches("application/pdf", "%PDF-1.4".getBytes(StandardCharsets.UTF_8))).isTrue();
        assertThat(FileSignatures.matches("text/html", JPEG)).isFalse();
        assertThat(FileSignatures.matches(null, JPEG)).isFalse();
    }
}
