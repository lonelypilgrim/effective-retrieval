package io.effective.retrieval.core.api.plugin.sdk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Feature 504 (T002): the start line of an element is the line of its start tag's opening
 * {@code <}, not the line where the parser reports the start tag ended. Each row below is a
 * distinct parser behaviour (research R2); every expectation is the exact {@code <} line.
 */
class XmlStartTagLinesTest {

    /** Hardened factory, as the SDK parser configures it. */
    private static XMLInputFactory hardened() {
        XMLInputFactory factory = XMLInputFactory.newInstance();
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        return factory;
    }

    /** DTD support on, replacement on (ofbiz-entity / ofbiz-testdef). */
    private static XMLInputFactory dtdReplacing() {
        XMLInputFactory factory = XMLInputFactory.newInstance();
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, true);
        factory.setProperty(XMLInputFactory.IS_REPLACING_ENTITY_REFERENCES, true);
        return factory;
    }

    /** web-xml's configuration: DTD support on, replacement off. */
    private static XMLInputFactory dtdNotReplacing() {
        XMLInputFactory factory = XMLInputFactory.newInstance();
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, true);
        factory.setProperty(XMLInputFactory.IS_REPLACING_ENTITY_REFERENCES, false);
        return factory;
    }

    /** Element local name -> {@code startLine()}, or -1 when empty. Names are unique per row. */
    private static Map<String, Integer> startLines(XmlStartTagLines reader) throws XMLStreamException {
        Map<String, Integer> lines = new LinkedHashMap<>();
        try {
            while (reader.hasNext()) {
                if (reader.next() == XMLStreamConstants.START_ELEMENT) {
                    OptionalInt line = reader.startLine();
                    lines.put(reader.getLocalName(), line.isPresent() ? line.getAsInt() : -1);
                }
            }
        } finally {
            reader.close();
        }
        return lines;
    }

    static List<Arguments> textRows() {
        return List.of(
                Arguments.of("one-line", "<r><a/></r>", Map.of("r", 1, "a", 1)),
                Arguments.of("two-line open tag", "<r>\n<a\n x='1'>\n</a></r>", Map.of("r", 1, "a", 2)),
                Arguments.of("four-line self-closing",
                        "<r>\n<b\n x='1'\n y='2'\n/></r>", Map.of("r", 1, "b", 2)),
                Arguments.of("root after declaration and multi-line comment",
                        "<?xml version='1.0'?>\n<!-- c\n c -->\n<root\n a='1'/>", Map.of("root", 4)),
                Arguments.of("root after blank lines, no declaration", "\n\n<root\n/>", Map.of("root", 3)),
                Arguments.of("DOCTYPE with an internal subset",
                        "<!DOCTYPE r [\n<!ELEMENT r ANY>\n]>\n<r\n/>", Map.of("r", 4)),
                Arguments.of("comment holding a tag, same line",
                        "<r><!-- <d> --><e\n/></r>", Map.of("r", 1, "e", 1)),
                Arguments.of("CDATA holding a tag", "<r><![CDATA[ <z> ]]><c\n/></r>", Map.of("r", 1, "c", 1)),
                Arguments.of("sibling ends on the same line",
                        "<r><a x=\"1\"/><b\nx=\"2\">t</b></r>", Map.of("r", 1, "a", 1, "b", 1)),
                Arguments.of("> and &lt; in attribute values",
                        "<r>\n<a x='a>b'\n y='&lt;'\n/></r>", Map.of("r", 1, "a", 2)),
                Arguments.of("tabs", "<r>\n\t<a\tx='1'\n\t/></r>", Map.of("r", 1, "a", 2)),
                Arguments.of("supplementary characters on the tag's last line",
                        "<r>\n<a x='\uD83D\uDE00\uD83D\uDE00'\n y='\u6F22\uD83D\uDE00'/></r>",
                        Map.of("r", 1, "a", 2)),
                Arguments.of("CRLF", "<r>\r\n<a\r\n x='1'/>\r\n</r>", Map.of("r", 1, "a", 2)),
                Arguments.of("CR only", "<r>\r<a\r x='1'/>\r</r>", Map.of("r", 1, "a", 2)),
                Arguments.of("multi-line root at line 1", "<r\n x='1'\n><a/></r>", Map.of("r", 1, "a", 3)),
                Arguments.of("XML 1.0: NEL is not a line break",
                        "<?xml version='1.0'?><r>\u0085<b\na='1'/></r>", Map.of("r", 1, "b", 1)),
                Arguments.of("XML 1.1: NEL, LS and CR+NEL are each one line break",
                        "<?xml version='1.1'?>\n<r>\u0085<b\u0085a='1'/>\u2028<c\r\u0085a='2'/></r>",
                        Map.of("r", 2, "b", 3, "c", 5)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("textRows")
    void locatesTheOpeningAngleBracket(String name, String xml, Map<String, Integer> expected)
            throws XMLStreamException {
        assertThat(startLines(XmlStartTagLines.open(hardened(), xml)))
                .containsExactlyInAnyOrderEntriesOf(expected);
    }

    @Test
    void xml11LineBreaksMatchTheParsersOwnLineCount() throws XMLStreamException {
        // Guards the row above against a wrong expectation: the parser itself puts c's
        // start tag end on line 6 (LS starts line 5, CR+NEL inside the tag starts line 6).
        String xml = "<?xml version='1.1'?>\n<r>\u0085<b\u0085a='1'/>\u2028<c\r\u0085a='2'/></r>";
        XMLStreamReader plain = hardened().createXMLStreamReader(new StringReader(xml));
        Map<String, Integer> tagEnds = new LinkedHashMap<>();
        while (plain.hasNext()) {
            if (plain.next() == XMLStreamConstants.START_ELEMENT) {
                tagEnds.put(plain.getLocalName(), plain.getLocation().getLineNumber());
            }
        }
        assertThat(tagEnds).containsExactly(Map.entry("r", 2), Map.entry("b", 4), Map.entry("c", 6));
    }

    static List<Arguments> byteRows() {
        String plain = "<r>\n<a\n x='1'/></r>";
        return List.of(
                Arguments.of("UTF-8 with BOM", cat(bytes(0xEF, 0xBB, 0xBF), plain.getBytes(StandardCharsets.UTF_8)),
                        Map.of("r", 1, "a", 2)),
                Arguments.of("UTF-8 BOM, then an ISO-8859-1 declaration",
                        cat(bytes(0xEF, 0xBB, 0xBF),
                                ("<?xml version='1.0' encoding='ISO-8859-1'?>\n" + plain).getBytes(StandardCharsets.ISO_8859_1)),
                        Map.of("r", 2, "a", 3)),
                Arguments.of("UTF-16 with BOM", ("\uFEFF" + plain).getBytes(StandardCharsets.UTF_16BE),
                        Map.of("r", 1, "a", 2)),
                Arguments.of("UTF-16LE with BOM", cat(bytes(0xFF, 0xFE), plain.getBytes(StandardCharsets.UTF_16LE)),
                        Map.of("r", 1, "a", 2)),
                Arguments.of("ISO-8859-1 declared, e-acute on the tag line",
                        "<?xml version='1.0' encoding='ISO-8859-1'?>\n<r>\n<a x='\u00E9'\n y='1'/></r>"
                                .getBytes(StandardCharsets.ISO_8859_1),
                        Map.of("r", 2, "a", 3)),
                Arguments.of("UTF-8 bytes under an ISO-8859-1 declaration",
                        "<?xml version='1.0' encoding='ISO-8859-1'?>\n<r>\n<a x='\u00E9'\n y='1'/></r>"
                                .getBytes(StandardCharsets.UTF_8),
                        Map.of("r", 2, "a", 3)),
                Arguments.of("no BOM and no declaration is UTF-8",
                        "<r>\n<a x='\u00E9'\n y='1'/></r>".getBytes(StandardCharsets.UTF_8),
                        Map.of("r", 1, "a", 2)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("byteRows")
    void locatesTheOpeningAngleBracketFromBytes(String name, byte[] xml, Map<String, Integer> expected)
            throws XMLStreamException {
        assertThat(startLines(XmlStartTagLines.open(hardened(), xml)))
                .containsExactlyInAnyOrderEntriesOf(expected);
    }

    static List<Arguments> decodingIdentityRows() {
        return List.of(
                Arguments.of("UTF-8 BOM, then an ISO-8859-1 declaration",
                        cat(bytes(0xEF, 0xBB, 0xBF),
                                "<?xml version='1.0' encoding='ISO-8859-1'?><r a='\u00E9'><b c='x'/></r>"
                                        .getBytes(StandardCharsets.ISO_8859_1))),
                Arguments.of("UTF-8 bytes under an ISO-8859-1 declaration",
                        "<?xml version='1.0' encoding='ISO-8859-1'?><r a='\u00E9'/>".getBytes(StandardCharsets.UTF_8)),
                Arguments.of("windows-1252 undefined byte 0x81 is replaced",
                        cat("<?xml version='1.0' encoding='windows-1252'?><r a='".getBytes(StandardCharsets.US_ASCII),
                                bytes(0x81), "'/>".getBytes(StandardCharsets.US_ASCII))),
                Arguments.of("UTF-16 with BOM",
                        "\uFEFF<?xml version='1.0' encoding='UTF-16'?><r a='\u6F22'/>".getBytes(StandardCharsets.UTF_16BE)),
                Arguments.of("UTF-16BE without a BOM",
                        "<?xml version='1.0' encoding='UTF-16'?><r a='\u6F22'/>".getBytes(StandardCharsets.UTF_16BE)),
                Arguments.of("UTF-16LE without a BOM",
                        "<?xml version='1.0' encoding='UTF-16'?><r a='\u6F22'/>".getBytes(StandardCharsets.UTF_16LE)));
    }

    /** The parser reading the decoded text sees what a parser reading the bytes sees. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("decodingIdentityRows")
    void decodedTextParsesLikeTheBytes(String name, byte[] xml) throws XMLStreamException {
        List<String> fromBytes = events(hardened().createXMLStreamReader(new ByteArrayInputStream(xml)));
        List<String> fromText = events(XmlStartTagLines.open(hardened(), xml));
        assertThat(fromText).isNotEmpty().isEqualTo(fromBytes);
    }

    static List<Arguments> declineRows() {
        String head = "<r\n>\n<a\n/>\n<b x='";
        String tail = "'/></r>";
        return List.of(
                // The US-ASCII reader rejects the byte while filling its first buffer: no element.
                Arguments.of("byte 0xE9 under US-ASCII",
                        cat(("<?xml version='1.0' encoding='US-ASCII'?>" + head).getBytes(StandardCharsets.US_ASCII),
                                bytes(0xE9), tail.getBytes(StandardCharsets.US_ASCII)),
                        List.of()),
                // JDK 25 measurement: SJSXP's US-ASCII reader fills an 8 KiB buffer, so the parser reports
                // 2,731 elements before the buffer holding the bad byte fails. A JDK whose buffer differs
                // moves this count; the rows' event equality with the plain parser still holds.
                Arguments.of("byte 0xE9 under US-ASCII, after a buffer of elements",
                        cat(("<?xml version='1.0' encoding='US-ASCII'?><r>" + "<c\n/>\n".repeat(3000) + "<b x='")
                                        .getBytes(StandardCharsets.US_ASCII),
                                bytes(0xE9), tail.getBytes(StandardCharsets.US_ASCII)),
                        java.util.stream.IntStream.range(0, 2731)
                                .mapToObj(i -> i == 0 ? 1 : 2 * i - 1).toList()),
                Arguments.of("malformed UTF-8",
                        cat(head.getBytes(StandardCharsets.UTF_8), bytes(0xC3), tail.getBytes(StandardCharsets.UTF_8)),
                        List.of(1, 3)),
                Arguments.of("lone UTF-16 surrogate",
                        cat(("\uFEFF<?xml version='1.0' encoding='UTF-16'?>" + head).getBytes(StandardCharsets.UTF_16BE),
                                bytes(0xD8, 0x00), tail.getBytes(StandardCharsets.UTF_16BE)),
                        List.of(1, 3)),
                Arguments.of("unknown encoding name",
                        "<?xml version='1.0' encoding='X-ACME-NOPE'?><r><a/></r>".getBytes(StandardCharsets.US_ASCII),
                        List.of()));
    }

    /**
     * Bytes the parser rejects are never re-decoded: the wrapper reads the raw bytes and fails
     * exactly where and how a bytes parse fails (plan D5). The text decoded before the rejected
     * byte is what the parser decoded there, so every element the parser reports before failing
     * is located (diff gate, Opus r1). The start tags here span two lines, so a tag-end line
     * would not pass for a located one.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("declineRows")
    void rejectedBytesFailAsTheBytesParserDoesAndLocateTheDecodedPrefix(String name, byte[] xml,
            List<Integer> expectedStarts) throws XMLStreamException {
        List<String> plainEvents = new ArrayList<>();
        String plainError;
        try {
            plainError = drainUntilError(hardened().createXMLStreamReader(new ByteArrayInputStream(xml)),
                    plainEvents, null);
        } catch (XMLStreamException creation) {
            plainError = creation.getMessage();
        }

        List<String> wrappedEvents = new ArrayList<>();
        List<OptionalInt> starts = new ArrayList<>();
        String wrappedError;
        try {
            wrappedError = drainUntilError(XmlStartTagLines.open(hardened(), xml), wrappedEvents, starts);
        } catch (XMLStreamException creation) {
            wrappedError = creation.getMessage();
        }

        assertThat(plainError).isNotNull();
        assertThat(wrappedError).isEqualTo(plainError);
        assertThat(wrappedEvents).isEqualTo(plainEvents);
        assertThat(starts.stream().map(OptionalInt::getAsInt).toList()).isEqualTo(expectedStarts);
    }

    /** A position beyond a decoded prefix declines; positions inside it are located. */
    @Test
    void positionsBeyondTheDecodedPrefixDeclineInsteadOfFailing() throws XMLStreamException {
        String full = "<r>\n<a\n/><b/><c\n x='1'/></r>";
        String prefix = full.substring(0, full.indexOf("<b/>") + 2);
        XmlStartTagLines reader = XmlStartTagLines.wrapPrefix(
                hardened().createXMLStreamReader(new StringReader(full)), prefix);
        Map<String, Integer> lines = startLines(reader);
        // b ends on the prefix's last line, past its end; c ends on a line the prefix never reaches.
        assertThat(lines).containsExactly(Map.entry("r", 1), Map.entry("a", 2), Map.entry("b", -1), Map.entry("c", -1));
    }

    /** Without a prefix, the same out-of-text positions are an error, never a decline. */
    @Test
    void positionsBeyondAFullTextStillFail() throws XMLStreamException {
        String full = "<r>\n<a\n/><b/></r>";
        XmlStartTagLines reader = XmlStartTagLines.wrap(
                hardened().createXMLStreamReader(new StringReader(full)), full.substring(0, full.indexOf("<b/>") + 2));
        while (reader.next() != XMLStreamConstants.START_ELEMENT || !reader.getLocalName().equals("b")) {
            // advance to <b/>, whose position lies past the given text
        }
        assertThatThrownBy(reader::startLine)
                .isInstanceOf(XMLStreamException.class)
                .hasMessage("xml start tag not located at 3:7");
    }

    @Test
    void leadingBomInAStringFailsAsItDoesToday() {
        // The parser rejects U+FEFF in a String; open(String) keeps that (no new artifacts).
        String xml = "\uFEFF<r><a\n/></r>";
        String plainError = drainUntilError(plainReader(xml), new ArrayList<>(), null);
        String wrappedError;
        try {
            wrappedError = drainUntilError(XmlStartTagLines.open(hardened(), xml), new ArrayList<>(), null);
        } catch (XMLStreamException creation) {
            wrappedError = creation.getMessage();
        }
        assertThat(plainError).contains("Content is not allowed in prolog");
        assertThat(wrappedError).isEqualTo(plainError);
    }

    private static XMLStreamReader plainReader(String xml) {
        try {
            return hardened().createXMLStreamReader(new StringReader(xml));
        } catch (XMLStreamException ex) {
            throw new IllegalStateException(ex);
        }
    }

    // --- FR-010: provenance by declaration -------------------------------------------------

    @Test
    void markupEntityUnderReplacementDeclinesEveryElement() throws XMLStreamException {
        String xml = "<!DOCTYPE r [<!ENTITY e \"<x\n y='1'/>\">]>\n<r>\n<a\n/>&e;</r>";
        assertThat(startLines(XmlStartTagLines.open(dtdReplacing(), xml)))
                .containsExactlyInAnyOrderEntriesOf(Map.of("r", -1, "a", -1, "x", -1));
    }

    /**
     * A markup entity declared through an internal-subset parameter entity declines (Opus r1). The JDK
     * lists both {@code e} and {@code %p}; {@code %p}'s own text holds {@code <!ENTITY}, so any PE that
     * declares an entity is itself markup and the decline cannot depend on {@code e} being listed.
     */
    @Test
    void markupEntityDeclaredThroughAParameterEntityDeclinesEveryElement() throws XMLStreamException {
        String xml = "<!DOCTYPE r [<!ENTITY % p \"<!ENTITY e '&#60;x/>'>\"> %p;]>\n<r>\n<a\n/>&e;</r>";
        assertThat(startLines(XmlStartTagLines.open(dtdReplacing(), xml)))
                .containsExactlyInAnyOrderEntriesOf(Map.of("r", -1, "a", -1, "x", -1));
    }

    @Test
    void characterReferenceToAngleBracketCountsAsMarkup() throws XMLStreamException {
        String xml = "<!DOCTYPE r [<!ENTITY e \"&#60;x/>\">]>\n<r>\n<a\n/>&e;</r>";
        assertThat(startLines(XmlStartTagLines.open(dtdReplacing(), xml)))
                .containsExactlyInAnyOrderEntriesOf(Map.of("r", -1, "a", -1, "x", -1));
    }

    @Test
    void coordinateCollisionFromAProcessingInstructionStillDeclines() throws XMLStreamException {
        // Spec gate r3: the PI's '>' lands where the entity-born element's reported column maps.
        String xml = "<?p abcdefghijklmnopqrs?>\n<!DOCTYPE entitymodel [<!ENTITY e \"<entity entity-name='X'/>\">]>\n"
                + "<entitymodel>&e;</entitymodel>";
        assertThat(startLines(XmlStartTagLines.open(dtdReplacing(), xml)))
                .containsExactlyInAnyOrderEntriesOf(Map.of("entitymodel", -1, "entity", -1));
    }

    @Test
    void textEntityUnderReplacementIsLocated() throws XMLStreamException {
        String xml = "<!DOCTYPE r [<!ENTITY t \"plain text\">]>\n<r>&t;\n<a\n x='&t;'/></r>";
        assertThat(startLines(XmlStartTagLines.open(dtdReplacing(), xml)))
                .containsExactlyInAnyOrderEntriesOf(Map.of("r", 2, "a", 3));
    }

    @Test
    void externalEntityDeclarationIsLocated() throws XMLStreamException {
        String xml = "<!DOCTYPE r [<!ENTITY ext SYSTEM \"acme.ent\">]>\n<r>\n<a\n/></r>";
        assertThat(startLines(XmlStartTagLines.open(dtdReplacing(), xml)))
                .containsExactlyInAnyOrderEntriesOf(Map.of("r", 2, "a", 3));
    }

    @Test
    void noDtdUnderReplacementIsLocated() throws XMLStreamException {
        assertThat(startLines(XmlStartTagLines.open(dtdReplacing(), "<r>\n<a\n/></r>")))
                .containsExactlyInAnyOrderEntriesOf(Map.of("r", 1, "a", 2));
    }

    @Test
    void markupEntityWithReplacementOffIsLocated() throws XMLStreamException {
        // web-xml's factory: an internal entity referenced in an attribute value and in content
        // before a multi-line start tag.
        String xml = "<!DOCTYPE r [<!ENTITY e \"<x/>\"><!ENTITY t \"acme\">]>\n<r a='&t;'>&t;\n<b\n x='1'/></r>";
        assertThat(startLines(XmlStartTagLines.open(dtdNotReplacing(), xml)))
                .containsExactlyInAnyOrderEntriesOf(Map.of("r", 2, "b", 3));
    }

    @Test
    void markupEntityWithDtdSupportOffIsLocated() throws XMLStreamException {
        String xml = "<!DOCTYPE r [<!ENTITY e \"<x/>\">]>\n<r>\n<a\n/></r>";
        assertThat(startLines(XmlStartTagLines.open(hardened(), xml)))
                .containsExactlyInAnyOrderEntriesOf(Map.of("r", 2, "a", 3));
    }

    // --- error arms (plan D4) -------------------------------------------------------------

    @Test
    void textShorterThanTheParsedDocumentFailsWithItsPosition() throws XMLStreamException {
        XMLStreamReader reader = hardened().createXMLStreamReader(new StringReader("<r>\n\n<a\n x='1'/></r>"));
        XmlStartTagLines wrapped = XmlStartTagLines.wrap(reader, "<r>");
        assertThat(wrapped.next()).isEqualTo(XMLStreamConstants.START_ELEMENT);
        assertThat(wrapped.startLine()).hasValue(1);
        assertThat(wrapped.next()).isEqualTo(XMLStreamConstants.CHARACTERS);
        assertThat(wrapped.next()).isEqualTo(XMLStreamConstants.START_ELEMENT);
        assertThatThrownBy(wrapped::startLine)
                .isInstanceOf(XMLStreamException.class)
                .hasMessage("xml start tag not located at 4:9");
    }

    @Test
    void textWithoutTheOpeningAngleBracketFails() throws XMLStreamException {
        XMLStreamReader reader = hardened().createXMLStreamReader(new StringReader("<a\n x='1'/>"));
        XmlStartTagLines wrapped = XmlStartTagLines.wrap(reader, " a\n x='1'/>");
        assertThat(wrapped.next()).isEqualTo(XMLStreamConstants.START_ELEMENT);
        assertThatThrownBy(wrapped::startLine)
                .isInstanceOf(XMLStreamException.class)
                .hasMessage("xml start tag not located at 2:9");
    }

    @Test
    void misalignedTextFailsTheAlignmentCheck() throws XMLStreamException {
        XMLStreamReader reader = hardened().createXMLStreamReader(new StringReader("<r><a\n x='1'/></r>"));
        XmlStartTagLines wrapped = XmlStartTagLines.wrap(reader, "<r><a\n  x='1'/></r>");
        wrapped.next();
        wrapped.next();
        assertThat(wrapped.getLocalName()).isEqualTo("a");
        assertThatThrownBy(wrapped::startLine)
                .isInstanceOf(XMLStreamException.class)
                .hasMessage("xml start tag not located at 2:9");
    }

    @Test
    void startLineOutsideAStartElementIsRejected() throws XMLStreamException {
        XmlStartTagLines wrapped = XmlStartTagLines.open(hardened(), "<r>t</r>");
        wrapped.next();
        wrapped.next();
        assertThat(wrapped.getEventType()).isEqualTo(XMLStreamConstants.CHARACTERS);
        assertThatThrownBy(wrapped::startLine)
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("startLine() requires START_ELEMENT, was CHARACTERS");
    }

    @Test
    void wrappingAnAdvancedReaderIsRejected() throws XMLStreamException {
        XMLStreamReader reader = hardened().createXMLStreamReader(new StringReader("<r/>"));
        reader.next();
        assertThatThrownBy(() -> XmlStartTagLines.wrap(reader, "<r/>"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("reader must be at START_DOCUMENT, was START_ELEMENT");
    }

    @Test
    void nextTagGoesThroughTheWrapper() throws XMLStreamException {
        XmlStartTagLines wrapped = XmlStartTagLines.open(hardened(), "<r>\n  <!-- c -->\n  <a\n x='1'/></r>");
        assertThat(wrapped.next()).isEqualTo(XMLStreamConstants.START_ELEMENT);
        assertThat(wrapped.nextTag()).isEqualTo(XMLStreamConstants.START_ELEMENT);
        assertThat(wrapped.getLocalName()).isEqualTo("a");
        assertThat(wrapped.startLine()).hasValue(3);
    }

    @Test
    void nextTagRejectsNonWhitespaceTextLikeThePlainReader() throws XMLStreamException {
        XmlStartTagLines wrapped = XmlStartTagLines.open(hardened(), "<r>text<a/></r>");
        wrapped.next();
        assertThatThrownBy(wrapped::nextTag).isInstanceOf(XMLStreamException.class);
    }

    @Test
    void requiredArgumentsAreChecked() {
        assertThatThrownBy(() -> XmlStartTagLines.open(null, "<r/>"))
                .isInstanceOf(NullPointerException.class).hasMessage("factory is required");
        assertThatThrownBy(() -> XmlStartTagLines.open(hardened(), (String) null))
                .isInstanceOf(NullPointerException.class).hasMessage("text is required");
        assertThatThrownBy(() -> XmlStartTagLines.open(hardened(), (byte[]) null))
                .isInstanceOf(NullPointerException.class).hasMessage("content is required");
        assertThatThrownBy(() -> XmlStartTagLines.wrap(null, "<r/>"))
                .isInstanceOf(NullPointerException.class).hasMessage("reader is required");
    }

    // --- helpers --------------------------------------------------------------------------

    private static List<String> events(XMLStreamReader reader) throws XMLStreamException {
        List<String> events = new ArrayList<>();
        while (reader.hasNext()) {
            int event = reader.next();
            StringBuilder line = new StringBuilder().append(event);
            if (event == XMLStreamConstants.START_ELEMENT) {
                line.append(' ').append(reader.getLocalName());
                for (int i = 0; i < reader.getAttributeCount(); i++) {
                    line.append(' ').append(reader.getAttributeLocalName(i)).append('=').append(reader.getAttributeValue(i));
                }
                line.append(" @").append(reader.getLocation().getLineNumber())
                        .append(':').append(reader.getLocation().getColumnNumber());
            }
            events.add(line.toString());
        }
        reader.close();
        return events;
    }

    /** Drains until the parser throws; returns the message (null when it never throws). */
    private static String drainUntilError(XMLStreamReader reader, List<String> events, List<OptionalInt> starts) {
        try {
            while (reader.hasNext()) {
                int event = reader.next();
                events.add(event == XMLStreamConstants.START_ELEMENT ? "S " + reader.getLocalName() : String.valueOf(event));
                if (starts != null && event == XMLStreamConstants.START_ELEMENT) {
                    starts.add(((XmlStartTagLines) reader).startLine());
                }
            }
            return null;
        } catch (XMLStreamException ex) {
            return ex.getMessage();
        }
    }

    private static byte[] bytes(int... values) {
        byte[] out = new byte[values.length];
        for (int i = 0; i < values.length; i++) {
            out[i] = (byte) values[i];
        }
        return out;
    }

    private static byte[] cat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) {
            out.writeBytes(part);
        }
        return out.toByteArray();
    }
}
