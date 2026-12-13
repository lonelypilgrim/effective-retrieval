package io.effective.retrieval.core.api.plugin.sdk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.xml.stream.XMLStreamException;
import org.junit.jupiter.api.Test;

class XmlStaxStackParserGoldenTest {

    @Test
    void nestedElementsProduceExpectedPaths() throws XMLStreamException {
        String xml = "<root>\n  <a>\n    <b/>\n  </a>\n  <c/>\n</root>";
        List<String> paths = new ArrayList<>();

        XmlStaxStackParser.parse(
                new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)),
                (path, reader, line) -> paths.add(path));

        assertThat(paths).containsExactly("/root", "/root/a", "/root/a/b", "/root/c");
    }

    @Test
    void elementStartLineNumbersMatchSource() throws XMLStreamException {
        String xml = "<root>\n  <a>\n    <b/>\n  </a>\n  <c/>\n</root>";
        Map<String, Integer> lines = new LinkedHashMap<>();

        XmlStaxStackParser.parse(
                new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)),
                (path, reader, line) -> lines.put(path, line));

        assertThat(lines).containsExactly(
                Map.entry("/root", 1),
                Map.entry("/root/a", 2),
                Map.entry("/root/a/b", 3),
                Map.entry("/root/c", 5));
    }

    @Test
    void namespacedElementsExposeLocalNameInPath() throws XMLStreamException {
        String xml = "<beans xmlns=\"http://springframework.org/schema/beans\""
                + " xmlns:security=\"http://springframework.org/schema/security\">"
                + "<security:http>"
                + "<security:intercept-url pattern=\"/admin/**\" access=\"ROLE_ADMIN\"/>"
                + "</security:http>"
                + "</beans>";
        List<String> paths = new ArrayList<>();

        XmlStaxStackParser.parse(
                new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)),
                (path, reader, line) -> paths.add(path));

        assertThat(paths).containsExactly("/beans", "/beans/http", "/beans/http/intercept-url");
    }

    @Test
    void visitorReadsAttributesViaUnderlyingReader() throws XMLStreamException {
        String xml = "<root><item id=\"x1\" name=\"alpha\"/></root>";
        Map<String, String> attributes = new LinkedHashMap<>();

        XmlStaxStackParser.parse(
                new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)),
                (path, reader, line) -> {
                    if (path.equals("/root/item")) {
                        attributes.put("id", reader.getAttributeValue(null, "id"));
                        attributes.put("name", reader.getAttributeValue(null, "name"));
                    }
                });

        assertThat(attributes).containsExactly(
                Map.entry("id", "x1"),
                Map.entry("name", "alpha"));
    }

    @Test
    void elementEndCallbackInvokedForEveryElement() throws XMLStreamException {
        String xml = "<root><a><b/></a></root>";
        List<String> endPaths = new ArrayList<>();

        XmlStaxStackParser.parse(
                new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)),
                new XmlStaxVisitor() {
                    @Override
                    public void onElementStart(String path, javax.xml.stream.XMLStreamReader reader, int line) {
                    }
                    @Override
                    public void onElementEnd(String path, int line) {
                        endPaths.add(path);
                    }
                });

        assertThat(endPaths).containsExactly("/root/a/b", "/root/a", "/root");
    }

    @Test
    void malformedXmlThrowsXmlStreamException() {
        String xml = "<root><unclosed></root>";

        assertThatThrownBy(() -> XmlStaxStackParser.parse(
                new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)),
                (path, reader, line) -> {}))
                .isInstanceOf(XMLStreamException.class);
    }

    @Test
    void externalEntityReferenceIsRejectedBySafeXmlFactory() {
        // Per FR-014: DTD support is disabled. An XML with an external entity
        // declaration should fail to parse (the DTD itself triggers an error)
        // rather than fetching the referenced URL.
        String xml = "<?xml version=\"1.0\"?>"
                + "<!DOCTYPE root [<!ENTITY ext SYSTEM \"file:///etc/passwd\">]>"
                + "<root>&ext;</root>";

        assertThatThrownBy(() -> XmlStaxStackParser.parse(
                new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)),
                (path, reader, line) -> {}))
                .isInstanceOf(XMLStreamException.class);
    }

    @Test
    void visitorRuntimeExceptionPropagatesVerbatim() {
        String xml = "<root><a/></root>";
        RuntimeException sentinel = new RuntimeException("visitor failure");

        assertThatThrownBy(() -> XmlStaxStackParser.parse(
                new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)),
                (path, reader, line) -> { throw sentinel; }))
                .isSameAs(sentinel);
    }

    @Test
    void nullInputStreamThrowsIllegalArgumentException() {
        assertThatThrownBy(() -> XmlStaxStackParser.parse(null, (p, r, l) -> {}))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("xml");
    }

    @Test
    void nullVisitorThrowsIllegalArgumentException() {
        assertThatThrownBy(() -> XmlStaxStackParser.parse(
                new ByteArrayInputStream("<root/>".getBytes(StandardCharsets.UTF_8)), null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("visitor");
    }

    @Test
    void multipleSiblingElementsAreVisitedInDocumentOrder() throws XMLStreamException {
        String xml = "<root><a/><b/><c/></root>";
        List<String> paths = new ArrayList<>();

        XmlStaxStackParser.parse(
                new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)),
                (path, reader, line) -> paths.add(path));

        assertThat(paths).containsExactly("/root", "/root/a", "/root/b", "/root/c");
    }

    @Test
    void selfClosingElementsAreVisitedExactlyOnce() throws XMLStreamException {
        String xml = "<root><leaf/></root>";
        List<String> startPaths = new ArrayList<>();
        List<String> endPaths = new ArrayList<>();

        XmlStaxStackParser.parse(
                new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)),
                new XmlStaxVisitor() {
                    @Override
                    public void onElementStart(String path, javax.xml.stream.XMLStreamReader reader, int line) {
                        startPaths.add(path);
                    }
                    @Override
                    public void onElementEnd(String path, int line) {
                        endPaths.add(path);
                    }
                });

        assertThat(startPaths).containsExactly("/root", "/root/leaf");
        assertThat(endPaths).containsExactly("/root/leaf", "/root");
    }

    @Test
    void deeplyNestedElementsBuildLongPath() throws XMLStreamException {
        String xml = "<a><b><c><d><e/></d></c></b></a>";
        List<String> paths = new ArrayList<>();

        XmlStaxStackParser.parse(
                new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)),
                (path, reader, line) -> paths.add(path));

        assertThat(paths).containsExactly("/a", "/a/b", "/a/b/c", "/a/b/c/d", "/a/b/c/d/e");
    }

    @Test
    void multipleElementsAtSameDepthMaintainCorrectPathStack() throws XMLStreamException {
        // Verifies stack pop+push around sibling subtrees doesn't corrupt path.
        String xml = "<root><branch><leaf id=\"1\"/></branch><branch><leaf id=\"2\"/></branch></root>";
        List<String> capturedIds = new ArrayList<>();

        XmlStaxStackParser.parse(
                new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)),
                (path, reader, line) -> {
                    if (path.equals("/root/branch/leaf")) {
                        capturedIds.add(reader.getAttributeValue(null, "id"));
                    }
                });

        assertThat(capturedIds).containsExactly("1", "2");
    }

    @Test
    void attributesWithNamespacePrefixesAreAccessibleViaReader() throws XMLStreamException {
        String xml = "<root xmlns:x=\"http://example.org/x\">"
                + "<item x:scope=\"private\" name=\"alpha\"/>"
                + "</root>";
        java.util.Map<String, String> attrs = new java.util.LinkedHashMap<>();

        XmlStaxStackParser.parse(
                new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)),
                (path, reader, line) -> {
                    if (path.equals("/root/item")) {
                        attrs.put("name", reader.getAttributeValue(null, "name"));
                        attrs.put("scope", reader.getAttributeValue("http://example.org/x", "scope"));
                    }
                });

        assertThat(attrs).containsEntry("name", "alpha").containsEntry("scope", "private");
    }

    @Test
    void siblingPathsRemainCorrectWhenVisitorOnlyReadsAttributes() throws XMLStreamException {
        // REVIEW-4 C1: The visitor MUST NOT call reader.getElementText()
        // (it would advance past END_ELEMENT and corrupt the stack). Reading
        // attributes via getAttributeValue(...) is safe — verified by this
        // test which has multiple siblings whose paths must stay clean.
        String xml = "<root>"
                + "<item name=\"first\"/>"
                + "<item name=\"second\"/>"
                + "<item name=\"third\"/>"
                + "</root>";
        List<String> paths = new ArrayList<>();
        List<String> names = new ArrayList<>();

        XmlStaxStackParser.parse(
                new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)),
                (path, reader, line) -> {
                    paths.add(path);
                    if (path.equals("/root/item")) {
                        names.add(reader.getAttributeValue(null, "name"));
                    }
                });

        assertThat(paths).containsExactly("/root", "/root/item", "/root/item", "/root/item");
        assertThat(names).containsExactly("first", "second", "third");
    }

    // --- feature 504: the start line is the line of the start tag's opening '<' ------------

    @Test
    void multiLineStartTagsReportTheOpeningLine() throws XMLStreamException {
        String xml = "<?xml version=\"1.0\"?>\n"
                + "<!-- a comment\n spanning lines -->\n"
                + "<registry\n    xmlns=\"urn:acme\">\n"      // root: '<' on 4, tag ends on 5
                + "  <service name=\"submitOrder\"\n"           // '<' on 6
                + "           handler=\"com.acme.OrderService\"\n"
                + "           method=\"submit\">\n"              // tag ends on 8
                + "  </service>\n"                               // end on 9
                + "  <service\n"                                 // '<' on 10
                + "      name=\"ping\"\n"
                + "      handler=\"com.acme.PingService\"/>\n"   // self-closing, ends on 12
                + "</registry>\n";
        Map<String, Integer> starts = new LinkedHashMap<>();
        Map<String, Integer> tagEnds = new LinkedHashMap<>();
        Map<String, Integer> ends = new LinkedHashMap<>();

        XmlStaxStackParser.parse(
                new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)),
                new XmlStaxVisitor() {
                    @Override
                    public void onElementStart(String path, javax.xml.stream.XMLStreamReader reader, int line) {
                        String key = path + "#" + reader.getAttributeValue(null, "name");
                        starts.put(key, line);
                        tagEnds.put(key, reader.getLocation().getLineNumber());
                    }
                    @Override
                    public void onElementEnd(String path, int line) {
                        ends.merge(path, line, (first, second) -> first * 100 + second);
                    }
                });

        assertThat(starts).containsExactly(
                Map.entry("/registry#null", 4),
                Map.entry("/registry/service#submitOrder", 6),
                Map.entry("/registry/service#ping", 10));
        // D6: a visitor still reads the start tag's last line from the reader.
        assertThat(tagEnds).containsExactly(
                Map.entry("/registry#null", 5),
                Map.entry("/registry/service#submitOrder", 8),
                Map.entry("/registry/service#ping", 12));
        // End lines are unchanged: service ends on 9 then 12, registry on 13.
        assertThat(ends).containsExactly(
                Map.entry("/registry/service", 912),
                Map.entry("/registry", 13));
    }

    @Test
    void oneLineStartTagsKeepTheirLine() throws XMLStreamException {
        String xml = "<root>\n  <a x=\"1\"/>\n  <b>\n  </b>\n</root>";
        Map<String, Integer> lines = new LinkedHashMap<>();

        XmlStaxStackParser.parse(
                new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)),
                (path, reader, line) -> lines.put(path, line));

        assertThat(lines).containsExactly(
                Map.entry("/root", 1), Map.entry("/root/a", 2), Map.entry("/root/b", 3));
    }

    @Test
    void utf8ByteOrderMarkDoesNotShiftLines() throws XMLStreamException {
        byte[] body = "<root\n  x=\"1\">\n<a\n/></root>".getBytes(StandardCharsets.UTF_8);
        byte[] xml = new byte[body.length + 3];
        xml[0] = (byte) 0xEF;
        xml[1] = (byte) 0xBB;
        xml[2] = (byte) 0xBF;
        System.arraycopy(body, 0, xml, 3, body.length);
        Map<String, Integer> lines = new LinkedHashMap<>();

        XmlStaxStackParser.parse(new ByteArrayInputStream(xml), (path, reader, line) -> lines.put(path, line));

        assertThat(lines).containsExactly(Map.entry("/root", 1), Map.entry("/root/a", 3));
    }

    @Test
    void locateFailureFromTheWrapperPropagatesAsXmlStreamException() throws XMLStreamException {
        // T015 link 2: a locate failure leaves parse() as XMLStreamException, before the visitor.
        javax.xml.stream.XMLInputFactory factory = javax.xml.stream.XMLInputFactory.newInstance();
        factory.setProperty(javax.xml.stream.XMLInputFactory.SUPPORT_DTD, false);
        XmlStartTagLines mismatched = XmlStartTagLines.wrap(
                factory.createXMLStreamReader(new java.io.StringReader("<root>\n<a\n x=\"1\"/></root>")), "<root>");
        List<String> visited = new ArrayList<>();

        assertThatThrownBy(() -> XmlStaxStackParser.walk(mismatched, (path, reader, line) -> visited.add(path)))
                .isInstanceOf(XMLStreamException.class)
                .hasMessage("xml start tag not located at 3:9");
        assertThat(visited).containsExactly("/root");
    }

    @Test
    void elementsBeforeARejectedByteAreLocatedThenTheParseFailsAsToday() {
        // Plan D5 (amended at the diff gate, Opus r1): malformed UTF-8 after two multi-line start
        // tags. The text decoded before the bad byte is the parser's own, so both elements get their
        // '<' line (1 and 3, not the tag ends 2 and 4); then parse() fails exactly as a plain bytes
        // parse does.
        byte[] head = "<root\n x=\"1\">\n<a\n y=\"2\"/>\n<b z=\"".getBytes(StandardCharsets.UTF_8);
        byte[] xml = new byte[head.length + 4];
        System.arraycopy(head, 0, xml, 0, head.length);
        xml[head.length] = (byte) 0xC3;
        xml[head.length + 1] = (byte) '"';
        xml[head.length + 2] = (byte) '/';
        xml[head.length + 3] = (byte) '>';
        Map<String, Integer> lines = new LinkedHashMap<>();

        assertThatThrownBy(() -> XmlStaxStackParser.parse(
                new ByteArrayInputStream(xml), (path, reader, line) -> lines.put(path, line)))
                .isInstanceOf(XMLStreamException.class)
                .hasMessageContaining("Invalid byte 2 of 2-byte UTF-8 sequence");
        assertThat(lines).containsExactly(Map.entry("/root", 1), Map.entry("/root/a", 3));
    }
}
