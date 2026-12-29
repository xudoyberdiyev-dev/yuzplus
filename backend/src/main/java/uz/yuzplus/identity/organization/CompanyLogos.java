package uz.yuzplus.identity.organization;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.w3c.dom.Attr;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;
import org.xml.sax.ErrorHandler;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;

/** Logotip faylini tekshirish: faqat PNG (imzo bo'yicha) yoki xavfsiz SVG, 2 MB gacha. */
public final class CompanyLogos {

    public static final int MAX_BYTES = 2 * 1024 * 1024;
    public static final String PNG = "image/png";
    public static final String SVG = "image/svg+xml";

    private static final byte[] PNG_SIGNATURE = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'};
    /**
     * SVG ichida skript, voqea ishlovchilari yoki tashqi havolalar bo'lmasin. XV-14: qoʻshimcha — XML entity (XXE, «milliard
     * kulgi»), animatsiya (havolani almashtirish), tashqi {@code href} (faqat {@code #…} va {@code data:image/…}),
     * {@code data:text/html}, belgi kodlari ({@code &#…} — {@code javascript:} ni yashirish uchun ishlatiladi), CSS {@code @import}/{@code url(http}.
     */
    private static final Pattern SVG_UNSAFE = Pattern.compile(
            "<script|<foreignobject|javascript:|vbscript:|\\son[a-z]+\\s*=|<iframe|<embed|<object|<!entity|<animate|<set[\\s>/]"
                    + "|<handler|<listener|data:text/html|&#|@import|url\\(\\s*['\"]?\\s*(?:https?:|//)"
                    + "|href\\s*=\\s*['\"]\\s*(?!#|data:image/)",
            Pattern.CASE_INSENSITIVE);

    private static final String SVG_NS = "http://www.w3.org/2000/svg";
    /** Taqiqlangan elementlar — nomlar fazosi prefiksidan qatʼi nazar, LOCAL-NAME boʻyicha (kichik harfda). */
    private static final Set<String> FORBIDDEN_ELEMENTS = Set.of(
            "script", "foreignobject", "set", "handler", "listener", "iframe", "embed", "object", "frame", "frameset",
            "applet", "base", "link", "meta", "audio", "video", "discard");
    /** Ichki havola ({@code url(#id)}) dan boshqa {@code url(...)}. */
    private static final Pattern CSS_EXTERNAL_URL = Pattern.compile("url\\((?!['\"]?#)");
    private static final Pattern CSS_UNSAFE = Pattern.compile("@import|expression\\(|behavior\\s*:|-moz-binding|javascript:");
    private static final Pattern INVISIBLE = Pattern.compile("[\\s\\p{Cntrl}]+");

    private CompanyLogos() {}

    /** Fayl turi (mazmun bo'yicha) yoki bo'sh — qo'llab-quvvatlanmaydi. */
    public static Optional<String> detect(byte[] content) {
        if (content == null || content.length == 0) {
            return Optional.empty();
        }
        if (content.length >= PNG_SIGNATURE.length) {
            boolean png = true;
            for (int i = 0; i < PNG_SIGNATURE.length; i++) {
                if (content[i] != PNG_SIGNATURE[i]) {
                    png = false;
                    break;
                }
            }
            if (png) {
                return Optional.of(PNG);
            }
        }
        String text = new String(content, StandardCharsets.UTF_8);
        if (text.startsWith("﻿")) {
            text = text.substring(1);
        }
        String head = text.stripLeading().toLowerCase(Locale.ROOT);
        boolean svg = (head.startsWith("<svg") || head.startsWith("<?xml") || head.startsWith("<!--") || head.startsWith("<!doctype svg"))
                && head.contains("<svg");
        if (svg && !SVG_UNSAFE.matcher(text).find() && isSafeSvgDocument(content)) {
            return Optional.of(SVG);
        }
        return Optional.empty();
    }

