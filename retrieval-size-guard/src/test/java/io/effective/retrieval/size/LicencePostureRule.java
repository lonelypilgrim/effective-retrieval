package io.effective.retrieval.size;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure, I/O-free predicates behind feature 360's licence-posture guard (ROADMAP #226).
 *
 * <p><strong>Why the rules live outside the guard.</strong> {@link LicencePostureGuardTest} reads
 * the real reactor and therefore only runs in the {@code hot-class-size-ratchet} execution, which
 * supplies {@code er.reactor.root}. A rule that can only be exercised there can only be exercised
 * on inputs that happen to exist — so its negative cases would live nowhere but the sabotage log,
 * and would disappear the moment the tree changed. Everything here takes a String and returns an
 * answer, so {@link LicencePostureRuleTest} can hold the mutations the tree does not contain.
 *
 * <p><strong>Comment stripping is applied to every POM read, and it bites in both directions.</strong>
 * Maven ignores XML comments, so an assertion made against raw POM text asks a different question
 * from the one the build answers. Feature 323 shipped the false-pass direction (a commented-out
 * setting satisfying a raw-text grep); {@code HotClassSizeGuardShapeTest} was itself first broken by
 * the false-failure direction, where a comment explaining a ban contained the banned token.
 */
final class LicencePostureRule {

    private static final Pattern XML_COMMENT = Pattern.compile("<!--.*?-->", Pattern.DOTALL);

    /** The canonical Apache-2.0 name, exactly as the root POM must spell it. */
    static final String APACHE_NAME = "Apache License, Version 2.0";

    /** The canonical URL, exactly as the root POM must spell it. */
    static final String APACHE_URL = "https://www.apache.org/licenses/LICENSE-2.0.txt";

    private LicencePostureRule() {}

    static String stripXmlComments(String xml) {
        return XML_COMMENT.matcher(xml).replaceAll("");
    }

    /**
     * True when the POM contains a {@code <licenses} ELEMENT — open, closed or self-closing.
     *
     * <p>Deliberately not "contains a {@code <license>} child". An empty {@code <licenses/>} in a
     * child POM <em>overrides</em> the inherited value and wipes the grant for that module, while a
     * child-count check stays green. The plan gate found this; it is the whole reason L3b is phrased
     * as an element test.
     */
    static boolean declaresLicencesElement(String pomXml) {
        String stripped = stripXmlComments(pomXml);
        return LICENCES_ELEMENT.matcher(stripped).find();
    }

    /**
     * Matches the opening or self-closing {@code <licenses>} tag WITH OR WITHOUT ATTRIBUTES.
     *
     * <p>The attribute case is not hypothetical and was missed by the first version, whose pattern
     * allowed only whitespace before the closing bracket. Maven's own merge control is an
     * attribute:
     * {@code <licenses combine.self="override"/>} in a child wipes the inherited declaration and
     * publishes no grant for that module — and it was invisible to the first regex, to a
     * {@code <license>} child count, and to a reader skimming the POM. It is the most idiomatic way
     * to commit exactly the defect L3b exists to catch.
     */
    private static final Pattern LICENCES_ELEMENT = Pattern.compile("<licenses(\\s[^>]*)?/?>");

    /** The {@code <license>} entries of a POM, in document order. */
    static List<Licence> licences(String pomXml) {
        List<Licence> out = new ArrayList<>();
        Matcher m = Pattern.compile("<license>(.*?)</license>", Pattern.DOTALL)
                .matcher(stripXmlComments(pomXml));
        while (m.find()) {
            String body = m.group(1);
            out.add(new Licence(
                    tag(body, "name").orElse(""),
                    tag(body, "url").orElse(""),
                    tag(body, "distribution").orElse("")));
        }
        return out;
    }

    /** The artifactId a POM's {@code <parent>} block names, if it has one. */
    static Optional<String> parentArtifactId(String pomXml) {
        Matcher parent = Pattern.compile("<parent>(.*?)</parent>", Pattern.DOTALL)
                .matcher(stripXmlComments(pomXml));
        return parent.find() ? tag(parent.group(1), "artifactId") : Optional.empty();
    }

