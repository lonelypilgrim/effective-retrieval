package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ProjectProfile;
import com.github.javaparser.ParserConfiguration;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;

/**
 * Feature 490 (T013): writes a small Java project, extracts its artifacts with the real artifact extractor and runs
 * {@link JavaTypeReferenceLinkExtractor} over them, so every assertion sees pipeline output, not hand-built links.
 * The fixture source is the behaviour under test.
 */
final class ReferencesTypeFixtures {

    static final String TARGET = "java.class:t.Target";

    /** The shared target: a constant, a static factory and a default constructor. */
    static final String TARGET_SOURCE = """
            package t;

            public class Target {
                public static final int CONST = 1;

                public static Target of() {
                    return null;
                }
            }
            """;

    private ReferencesTypeFixtures() {
    }

    /**
     * One emitted link, flattened for exact comparison. Feature 492: {@code members} and {@code defaultWalk} are part
     * of every row, so a member dropped from the fold or a wrong walk marking fails every exact assertion.
     */
    record Row(String source, String target, List<String> sites, int count, boolean importOnly,
            Confidence confidence, int line, List<String> members, String defaultWalk) {
        @Override
        public String toString() {
            return source + " -> " + target + " " + sites + " n=" + count + (importOnly ? " importOnly" : "") + " "
                    + confidence + " @" + line + " m=" + members + " " + defaultWalk;
        }
    }

    record Result(List<Link> links, LinkContext context, List<Artifact> artifacts) {

        List<Row> rows() {
            List<Row> rows = new ArrayList<>();
            for (Link link : links) {
                @SuppressWarnings("unchecked")
                List<String> sites = (List<String>) link.fields().get("sites");
                @SuppressWarnings("unchecked")
                List<String> members = (List<String>) link.fields().get("members");
                rows.add(new Row(link.sourceId(), link.targetId(), sites, (Integer) link.fields().get("count"),
                        (Boolean) link.fields().get("importOnly"), link.confidence(),
                        link.evidence().getFirst().lineStart(), members, (String) link.fields().get("defaultWalk")));
            }
            return rows;
        }

        List<String> lines() {
            return rows().stream().map(Row::toString).sorted().toList();
        }

        Link link(String source, String target) {
            return JavaCallLinkTestFixtures.link(links, source, target);
        }

        /** The refusal counts by reason, all three present; zeros when no refusal diagnostic was emitted. */
        Map<String, Integer> refused() {
            Map<String, Integer> counts = new LinkedHashMap<>(Map.of("ambiguous", 0, "external", 0, "unresolved", 0));
            diagnostic(JavaTypeReferenceLinkExtractor.REFUSED).ifPresent(diagnostic -> counts.keySet()
                    .forEach(reason -> counts.put(reason, (Integer) diagnostic.details().get(reason))));
            return counts;
        }

        int obscured() {
            return diagnostic(JavaTypeReferenceLinkExtractor.OBSCURED)
                    .map(diagnostic -> (Integer) diagnostic.details().get("count")).orElse(0);
        }

        java.util.Optional<Diagnostic> diagnostic(String code) {
            return context.diagnostics().stream().filter(diagnostic -> diagnostic.code().equals(code)).findFirst();
        }

        /** The resolution keys recorded for {@code relativePath} (under src/main/java). */
        Set<String> keys(String relativePath) {
            return context.consultedResolutionKeysByFile().getOrDefault("src/main/java/" + relativePath, Set.of());
        }
    }

    /** The setting on, plus the shared target. {@code pathAndSource}: path under src/main/java, then source, ... */
    static Result on(Path project, String... pathAndSource) throws IOException {
        List<String> all = new ArrayList<>(List.of("t/Target.java", TARGET_SOURCE));
        all.addAll(List.of(pathAndSource));
        return run(project, "on", all.toArray(String[]::new));
    }

    /** {@code setting} is the raw referencesType value, or {@code null} for no key at all. */
    static Result run(Path project, Object setting, String... pathAndSource) throws IOException {
        return run(project, setting, null, JavaCallLinkTestFixtures::linkContext, pathAndSource);
    }

    /**
     * The setting on, with artifacts and links both parsed at {@code major}. The artifact extractor's standalone
     * path parses at 17, which drops a file with a switch or record pattern before any link can attach to it; at
     * indexing time both extractors share the resolved level (diff gate: S15 is reachable from Java 21).
     */
    static Result onAtLevel(Path project, int major, String... pathAndSource) throws IOException {
        List<String> all = new ArrayList<>(List.of("t/Target.java", TARGET_SOURCE));
        all.addAll(List.of(pathAndSource));
        return run(project, "on", major, JavaCallLinkTestFixtures::linkContext, all.toArray(String[]::new));
    }

    /** The setting on, extracted through the {@link LinkContext} {@code contextFactory} builds. */
    static Result onWithContext(Path project, BiFunction<ProjectProfile, List<Artifact>, LinkContext> contextFactory,
            String... pathAndSource) throws IOException {
        List<String> all = new ArrayList<>(List.of("t/Target.java", TARGET_SOURCE));
        all.addAll(List.of(pathAndSource));
        return run(project, "on", null, contextFactory, all.toArray(String[]::new));
    }

    private static Result run(Path project, Object setting, Integer major,
            BiFunction<ProjectProfile, List<Artifact>, LinkContext> contextFactory, String... pathAndSource)
            throws IOException {
        for (int i = 0; i < pathAndSource.length; i += 2) {
            JavaCallLinkTestFixtures.write(project, "src/main/java/" + pathAndSource[i], pathAndSource[i + 1]);
        }
        Map<String, Object> javaSource = new LinkedHashMap<>();
        if (setting != null) {
            javaSource.put("referencesType", setting);
        }
        Map<String, Object> pluginSettings = new LinkedHashMap<>();
        pluginSettings.put("java-source", javaSource);
        if (major != null) {
            pluginSettings.put("java-parse", Map.of("languageLevel", String.valueOf(major)));
        }
        ProjectProfile profile = new ProjectProfile("test", project, List.of(), List.of("target/**"),
                pluginSettings, List.of(), Map.of("java", List.of("src/main/java")), "test-generation");
        List<Artifact> artifacts = major == null
                ? JavaCallLinkTestFixtures.artifacts(project, profile).artifacts()
                : new JavaSourceArtifactExtractor(new JavaSourceRootResolver(), new ParserConfiguration()
                        .setLanguageLevel(ParserConfiguration.LanguageLevel.valueOf("JAVA_" + major)))
                        .extractWithDiagnostics(project, profile).artifacts();
        LinkContext context = contextFactory.apply(profile, artifacts);
        List<Link> links = new JavaTypeReferenceLinkExtractor().extract(context);
        return new Result(links, context, artifacts);
    }

    /** The 1-based line of the first line containing {@code marker}. */
    static int lineOf(String source, String marker) {
        String[] lines = source.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            if (lines[i].contains(marker)) {
                return i + 1;
            }
        }
        throw new AssertionError("no line contains " + marker);
    }
}