    /**
     * Chuqur himoya: SVG xavfsiz XML parser bilan oʻqiladi (DOCTYPE/entity taqiqlangan) va har element hamda atribut
     * LOCAL-NAME boʻyicha tekshiriladi — prefiksli nomlar ({@code x:script}) ham ushlanadi. Parse xatosi — rad.
     */
    static boolean isSafeSvgDocument(byte[] content) {
        Document doc;
        try {
            doc = newBuilder().parse(new ByteArrayInputStream(content));
        } catch (ParserConfigurationException | SAXException | IOException | RuntimeException e) {
            return false;
        }
        Element root = doc.getDocumentElement();
        if (root == null || !"svg".equals(localName(root)) || !SVG_NS.equals(root.getNamespaceURI())) {
            return false;
        }
        return isSafeNode(doc);
    }

    private static boolean isSafeNode(Node parent) {
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            switch (n.getNodeType()) {
                case Node.ELEMENT_NODE -> {
                    if (!isSafeElement((Element) n) || !isSafeNode(n)) {
                        return false;
                    }
                }
                case Node.TEXT_NODE, Node.CDATA_SECTION_NODE, Node.COMMENT_NODE -> {
                    // matn — style ichida alohida tekshiriladi
                }
                default -> {
                    // processing instruction (masalan, xml-stylesheet), entity havolasi, DOCTYPE — rad
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean isSafeElement(Element el) {
        String name = localName(el);
        if (FORBIDDEN_ELEMENTS.contains(name) || name.startsWith("animate")) {
            return false;
        }
        if ("style".equals(name) && !isSafeCss(el.getTextContent())) {
            return false;
        }
        NamedNodeMap attrs = el.getAttributes();
        for (int i = 0; i < attrs.getLength(); i++) {
            Attr attr = (Attr) attrs.item(i);
            if (XMLConstants.XMLNS_ATTRIBUTE_NS_URI.equals(attr.getNamespaceURI())) {
                continue; // nomlar fazosi eʼloni
            }
            if (!isSafeAttribute(localName(attr), attr.getValue())) {
                return false;
            }
        }
        return true;
    }

    private static boolean isSafeAttribute(String name, String value) {
        if (name.startsWith("on") || "base".equals(name)) {
            return false;
        }
        String compact = INVISIBLE.matcher(value).replaceAll("").toLowerCase(Locale.ROOT);
        if ("href".equals(name) || "src".equals(name)) {
            return compact.isEmpty()
                    || compact.startsWith("#")
                    || compact.startsWith("data:image/png;")
                    || compact.startsWith("data:image/jpeg;");
        }
        return isSafeCss(compact);
    }

    private static boolean isSafeCss(String css) {
        String compact = INVISIBLE.matcher(css).replaceAll("").toLowerCase(Locale.ROOT);
        return !CSS_EXTERNAL_URL.matcher(compact).find() && !CSS_UNSAFE.matcher(compact).find();
    }

    private static String localName(Node node) {
        String name = node.getLocalName() != null ? node.getLocalName() : node.getNodeName();
        int colon = name.indexOf(':');
        return (colon >= 0 ? name.substring(colon + 1) : name).toLowerCase(Locale.ROOT);
    }

    private static DocumentBuilder newBuilder() throws ParserConfigurationException {
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setNamespaceAware(true);
        f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        f.setFeature("http://xml.org/sax/features/external-general-entities", false);
        f.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        f.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
        f.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        f.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        f.setXIncludeAware(false);
        f.setExpandEntityReferences(false);
        f.setValidating(false);
        DocumentBuilder b = f.newDocumentBuilder();
        b.setErrorHandler(SILENT);
        b.setEntityResolver((publicId, systemId) -> {
            throw new SAXException("external entity");
        });
        return b;
    }

    private static final ErrorHandler SILENT = new ErrorHandler() {
        @Override
        public void warning(SAXParseException e) {}

        @Override
        public void error(SAXParseException e) throws SAXException {
            throw e;
        }

        @Override
        public void fatalError(SAXParseException e) throws SAXException {
            throw e;
        }
    };
}
