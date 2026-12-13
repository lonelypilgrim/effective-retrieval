package io.effective.retrieval.core.api.plugin.sdk;

import java.io.ByteArrayInputStream;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CoderResult;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.IllegalCharsetNameException;
import java.nio.charset.StandardCharsets;
import java.nio.charset.UnsupportedCharsetException;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.OptionalInt;
import java.util.Set;
import javax.xml.stream.Location;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import javax.xml.stream.events.EntityDeclaration;
import javax.xml.stream.util.StreamReaderDelegate;

/**
 * A StAX reader that knows the line of each start tag's opening {@code <} (feature 504).
 *
 * <p>At {@code START_ELEMENT}, {@link XMLStreamReader#getLocation()} reports the position just
 * <em>after</em> the start tag's closing {@code >}, so for a start tag spanning several lines
 * the reported line is the tag's last line. {@link #startLine()} walks back from that position
 * to the nearest {@code <}. This is exact because a well-formed start tag contains no raw
 * {@code <}: attribute values must escape it, and names cannot contain it.
 *
 * <p>The walk needs the very text the parser read, so the reader is always created here:
 * {@link #open(XMLInputFactory, byte[])} decodes the bytes the way the JDK parser does and
 * parses that string; {@link #open(XMLInputFactory, String)} parses the given string verbatim.
 * Producers use the returned reader for every call. {@link #next()} and {@link #nextTag()}
 * both pass through one observing loop.
 *
 * <p>{@link #startLine()} is empty, and the producer keeps the line it reported before
 * feature 504, in these cases:
 * <ul>
 *   <li>The reader supports DTDs and replaces entity references, and the DTD declares an
 *       internal entity whose replacement text contains {@code <}. Elements expanded from such
 *       an entity report positions in the replacement text's coordinates, so no line could be
 *       trusted (FR-010).</li>
 *   <li>The document's charset is unknown, so the parser's text cannot be reproduced. The
 *       reader delegates every event and location to a reader on the raw bytes, which is
 *       exactly the pre-504 reader, and every element declines.</li>
 *   <li>The bytes hold a sequence the parser's strict UTF-8, US-ASCII, UTF-16 or UCS-4 reader
 *       rejects. The reader again reads the raw bytes, so the parser fails where and how it
 *       always did, but the text decoded <em>before</em> the first rejected byte is kept: it is
 *       exactly what the parser decoded there. An element whose start tag lies in that prefix is
 *       located; an element whose reported position lies beyond it declines (diff gate, Opus r1:
 *       elements completed before the bad byte keep their {@code <} line).</li>
 * </ul>
 *
 * <p>{@link #startLine()} never guesses. When the reported position does not land just after
 * a {@code >} in the text, or no {@code <} precedes it, it throws {@link XMLStreamException}.
 * Producers already turn that into their per-file parse-failure diagnostic.
 *
 * @since 504
 */
public final class XmlStartTagLines extends StreamReaderDelegate {

    private static final String ENTITIES_PROPERTY = "javax.xml.stream.entities";

    /** Charsets the JDK parser reads with its own strict readers (measured 2026-11-26). */
    private static final Set<String> STRICT_CHARSETS = Set.of(
            "UTF-8", "US-ASCII", "UTF-16", "UTF-16BE", "UTF-16LE", "UTF-32", "UTF-32BE", "UTF-32LE");

    private final CharSequence text;
    /** True when {@link #text} is only the prefix decoded before a rejected byte. */
    private final boolean prefixOnly;
    private int[] lineStarts;
    private boolean markupEntityDeclared;

    private XmlStartTagLines(XMLStreamReader reader, CharSequence text, boolean prefixOnly) {
        super(reader);
        this.text = text;
        this.prefixOnly = prefixOnly;
    }

    /**
     * Parses {@code text} verbatim with {@code factory}. A leading U+FEFF is not removed; the
     * parser rejects it, exactly as it does for any string.
     */
    public static XmlStartTagLines open(XMLInputFactory factory, String text) throws XMLStreamException {
        Objects.requireNonNull(factory, "factory is required");
        Objects.requireNonNull(text, "text is required");
        return wrap(factory.createXMLStreamReader(new StringReader(text)), text);
    }

    /**
     * Decodes {@code content} as the JDK parser would and parses the result with
     * {@code factory}. The parser's detected encoding is used, after skipping a UTF-8
     * byte-order mark. When the bytes cannot be decoded that way, the reader reads the raw
     * bytes; {@link #startLine()} is then empty, except for start tags inside the prefix
     * decoded before a rejected byte.
     */
    public static XmlStartTagLines open(XMLInputFactory factory, byte[] content) throws XMLStreamException {
        Objects.requireNonNull(factory, "factory is required");
        Objects.requireNonNull(content, "content is required");
        Decoded decoded = decodeAsParser(factory, content);
        if (decoded == null || decoded.prefixOnly()) {
            return start(factory.createXMLStreamReader(new ByteArrayInputStream(content)),
                    decoded == null ? null : decoded.text(), true);
        }
        return wrap(factory.createXMLStreamReader(new StringReader(decoded.text())), decoded.text());
    }

