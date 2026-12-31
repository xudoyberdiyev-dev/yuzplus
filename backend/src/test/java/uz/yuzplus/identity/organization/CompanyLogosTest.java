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
        assertThat(ok("<!DOCTYPE svg PUBLIC \"-//W3C//DTD SVG 1.1//EN\" \"http://www.w3.org/Graphics/SVG/1.1/DTD/svg11.dtd\" ["
                + "<!ATTLIST svg onload CDATA \"alert(1)\">]>" + svg)).isFalse();
        assertThat(ok("<!DOCTYPE svg PUBLIC \"-//W3C//DTD SVG 1.1//EN\" \"x.dtd\"[]>" + svg)).isFalse();
        assertThat(ok("<!DOCTYPE svg SYSTEM \"http://www.w3.org/Graphics/SVG/1.1/DTD/svg11.dtd\">" + svg)).isFalse();
        assertThat(ok("<!DOCTYPE html PUBLIC \"-//W3C//DTD SVG 1.1//EN\" \"svg11.dtd\">" + svg)).isFalse();
        assertThat(ok("<!-- a --><!DOCTYPE svg><!DOCTYPE svg>" + svg)).isFalse();
        assertThat(ok("<?xml version=\"1.0\"?><!DOCTYPE svg [<!ENTITY a \"aaaa\"><!ENTITY b \"&a;&a;\">]>"
                + "<svg xmlns=\"http://www.w3.org/2000/svg\"><text>&b;</text></svg>")).isFalse();
        assertThat(ok("<?xml version=\"1.0\"?><?xml-stylesheet href=\"https://evil.example/a.css\"?>" + svg)).isFalse();
        assertThat(ok("<svg xmlns=\"http://www.w3.org/2000/svg\"><rect></svg>")).isFalse();
        assertThat(ok("<svg><rect/></svg>")).isFalse();
    }

    @Test
    void publicSvgDoctypeFromEditorsPasses() {
        String svg = "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 8 8\"><rect width=\"8\" height=\"8\"/></svg>";
        String pub = "<!DOCTYPE svg PUBLIC \"-//W3C//DTD SVG 1.1//EN\" \"http://www.w3.org/Graphics/SVG/1.1/DTD/svg11.dtd\">";
        assertThat(ok(pub + svg)).isTrue();
        assertThat(ok("\uFEFF<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"no\"?>\n<!-- Generator: CorelDRAW -->\n"
                + pub + "\n" + svg)).isTrue();
        assertThat(ok("<?xml version=\"1.0\"?>\n<!DOCTYPE svg>\n" + svg)).isTrue();
        assertThat(ok("<!DOCTYPE svg PUBLIC '-//W3C//DTD SVG 1.0//EN' 'svg10.dtd' >" + svg)).isTrue();
    }

    @Test
    void cssEscapesAndImageSetAreRejected() {
        String head = "<svg xmlns=\"http://www.w3.org/2000/svg\">";
        assertThat(ok(head + "<style>rect{fill:\\75 rl(https://x)}</style><rect/></svg>")).isFalse();
        assertThat(ok(head + "<rect style=\"fill:\\75 rl(https://x)\"/></svg>")).isFalse();
        assertThat(ok(head + "<style>@\\69mport 'https://x/a.css';</style></svg>")).isFalse();
        assertThat(ok(head + "<style>rect{background:image-set('https://x' 1x)}</style></svg>")).isFalse();
        assertThat(ok(head + "<rect style=\"fill:-webkit-image-set('https://x' 1x)\"/></svg>")).isFalse();
        assertThat(ok(head + "<style>@font-face{src(https://x)}</style></svg>")).isFalse();
    }

    @Test
    void deeplyNestedElementsAreRejectedWithoutError() {
        int depth = 100_000;
        String svg = "<svg xmlns=\"http://www.w3.org/2000/svg\">" + "<g>".repeat(depth) + "</g>".repeat(depth) + "</svg>";
        byte[] bytes = svg.getBytes(StandardCharsets.UTF_8);
        assertThat(bytes.length).isLessThan(CompanyLogos.MAX_BYTES);
        assertThat(CompanyLogos.detect(bytes)).isEmpty();
        assertThat(CompanyLogos.isSafeSvgDocument(bytes)).isFalse();
        String styled = "<svg xmlns=\"http://www.w3.org/2000/svg\"><style>" + "<g>".repeat(depth) + "</g>".repeat(depth)
                + "</style></svg>";
        assertThat(CompanyLogos.isSafeSvgDocument(styled.getBytes(StandardCharsets.UTF_8))).isFalse();
        // oddiy chuqurlik (bir necha oʻnlab guruh) — oʻtadi
        assertThat(ok("<svg xmlns=\"http://www.w3.org/2000/svg\">" + "<g>".repeat(30) + "<rect/>" + "</g>".repeat(30) + "</svg>"))
                .isTrue();
    }

    @Test
    void numericCharacterReferencesInTextPassButNotInLinks() {
        String head = "<svg xmlns=\"http://www.w3.org/2000/svg\" xmlns:xlink=\"http://www.w3.org/1999/xlink\">";
        assertThat(ok(head + "<text>Doʻkon&#x2019;s &#169; 2026</text></svg>")).isTrue();
        assertThat(CompanyLogos.isSafeSvgDocument((head + "<a href=\"&#x6a;avascript:alert(1)\"><rect/></a></svg>")
                .getBytes(StandardCharsets.UTF_8))).isFalse();
        assertThat(ok(head + "<a xlink:href=\"&#x6a;avascript:alert(1)\"><rect/></a></svg>")).isFalse();
        assertThat(ok(head + "<rect style=\"fill:u&#x72;l(https://x)\"/></svg>")).isFalse();
    }

    @Test
    void unsafeSvgIsRecognisedAsSvg() {
        assertThat(CompanyLogos.looksLikeSvg(
                "<svg xmlns=\"http://www.w3.org/2000/svg\"><script>alert(1)</script></svg>".getBytes(StandardCharsets.UTF_8))).isTrue();
        assertThat(CompanyLogos.looksLikeSvg("GIF89a".getBytes(StandardCharsets.UTF_8))).isFalse();
    }
}
