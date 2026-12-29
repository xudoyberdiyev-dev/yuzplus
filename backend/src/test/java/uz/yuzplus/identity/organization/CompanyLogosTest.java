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

    @Test
    void typicalExportedLogosPass() {
        assertThat(ok("\uFEFF<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<!-- Generator: editor -->\n"
                + "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 100 40\" width=\"100\" height=\"40\">"
                + "<defs><linearGradient id=\"g\" x1=\"0\" x2=\"1\"><stop offset=\"0\" stop-color=\"#0a7\"/>"
                + "<stop offset=\"1\" stop-color=\"#07a\" stop-opacity=\".8\"/></linearGradient>"
                + "<style>.t{font-family:Inter,sans-serif;fill:url(#g)}</style></defs>"
                + "<g transform=\"translate(2 2)\"><path d=\"M0 0h20v20H0z\" fill=\"url(#g)\"/>"
                + "<circle cx=\"30\" cy=\"10\" r=\"8\" style=\"fill: url('#g')\"/>"
                + "<text x=\"40\" y=\"16\" class=\"t\">100+</text></g></svg>")).isTrue();
        assertThat(ok("<svg xmlns=\"http://www.w3.org/2000/svg\"><image width=\"1\" height=\"1\" "
                + "href=\"data:image/png;base64,iVBORw0KGgo=\"/></svg>")).isTrue();
    }

    @Test
    void namespacePrefixedDangerousElementsAreRejected() {
        String ns = "xmlns:x=\"http://www.w3.org/2000/svg\"";
        assertThat(ok("<x:svg " + ns + "><x:script>alert(1)</x:script></x:svg>")).isFalse();
        assertThat(ok("<svg xmlns=\"http://www.w3.org/2000/svg\" " + ns + "><x:script>alert(1)</x:script></svg>")).isFalse();
        assertThat(ok("<svg xmlns=\"http://www.w3.org/2000/svg\" " + ns + "><x:foreignObject><div/></x:foreignObject></svg>"))
                .isFalse();
        assertThat(ok("<svg xmlns=\"http://www.w3.org/2000/svg\" " + ns + "><a href=\"#a\"><x:set attributeName=\"href\" to=\"x\"/></a></svg>"))
                .isFalse();
        assertThat(ok("<svg xmlns=\"http://www.w3.org/2000/svg\" " + ns + "><x:animate attributeName=\"href\" values=\"x\"/></svg>"))
                .isFalse();
        assertThat(ok("<svg xmlns=\"http://www.w3.org/2000/svg\" " + ns + "><x:animateTransform attributeName=\"x\"/></svg>"))
                .isFalse();
        assertThat(ok("<svg xmlns=\"http://www.w3.org/2000/svg\" xmlns:h=\"http://www.w3.org/1999/xhtml\"><h:iframe/></svg>"))
                .isFalse();
    }

    @Test
    void dangerousAttributesAreRejected() {
        String head = "<svg xmlns=\"http://www.w3.org/2000/svg\" xmlns:x=\"http://www.w3.org/2000/svg\" "
                + "xmlns:xlink=\"http://www.w3.org/1999/xlink\">";
        assertThat(ok(head + "<rect x:onload=\"alert(1)\"/></svg>")).isFalse();
        assertThat(ok(head + "<a xlink:href=\"java\nscript:alert(1)\"><rect/></a></svg>")).isFalse();
        assertThat(ok(head + "<a x:href=\"javascript:alert(1)\"><rect/></a></svg>")).isFalse();
        assertThat(ok(head + "<image href=\"data:image/svg+xml;base64,PHN2Zy8+\"/></svg>")).isFalse();
        assertThat(ok(head + "<image xlink:href=\"logo.png\"/></svg>")).isFalse();
        assertThat(ok(head + "<rect style=\"fill:url(evil.example/p)\"/></svg>")).isFalse();
        assertThat(ok(head + "<style>rect{fill:url(\"x.svg#a\")}</style></svg>")).isFalse();
    }

    @Test
    void doctypeEntitiesAndMalformedXmlAreRejected() {
        String svg = "<svg xmlns=\"http://www.w3.org/2000/svg\"><rect/></svg>";
        assertThat(ok("<!DOCTYPE svg PUBLIC \"-//W3C//DTD SVG 1.1//EN\" \"http://www.w3.org/Graphics/SVG/1.1/DTD/svg11.dtd\">" + svg))
                .isFalse();
        assertThat(ok("<?xml version=\"1.0\"?><!DOCTYPE svg [<!ENTITY a \"aaaa\"><!ENTITY b \"&a;&a;\">]>"
                + "<svg xmlns=\"http://www.w3.org/2000/svg\"><text>&b;</text></svg>")).isFalse();
        assertThat(ok("<?xml version=\"1.0\"?><?xml-stylesheet href=\"https://evil.example/a.css\"?>" + svg)).isFalse();
        assertThat(ok("<svg xmlns=\"http://www.w3.org/2000/svg\"><rect></svg>")).isFalse();
        assertThat(ok("<svg><rect/></svg>")).isFalse();
    }
}
