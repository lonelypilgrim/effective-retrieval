package io.effective.retrieval.coverage;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;

/**
 * A parsed JaCoCo {@code report-aggregate} document: the reactor-wide coverage of every class,
 * keyed by the VM name the report itself emits.
 *
 * <p><b>The trap this class exists to avoid.</b> {@code report-aggregate} nests each contributing
 * module's packages under its own {@code <group>} element. A reader that only walks top-level
 * {@code <package>} children finds <b>zero</b> classes — and a guard built on it would pass
 * vacuously on every build, which is precisely the quiet-degradation failure feature 322 measured
 * (BUILD SUCCESS, zero groups). {@link #classes()} therefore descends through groups, and
 * {@link #groupNames()} is published so the caller can prove it actually read a reactor.
 */
public final class AggregateCoverageReport {

    /** The coverage counters this guard understands. JaCoCo emits several more; these are the two the floor uses. */
    public enum Counter {
        LINE,
        BRANCH
    }

    /** One class element's coverage for one counter. */
    public record ClassCounter(String className, Counter counter, int missed, int covered) {

        public int total() {
            return missed + covered;
        }

        /**
         * The covered ratio, or empty when the counter has no code at all.
         *
         * <p>An empty ratio is <b>not</b> zero coverage. Measured against the real aggregate, JaCoCo
         * emits <b>no</b> present-but-zero counters at all: a counter with no code has no element,
         * and 62 class elements have no LINE element while 533 have no BRANCH element. This branch
         * therefore guards a shape JaCoCo does not currently produce — kept as defence, because the
         * alternative reading of {@code 0/0} is {@code 0.0}, which would false-fail every one of
         * them if the format ever changed (spec FR-004a).
         */
        public Optional<Double> ratio() {
            return total() == 0 ? Optional.empty() : Optional.of((double) covered / total());
        }
    }

    private final List<String> groupNames;
    private final Map<String, Map<Counter, ClassCounter>> byClass;

    private AggregateCoverageReport(List<String> groupNames, Map<String, Map<Counter, ClassCounter>> byClass) {
        this.groupNames = List.copyOf(groupNames);
        // Collections.unmodifiableMap over a LinkedHashMap, NOT Map.copyOf: Map.copyOf gives an
        // immutable map with UNSPECIFIED iteration order, which silently discarded document order
        // here. The suite caught it by failing on a later run after passing on an earlier one —
        // and the cost is not cosmetic: it would have made every failure report's line order vary
        // run to run, so no two failures could be diffed.
        this.byClass = Collections.unmodifiableMap(new LinkedHashMap<>(byClass));
    }

    /** Parses the aggregate report at {@code path}. */
    public static AggregateCoverageReport parse(Path path) throws IOException, SAXException {
        try (InputStream in = Files.newInputStream(path)) {
            return parse(in);
        }
    }

    /** Parses an aggregate report from a stream. */
    public static AggregateCoverageReport parse(InputStream in) throws IOException, SAXException {
        Document document = newSecureBuilder().parse(in);
        Element report = document.getDocumentElement();

        List<String> groups = new ArrayList<>();
        for (Element group : childElements(report, "group")) {
            groups.add(group.getAttribute("name"));
        }

        Map<String, Map<Counter, ClassCounter>> classes = new LinkedHashMap<>();
        collectPackages(report, classes);
        for (Element group : childElements(report, "group")) {
            collectPackages(group, classes);
        }
        return new AggregateCoverageReport(groups, classes);
    }

    /**
     * A {@link DocumentBuilder} that resolves no external entities and loads no external DTD.
     *
     * <p>The input is local build output, so this is defence in depth rather than a threat
     * response — which is exactly why the setting had to be <b>chosen</b> rather than copied from
     * the usual hardening recipe. That recipe starts with {@code disallow-doctype-decl}, and a real
     * JaCoCo report opens with {@code <!DOCTYPE report PUBLIC "-//JACOCO//DTD Report 1.1//EN" …>}:
     * the first run with it enabled rejected the guard's own input with a {@code SAXParseException}
     * at line 1, column 65. Refusing the declaration is not what protects anything here — refusing
     * to <i>resolve</i> anything it points at is, and that is what these four settings do.
     */
    private static DocumentBuilder newSecureBuilder() {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        try {
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            return factory.newDocumentBuilder();
        } catch (ParserConfigurationException e) {
            throw new IllegalStateException("XML parser refused the hardened configuration", e);
        }
    }

    private static void collectPackages(Element parent, Map<String, Map<Counter, ClassCounter>> out) {
        for (Element pkg : childElements(parent, "package")) {
            for (Element cls : childElements(pkg, "class")) {
                String name = cls.getAttribute("name");
                Map<Counter, ClassCounter> counters =
                        out.computeIfAbsent(name, unused -> new LinkedHashMap<>());
                for (Element counter : childElements(cls, "counter")) {
                    Counter type;
                    try {
                        type = Counter.valueOf(counter.getAttribute("type"));
                    } catch (IllegalArgumentException notOneOfOurs) {
                        continue;
                    }
                    int missed = Integer.parseInt(counter.getAttribute("missed"));
                    int covered = Integer.parseInt(counter.getAttribute("covered"));
                    // A class name can appear under more than one group when two modules ship the
                    // same coordinates; sum rather than overwrite so neither contribution is lost.
                    counters.merge(
                            type,
                            new ClassCounter(name, type, missed, covered),
                            (a, b) -> new ClassCounter(
                                    name, type, a.missed() + b.missed(), a.covered() + b.covered()));
                }
            }
        }
    }

    private static List<Element> childElements(Element parent, String tag) {
        List<Element> found = new ArrayList<>();
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node child = children.item(i);
            if (child.getNodeType() == Node.ELEMENT_NODE && tag.equals(child.getNodeName())) {
                found.add((Element) child);
            }
        }
        return found;
    }

    /** The {@code <group name>} values, in document order. These are Maven artifactIds. */
    public List<String> groupNames() {
        return groupNames;
    }

    /** Every class element's VM name, in document order. */
    public Set<String> classNames() {
        return new LinkedHashSet<>(byClass.keySet());
    }

    /** The number of class elements read — published so a caller can prove it read a reactor. */
    public int classElementCount() {
        return byClass.size();
    }

    /** The counter for one class, or empty when the class or the counter is absent. */
    public Optional<ClassCounter> counter(String className, Counter counter) {
        Map<Counter, ClassCounter> counters = byClass.get(className);
        return counters == null ? Optional.empty() : Optional.ofNullable(counters.get(counter));
    }

    /** Every (class, counter) pair present in the report, in document order. */
    public List<ClassCounter> classes() {
        List<ClassCounter> all = new ArrayList<>();
        byClass.values().forEach(counters -> all.addAll(counters.values()));
        return all;
    }
}
