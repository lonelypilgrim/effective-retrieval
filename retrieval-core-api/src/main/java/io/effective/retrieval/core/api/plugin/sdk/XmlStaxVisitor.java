package io.effective.retrieval.core.api.plugin.sdk;

import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

/**
 * Visitor for {@link XmlStaxStackParser}. The visitor receives element-start
 * and (optionally) element-end events along with the current element path
 * (e.g., {@code /root/parent/child}) and a 1-based line number: for an element
 * start, the line of the start tag's opening {@code <} (feature 504); for an element
 * end, the line {@link XMLStreamReader#getLocation()} reports after the end tag.
 *
 * <p><strong>WARNING:</strong> The {@code XMLStreamReader} reference passed
 * to {@link #onElementStart(String, XMLStreamReader, int)} is valid ONLY
 * for the duration of the callback. The reader is stateful and advances
 * during the event loop; storing the reference for later use produces
 * corrupt state.
 *
 * <p><strong>WARNING:</strong> The visitor MUST NOT call
 * {@link XMLStreamReader#getElementText()} or any method that advances the
 * reader past the current element's {@code END_ELEMENT} event (e.g.,
 * {@code nextTag()}, {@code next()}). Doing so corrupts the parser's
 * internal element-path stack — the consumed {@code END_ELEMENT} is never
 * observed by the {@link XmlStaxStackParser}, so subsequent sibling paths
 * include the leaf's name as an extra prefix. Read attribute values via
 * {@link XMLStreamReader#getAttributeValue(String, String)} (safe), or
 * iterate the reader's {@code CHARACTERS} / {@code CDATA} events from
 * within a separate visitor on the parent element if you need leaf-text
 * extraction.
 *
 * @since 041
 */
@FunctionalInterface
public interface XmlStaxVisitor {

    /**
     * Invoked when the parser enters an element. The {@code reader} is
     * positioned at the start element event; the visitor MAY read
     * attributes via {@link XMLStreamReader#getAttributeValue(String, String)}
     * or any other StAX query method during the callback.
     *
     * @param path the current element path with local names only (no namespace prefixes), e.g. {@code /root/child}
     * @param reader the underlying StAX reader (valid only during this callback)
     * @param lineNumber the 1-based line of the start tag's opening {@code <}. The start tag's
     *        last line is {@code reader.getLocation().getLineNumber()} during this callback.
     * @throws XMLStreamException if the visitor reads from the reader and the reader throws
     */
    void onElementStart(String path, XMLStreamReader reader, int lineNumber) throws XMLStreamException;

    /**
     * Invoked when the parser leaves an element. Default no-op.
     *
     * @param path the same element path that was passed to {@link #onElementStart(String, XMLStreamReader, int)}
     * @param lineNumber the 1-based line number of the end-element event
     */
    default void onElementEnd(String path, int lineNumber) {
    }
}