    /** Wraps a reader that is still at START_DOCUMENT over exactly {@code text}. */
    static XmlStartTagLines wrap(XMLStreamReader reader, CharSequence text) {
        Objects.requireNonNull(reader, "reader is required");
        Objects.requireNonNull(text, "text is required");
        return start(reader, text, false);
    }

    /**
     * Wraps a reader that is still at START_DOCUMENT and whose document begins with
     * {@code prefix}; positions beyond the prefix decline instead of failing.
     */
    static XmlStartTagLines wrapPrefix(XMLStreamReader reader, CharSequence prefix) {
        Objects.requireNonNull(reader, "reader is required");
        Objects.requireNonNull(prefix, "prefix is required");
        return start(reader, prefix, true);
    }

    private static XmlStartTagLines start(XMLStreamReader reader, CharSequence text, boolean prefixOnly) {
        if (reader.getEventType() != XMLStreamConstants.START_DOCUMENT) {
            throw new IllegalStateException(
                    "reader must be at START_DOCUMENT, was " + eventName(reader.getEventType()));
        }
        return new XmlStartTagLines(reader, text, prefixOnly);
    }

    @Override
    public int next() throws XMLStreamException {
        int event = super.next();
        if (event == XMLStreamConstants.DTD) {
            observeEntityDeclarations();
        }
        return event;
    }

    /** The {@link XMLStreamReader#nextTag()} contract, routed through {@link #next()}. */
    @Override
    public int nextTag() throws XMLStreamException {
        int event = next();
        while ((event == XMLStreamConstants.CHARACTERS && isWhiteSpace())
                || (event == XMLStreamConstants.CDATA && isWhiteSpace())
                || event == XMLStreamConstants.SPACE
                || event == XMLStreamConstants.PROCESSING_INSTRUCTION
                || event == XMLStreamConstants.COMMENT) {
            event = next();
        }
        if (event != XMLStreamConstants.START_ELEMENT && event != XMLStreamConstants.END_ELEMENT) {
            throw new XMLStreamException("expected start or end tag, was " + eventName(event), getLocation());
        }
        return event;
    }

    /**
     * The 1-based line of the current start tag's opening {@code <}, or empty when this
     * document's lines cannot be trusted (see the class description).
     *
     * @throws IllegalStateException if the reader is not at {@code START_ELEMENT}
     * @throws XMLStreamException if the reported position cannot be located in the text
     */
    public OptionalInt startLine() throws XMLStreamException {
        int event = getEventType();
        if (event != XMLStreamConstants.START_ELEMENT) {
            throw new IllegalStateException("startLine() requires START_ELEMENT, was " + eventName(event));
        }
        if (text == null || entityBornElementsPossible()) {
            return OptionalInt.empty();
        }
        Location location = getLocation();
        int line = location.getLineNumber();
        int column = location.getColumnNumber();
        int[] starts = lineStarts();
        if (line < 1 || column < 2) {
            throw notLocated(line, column);
        }
        if (line > starts.length) {
            if (prefixOnly) {
                return OptionalInt.empty();
            }
            throw notLocated(line, column);
        }
        int close = starts[line - 1] + column - 2;
        int lineEnd = line < starts.length ? starts[line] : text.length();
        if (prefixOnly && close >= text.length()) {
            return OptionalInt.empty();
        }
        if (close >= lineEnd || text.charAt(close) != '>') {
            throw notLocated(line, column);
        }
        for (int i = close - 1; i >= 0; i--) {
            if (text.charAt(i) == '<') {
                return OptionalInt.of(lineOf(starts, i));
            }
        }
        throw notLocated(line, column);
    }

    private boolean entityBornElementsPossible() {
        return markupEntityDeclared
                && Boolean.TRUE.equals(getProperty(XMLInputFactory.SUPPORT_DTD))
                && Boolean.TRUE.equals(getProperty(XMLInputFactory.IS_REPLACING_ENTITY_REFERENCES));
    }

    private void observeEntityDeclarations() {
        if (getProperty(ENTITIES_PROPERTY) instanceof List<?> declarations) {
            for (Object declaration : declarations) {
                if (declaration instanceof EntityDeclaration entity
                        && entity.getReplacementText() != null
                        && entity.getReplacementText().indexOf('<') >= 0) {
                    markupEntityDeclared = true;
                }
            }
        }
    }

    private int[] lineStarts() {
        if (lineStarts == null) {
            lineStarts = indexLines(text, "1.1".equals(getVersion()));
        }
        return lineStarts;
    }

