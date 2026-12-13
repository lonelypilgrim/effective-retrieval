package io.effective.retrieval.plugin.xmlfallback;

import io.effective.retrieval.core.api.plugin.sdk.SecretValueRedactor;
import io.effective.retrieval.core.api.plugin.sdk.XmlStartTagLines;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;

/**
 * Feature 294 (FR-016) — private XXE-hardened StAX loop that captures tag/attribute/direct-text per element,
 * applies empty-wrapper skip, ordinal assignment, and early-abort at the mint cap.
 */
final class XmlFallbackElementReader {

    record ElementRecord(
            String tag,
            String path,
            int ordinal,
            int startLine,
            int endLine,
            List<String> attributeNames,
            Map<String, String> attributes,
            String text) {
    }

    record ParseOutcome(List<ElementRecord> minted, boolean capReached) {
    }

    ParseOutcome parse(byte[] content, int cap, List<Pattern> redactPatterns) throws XMLStreamException {
        XMLInputFactory factory = XMLInputFactory.newInstance();
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        // Feature 504: read through the SDK so an element starts on its start tag's '<' line,
        // not on the line of its '>' (the StAX position after START_ELEMENT).
        XmlStartTagLines reader = XmlStartTagLines.open(factory, content);
        try {
            Deque<ElementFrame> stack = new ArrayDeque<>();
            Map<String, Integer> ordinals = new LinkedHashMap<>();
            List<ElementRecord> minted = new ArrayList<>();
            boolean capReached = false;
            while (reader.hasNext() && !capReached) {
                int event = reader.next();
                switch (event) {
                    case XMLStreamConstants.START_ELEMENT -> {
                        String localName = reader.getLocalName();
                        int line = reader.startLine().orElse(reader.getLocation().getLineNumber());
                        List<String> attrNames = new ArrayList<>();
                        Map<String, String> attrValues = new LinkedHashMap<>();
                        for (int i = 0; i < reader.getAttributeCount(); i++) {
                            String attrName = reader.getAttributeLocalName(i);
                            String rawValue = reader.getAttributeValue(i);
                            attrNames.add(attrName);
                            attrValues.put(attrName,
                                    SecretValueRedactor.scrub(attrName, rawValue, redactPatterns));
                        }
                        stack.push(new ElementFrame(localName, line, attrNames, attrValues, new StringBuilder()));
                        String path = currentPath(stack);
                        ordinals.merge(path, 1, Integer::sum);
                    }
                    case XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA -> {
                        if (!stack.isEmpty() && !reader.isWhiteSpace()) {
                            stack.peek().textBuilder.append(reader.getText());
                        }
                    }
                    case XMLStreamConstants.END_ELEMENT -> {
                        if (stack.isEmpty()) {
                            continue;
                        }
                        ElementFrame frame = stack.pop();
                        String path = currentPath(stack) + "/" + frame.localName;
                        int ordinal = ordinals.getOrDefault(path, 1);
                        String scrubbedText = SecretValueRedactor.scrub(
                                frame.localName, frame.textBuilder.toString(), redactPatterns);
                        boolean emptyWrapper = frame.attributeNames.isEmpty()
                                && scrubbedText.isBlank();
                        if (!emptyWrapper) {
                            minted.add(new ElementRecord(frame.localName, path, ordinal,
                                    frame.startLine, reader.getLocation().getLineNumber(),
                                    List.copyOf(frame.attributeNames),
                                    Map.copyOf(frame.attributeValues),
                                    scrubbedText));
                            if (minted.size() >= cap) {
                                capReached = true;
                            }
                        }
                    }
                    default -> {
                        // comments, PI, DOCTYPE ignored
                    }
                }
            }
            return new ParseOutcome(List.copyOf(minted), capReached);
        } finally {
            reader.close();
        }
    }

    private static String currentPath(Deque<ElementFrame> stack) {
        if (stack.isEmpty()) {
            return "";
        }
        List<String> names = new ArrayList<>(stack.size());
        for (ElementFrame frame : stack) {
            names.add(frame.localName);
        }
        java.util.Collections.reverse(names);
        return "/" + String.join("/", names);
    }

    private static final class ElementFrame {
        private final String localName;
        private final int startLine;
        private final List<String> attributeNames;
        private final Map<String, String> attributeValues;
        private final StringBuilder textBuilder;

        private ElementFrame(String localName, int startLine, List<String> attributeNames,
                Map<String, String> attributeValues, StringBuilder textBuilder) {
            this.localName = localName;
            this.startLine = startLine;
            this.attributeNames = attributeNames;
            this.attributeValues = attributeValues;
            this.textBuilder = textBuilder;
        }
    }
}
