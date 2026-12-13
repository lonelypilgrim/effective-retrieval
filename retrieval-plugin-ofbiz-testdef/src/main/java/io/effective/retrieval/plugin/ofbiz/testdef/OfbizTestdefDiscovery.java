package io.effective.retrieval.plugin.ofbiz.testdef;

import io.effective.retrieval.core.api.plugin.sdk.XmlStartTagLines;
import java.io.IOException;
import java.io.StringReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Predicate;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

/**
 * Feature 259 lane (b) — discovers OFBiz {@code testdef/*.xml} suite files and extracts their
 * {@code <junit-test-suite class-name="X"/>} references. Mirrors {@code OfbizEntityDiscovery}: a
 * {@code Files.walk} glob (path ends with {@code testdef/<name>.xml}), a {@code /target/} exclusion, an
 * {@code accept} predicate, a root-element sniff (root localName must be {@code test-suite}), and a
 * lexicographic sort. Empty discovery → empty list (the activation/inertness gate keystone).
 *
 * <p>XXE-safe StAX: {@code SUPPORT_DTD=true} (real testdef files reference
 * {@code https://ofbiz.apache.org/dtds/test-suite.xsd}) + {@code IS_SUPPORTING_EXTERNAL_ENTITIES=false}
 * (external entities are NEVER resolved/fetched). A malformed/unparseable file yields a
 * {@link ParseFailure} and is skipped; the index is never aborted (FR-019).
 */
final class OfbizTestdefDiscovery {

    private OfbizTestdefDiscovery() {
    }

    static TestdefModel discover(Path projectRoot, Predicate<String> accept) {
        if (projectRoot == null || !Files.isDirectory(projectRoot)) {
            return TestdefModel.empty();
        }
        List<Path> files = discoverFiles(projectRoot, accept);
        if (files.isEmpty()) {
            return TestdefModel.empty();
        }
        List<SuiteReference> references = new ArrayList<>();
        List<ParseFailure> failures = new ArrayList<>();
        for (Path file : files) {
            String relative = relativize(projectRoot, file);
            try {
                String xml = Files.readString(file, StandardCharsets.UTF_8);
                parseSuite(relative, xml, references, failures);
            } catch (IOException ex) {
                failures.add(new ParseFailure(relative, "read failed"));
            }
        }
        return new TestdefModel(List.copyOf(references), List.copyOf(failures));
    }

    private static List<Path> discoverFiles(Path projectRoot, Predicate<String> accept) {
        try (var stream = Files.walk(projectRoot)) {
            return stream.filter(Files::isRegularFile)
                    .filter(path -> isTestdefXml(relativize(projectRoot, path)))
                    .filter(path -> {
                        String rel = relativize(projectRoot, path);
                        return !rel.contains("/target/") && !rel.startsWith("target/");
                    })
                    .filter(path -> accept.test(relativize(projectRoot, path)))
                    .filter(OfbizTestdefDiscovery::sniffsAsTestSuite)
                    .sorted(Comparator.comparing(path -> relativize(projectRoot, path)))
                    .toList();
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    /** A file under a {@code testdef/} directory ending in {@code .xml}. */
    private static boolean isTestdefXml(String relative) {
        if (!relative.endsWith(".xml")) {
            return false;
        }
        return relative.equals("testdef/" + fileName(relative))
                || relative.contains("/testdef/")
                || relative.startsWith("testdef/");
    }

    private static String fileName(String relative) {
        int slash = relative.lastIndexOf('/');
        return slash < 0 ? relative : relative.substring(slash + 1);
    }

    private static boolean sniffsAsTestSuite(Path file) {
        try {
            String xml = Files.readString(file, StandardCharsets.UTF_8);
            XMLStreamReader reader = safeReader(xml);
            try {
                while (reader.hasNext()) {
                    if (reader.next() == XMLStreamConstants.START_ELEMENT) {
                        return "test-suite".equals(reader.getLocalName());
                    }
                }
            } finally {
                reader.close();
            }
        } catch (IOException | XMLStreamException | RuntimeException ex) {
            return false;
        }
        return false;
    }

    /**
     * Parse a {@code <test-suite>} document, collecting every {@code <junit-test-suite class-name="X"/>}
     * with its 1-based element line. Commented-out elements never reach StAX START_ELEMENT events, so they
     * are naturally skipped. A malformed document → a {@link ParseFailure} (no partial references).
     */
    private static void parseSuite(String relative, String xml, List<SuiteReference> references,
            List<ParseFailure> failures) {
        List<SuiteReference> local = new ArrayList<>();
        try {
            // Feature 504: the SDK wrapper gives the start tag's '<' line. With SUPPORT_DTD on, a DTD
            // declaring a markup entity makes startLine() empty and the tag-end line is kept (FR-010).
            XmlStartTagLines reader = XmlStartTagLines.open(safeFactory(), xml);
            try {
                while (reader.hasNext()) {
                    if (reader.next() == XMLStreamConstants.START_ELEMENT
                            && "junit-test-suite".equals(reader.getLocalName())) {
                        String className = reader.getAttributeValue(null, "class-name");
                        int tagEndLine = reader.getLocation().getLineNumber();
                        int line = reader.startLine().orElse(tagEndLine);
                        if (className != null && !className.isBlank()) {
                            local.add(new SuiteReference(relative, className.trim(), line, tagEndLine));
                        }
                    }
                }
            } finally {
                reader.close();
            }
        } catch (XMLStreamException | RuntimeException ex) {
            failures.add(new ParseFailure(relative, "syntax error"));
            return;
        }
        references.addAll(local);
    }

    private static XMLStreamReader safeReader(String xml) throws XMLStreamException {
        return safeFactory().createXMLStreamReader(new StringReader(xml));
    }

    private static XMLInputFactory safeFactory() {
        XMLInputFactory factory = XMLInputFactory.newFactory();
        // XXE-safe: testdef files reference a remote .xsd via DOCTYPE in some corpora, so the DOCTYPE is
        // TOLERATED (SUPPORT_DTD=true) — but external entities are NEVER resolved or fetched
        // (IS_SUPPORTING_EXTERNAL_ENTITIES=false), so a `<!ENTITY x SYSTEM "file:///…">` reference is
        // never inlined.
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, true);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        return factory;
    }

    private static String relativize(Path projectRoot, Path path) {
        return projectRoot.relativize(path).toString().replace('\\', '/');
    }

    /**
     * One {@code <junit-test-suite class-name>} reference + its source file. {@code line} is the start
     * tag's opening {@code <} line (evidence); {@code tagEndLine} is the line of its {@code >}, which
     * the suite id keeps (feature 504 FR-006).
     */
    record SuiteReference(String sourcePath, String className, int line, int tagEndLine) {
    }

    /** A testdef file that could not be parsed (read or syntax failure). */
    record ParseFailure(String sourcePath, String detail) {
    }

    /** The discovered testdef model: suite references + parse failures. Empty when nothing discovered. */
    record TestdefModel(List<SuiteReference> references, List<ParseFailure> failures) {
        static TestdefModel empty() {
            return new TestdefModel(List.of(), List.of());
        }

        boolean isEmpty() {
            return references.isEmpty() && failures.isEmpty();
        }
    }
}