    /**
     * The FULL parent coordinate as {@code groupId:artifactId:version}, or empty if there is no
     * {@code <parent>} block. Missing sub-elements are rendered as {@code <none>} so a partial
     * block is visible rather than silently matching.
     *
     * <p>The artifactId alone is not an inheritance check: a child naming the right artifactId with
     * a wrong groupId or version resolves a DIFFERENT parent — or none — and publishes no grant,
     * while an artifactId-only comparison stays green. Found by the diff gate.
     */
    static Optional<String> parentCoordinate(String pomXml) {
        Matcher parent = Pattern.compile("<parent>(.*?)</parent>", Pattern.DOTALL)
                .matcher(stripXmlComments(pomXml));
        if (!parent.find()) {
            return Optional.empty();
        }
        String block = parent.group(1);
        return Optional.of(tag(block, "groupId").orElse("<none>") + ":"
                + tag(block, "artifactId").orElse("<none>") + ":"
                + tag(block, "version").orElse("<none>"));
    }

    /**
     * The markdown table that follows {@code marker} in a document: the marker line, then every
     * consecutive line starting with {@code |}.
     *
     * <p>Used by M5. Extracting the table and comparing it whole is not the same claim as
     * "the document CONTAINS the render": a containment check passes on a correct table sitting
     * beside a second, conflicting one, or with extra rows appended after it. Found by the diff
     * gate.
     */
    static Optional<String> tableAfter(String document, String marker) {
        int at = document.indexOf(marker);
        if (at < 0) {
            return Optional.empty();
        }
        String[] lines = document.substring(at + marker.length()).split("\n", -1);
        StringBuilder table = new StringBuilder();
        boolean started = false;
        for (String line : lines) {
            if (line.startsWith("|")) {
                started = true;
                table.append(line).append('\n');
            } else if (started) {
                break;
            } else if (!line.isBlank()) {
                return Optional.of("");
            }
        }
        return Optional.of(table.toString());
    }

    /** The value of a {@code <properties>} entry, e.g. {@code javaparser.version}. */
    static Optional<String> property(String pomXml, String name) {
        return tag(stripXmlComments(pomXml), name);
    }

    /** The {@code <module>} entries of an aggregator POM, in declaration order. */
    static List<String> modules(String pomXml) {
        String stripped = stripXmlComments(pomXml);
        Matcher block = Pattern.compile("<modules>(.*?)</modules>", Pattern.DOTALL).matcher(stripped);
        List<String> out = new ArrayList<>();
        if (!block.find()) {
            return out;
        }
        Matcher module = Pattern.compile("<module>(.*?)</module>").matcher(block.group(1));
        while (module.find()) {
            out.add(module.group(1).trim());
        }
        return out;
    }

    /**
     * Does a document assert every one of {@code required}, ignoring line wrapping?
     *
     * <p>Returns the phrases that are <em>missing</em>, so a caller can name them. Markdown wraps at
     * 100 columns here, so a phrase spanning a newline must still count: whitespace in the haystack
     * is collapsed before matching, and so is whitespace in the needle.
     */
    static List<String> missingPhrases(String document, List<String> required) {
        String flat = collapse(document);
        List<String> missing = new ArrayList<>();
        for (String phrase : required) {
            if (!flat.contains(collapse(phrase))) {
                missing.add(phrase);
            }
        }
        return missing;
    }

    static String collapse(String text) {
        return text.replaceAll("\\s+", " ").trim();
    }

    /**
     * The reactor root, from {@code er.reactor.root}.
     *
     * <p>Lives HERE, in the shared rule class, so neither guard depends on the other. The first
     * version had {@code ModelLicenceGateTest} call {@code LicencePostureGuardTest.root()}, which
     * made deleting either guard a COMPILATION error — and a compilation error is not the same
     * event as the shape test catching the deletion. The registration proof reported RED for the
     * wrong reason until the coupling was removed.
     *
     * <p>An absent value is a hard failure naming the property, NEVER a fallback to the working
     * directory: a wrong root resolves to missing files and the guard would report about the wrong
     * tree.
     */
    static java.nio.file.Path reactorRoot() {
        String configured = System.getProperty("er.reactor.root");
        if (configured == null || configured.isBlank()) {
            throw new IllegalStateException(
                    "er.reactor.root is not set. The licence-posture guards read the real reactor "
                            + "tree, so an absent root is a hard failure and never a fallback to "
                            + "the working directory. It is supplied by the hot-class-size-ratchet "
                            + "execution in retrieval-size-guard/pom.xml.");
        }
        return java.nio.file.Path.of(configured).toAbsolutePath().normalize();
    }

    private static Optional<String> tag(String xml, String name) {
        Matcher m = Pattern.compile("<" + Pattern.quote(name) + ">(.*?)</" + Pattern.quote(name) + ">",
                        Pattern.DOTALL)
                .matcher(xml);
        return m.find() ? Optional.of(m.group(1).trim()) : Optional.empty();
    }

    record Licence(String name, String url, String distribution) {}
}