    /**
     * Offsets at which each line begins. XML 1.0 breaks lines at CR LF, CR and LF; XML 1.1 also
     * at NEL, LS and CR NEL (XML 1.1 section 2.11), each counting once.
     */
    static int[] indexLines(CharSequence text, boolean xml11) {
        int[] starts = new int[16];
        int count = 1;
        int length = text.length();
        for (int i = 0; i < length; i++) {
            char c = text.charAt(i);
            boolean lineBreak;
            if (c == '\r') {
                if (i + 1 < length && (text.charAt(i + 1) == '\n' || (xml11 && text.charAt(i + 1) == '\u0085'))) {
                    i++;
                }
                lineBreak = true;
            } else {
                lineBreak = c == '\n' || (xml11 && (c == '\u0085' || c == '\u2028'));
            }
            if (lineBreak) {
                if (count == starts.length) {
                    starts = Arrays.copyOf(starts, count * 2);
                }
                starts[count++] = i + 1;
            }
        }
        return Arrays.copyOf(starts, count);
    }

    private static int lineOf(int[] starts, int offset) {
        int found = Arrays.binarySearch(starts, offset);
        return found >= 0 ? found + 1 : -found - 1;
    }

    /** The text the parser reads, or only the part it reads before a rejected byte. */
    private record Decoded(String text, boolean prefixOnly) {
    }

    /**
     * The text the JDK parser reads from {@code content}, or {@code null} when the charset is
     * unknown. For a strict charset, a rejected sequence ends the text there: what precedes it
     * is what the parser decoded before it failed.
     */
    private static Decoded decodeAsParser(XMLInputFactory factory, byte[] content) throws XMLStreamException {
        XMLStreamReader probe = factory.createXMLStreamReader(new ByteArrayInputStream(content));
        String encoding;
        try {
            encoding = probe.getEncoding();
        } finally {
            probe.close();
        }
        Charset charset;
        try {
            charset = encoding == null ? StandardCharsets.UTF_8 : Charset.forName(encoding);
        } catch (IllegalCharsetNameException | UnsupportedCharsetException unknown) {
            return null;
        }
        // The parser consumes a UTF-8 byte-order mark before it applies a declared encoding.
        int offset = content.length >= 3
                && (content[0] & 0xFF) == 0xEF && (content[1] & 0xFF) == 0xBB && (content[2] & 0xFF) == 0xBF
                ? 3 : 0;
        CodingErrorAction action = STRICT_CHARSETS.contains(charset.name())
                ? CodingErrorAction.REPORT
                : CodingErrorAction.REPLACE;
        CharsetDecoder decoder = charset.newDecoder()
                .onMalformedInput(action)
                .onUnmappableCharacter(action);
        ByteBuffer in = ByteBuffer.wrap(content, offset, content.length - offset);
        CharBuffer out = CharBuffer.allocate(
                (int) Math.ceil((content.length - offset) * (double) decoder.maxCharsPerByte()) + 1);
        CoderResult result = decoder.decode(in, out, true);
        if (!result.isError()) {
            result = decoder.flush(out);
        }
        if (result.isOverflow()) {
            throw new IllegalStateException("decode buffer sized from maxCharsPerByte overflowed");
        }
        boolean prefixOnly = result.isError();
        String decoded = out.flip().toString();
        // UTF-16BE/LE (and UTF-32) decoders keep the byte-order mark the parser skips.
        if (offset == 0 && !decoded.isEmpty() && decoded.charAt(0) == '\uFEFF' && charset.name().startsWith("UTF-")) {
            decoded = decoded.substring(1);
        }
        return new Decoded(decoded, prefixOnly);
    }

    private static XMLStreamException notLocated(int line, int column) {
        return new XMLStreamException("xml start tag not located at " + line + ":" + column);
    }

    private static String eventName(int event) {
        return switch (event) {
            case XMLStreamConstants.START_ELEMENT -> "START_ELEMENT";
            case XMLStreamConstants.END_ELEMENT -> "END_ELEMENT";
            case XMLStreamConstants.PROCESSING_INSTRUCTION -> "PROCESSING_INSTRUCTION";
            case XMLStreamConstants.CHARACTERS -> "CHARACTERS";
            case XMLStreamConstants.COMMENT -> "COMMENT";
            case XMLStreamConstants.SPACE -> "SPACE";
            case XMLStreamConstants.START_DOCUMENT -> "START_DOCUMENT";
            case XMLStreamConstants.END_DOCUMENT -> "END_DOCUMENT";
            case XMLStreamConstants.ENTITY_REFERENCE -> "ENTITY_REFERENCE";
            case XMLStreamConstants.ATTRIBUTE -> "ATTRIBUTE";
            case XMLStreamConstants.DTD -> "DTD";
            case XMLStreamConstants.CDATA -> "CDATA";
            case XMLStreamConstants.NAMESPACE -> "NAMESPACE";
            case XMLStreamConstants.NOTATION_DECLARATION -> "NOTATION_DECLARATION";
            case XMLStreamConstants.ENTITY_DECLARATION -> "ENTITY_DECLARATION";
            default -> "event " + event;
        };
    }
}
