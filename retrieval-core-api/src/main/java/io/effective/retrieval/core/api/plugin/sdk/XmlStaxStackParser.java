package io.effective.retrieval.core.api.plugin.sdk;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.Deque;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

/**
 * Walks an XML document with element-path-aware StAX traversal. The parser
 * maintains an internal stack of element local names; the visitor receives
 * the current path (e.g., {@code /beans/http/intercept-url}) and the 1-based
 * line number for every element start and end.
 *
 * <p>The start line is the line of the start tag's opening {@code <} (feature 504, via
 * {@link XmlStartTagLines}); a visitor that needs the start tag's last line reads
 * {@code reader.getLocation().getLineNumber()} during the callback. The end line is the line
 * of the end tag (or of a self-closing tag's {@code />}). When {@link XmlStartTagLines}
 * declines a document, the start line is the start tag's last line, as before feature 504.
 *
 * <p>The underlying {@link XMLInputFactory} has external entity resolution
 * and DTD support disabled per constitution Platform Constraints.
 *
 * <p>Plugins that need raw text or CDATA content read it directly via the
 * {@link XMLStreamReader} passed to {@link XmlStaxVisitor#onElementStart(String, XMLStreamReader, int)}.
 *
 * @since 041
 */
public final class XmlStaxStackParser {

    private XmlStaxStackParser() {}

    public static void parse(InputStream xml, XmlStaxVisitor visitor) throws XMLStreamException {
        if (xml == null) {
            throw new IllegalArgumentException("xml is required");
        }
        if (visitor == null) {
            throw new IllegalArgumentException("visitor is required");
        }
        byte[] content;
        try {
            content = xml.readAllBytes();
        } catch (IOException ex) {
            throw new XMLStreamException("xml could not be read: " + ex.getMessage(), ex);
        }
        XMLInputFactory factory = XMLInputFactory.newInstance();
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        walk(XmlStartTagLines.open(factory, content), visitor);
    }

    /** Walks an already-opened reader; package-private for the locate-failure test (504 T015). */
    static void walk(XmlStartTagLines reader, XmlStaxVisitor visitor) throws XMLStreamException {
        try {
            Deque<String> stack = new ArrayDeque<>();
            while (reader.hasNext()) {
                int event = reader.next();
                if (event == XMLStreamConstants.START_ELEMENT) {
                    int tagEndLine = reader.getLocation().getLineNumber();
                    int startLine = reader.startLine().orElse(tagEndLine);
                    stack.push(reader.getLocalName());
                    visitor.onElementStart(currentPath(stack), reader, startLine);
                } else if (event == XMLStreamConstants.END_ELEMENT) {
                    String path = currentPath(stack);
                    visitor.onElementEnd(path, reader.getLocation().getLineNumber());
                    if (!stack.isEmpty()) {
                        stack.pop();
                    }
                }
            }
        } finally {
            reader.close();
        }
    }

    private static String currentPath(Deque<String> stack) {
        if (stack.isEmpty()) {
            return "/";
        }
        StringBuilder path = new StringBuilder();
        java.util.Iterator<String> descending = stack.descendingIterator();
        while (descending.hasNext()) {
            path.append('/').append(descending.next());
        }
        return path.toString();
    }
}
