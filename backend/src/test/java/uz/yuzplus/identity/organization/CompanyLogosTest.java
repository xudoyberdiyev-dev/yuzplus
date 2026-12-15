package uz.yuzplus.identity.organization;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/** XV-14: logotip SVG tekshiruvi — oddiy logolar oʻtadi, xavfli tuzilmalar rad etiladi. */
class CompanyLogosTest {

    private static boolean ok(String svg) {
        return CompanyLogos.detect(svg.getBytes(StandardCharsets.UTF_8)).isPresent();
    }

    @Test
    void plainLogosPass() {
        assertThat(ok("<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 8 8\"><rect width=\"8\" height=\"8\"/></svg>")).isTrue();
        assertThat(ok("<?xml version=\"1.0\"?><svg xmlns=\"http://www.w3.org/2000/svg\" xmlns:xlink=\"http://www.w3.org/1999/xlink\">"
                + "<defs><path id=\"a\" d=\"M0 0h8v8z\"/></defs><use xlink:href=\"#a\"/></svg>")).isTrue();
    }

    @Test
    void unsafeSvgIsRejected() {
        String head = "<svg xmlns=\"http://www.w3.org/2000/svg\">";
        assertThat(ok(head + "<script>alert(1)</script></svg>")).isFalse();
        assertThat(ok("<?xml version=\"1.0\"?><!DOCTYPE svg [<!ENTITY x SYSTEM \"file:///etc/passwd\">]>" + head + "&x;</svg>")).isFalse();
        assertThat(ok(head + "<a href=\"jav&#97;script:alert(1)\"><rect/></a></svg>")).isFalse();
        assertThat(ok(head + "<image href=\"https://evil.example/x.png\"/></svg>")).isFalse();
        assertThat(ok(head + "<set attributeName=\"href\" to=\"x\"/></svg>")).isFalse();
        assertThat(ok(head + "<style>@import 'https://evil.example/a.css';</style></svg>")).isFalse();
        assertThat(ok(head + "<rect style=\"fill:url( 'https://evil.example/p')\"/></svg>")).isFalse();
    }
}
