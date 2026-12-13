package io.effective.retrieval.plugin.scheduling;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.NamespacedName;
import io.effective.retrieval.core.api.model.PluginConfigKey;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.plugin.java.JavaSourceArtifactExtractor;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T052 (TQ-005 item 19, contracts/plugin-descriptor.md) — the in-code {@link PluginDescriptor} contract
 * (the 154/155 idiom) PLUS the declared-vs-emitted guard.
 *
 * <p>Two halves:
 * <ol>
 *   <li><b>Declared:</b> the descriptor declares EXACTLY artifactKinds
 *       {@code [scheduling.scheduled_method, scheduling.quartz_job]}, linkTypes {@code [scheduling.runs]},
 *       diagnostics {@code [scheduling.target_unresolved, scheduling.target_ambiguous,
 *       scheduling.cron_placeholder_unresolved]}, and the {@code filePatterns} config default
 *       {@code ["*.java"]}; the kinds/links satisfy the namespaced regexes.</li>
 *   <li><b>Declared-vs-emitted:</b> running the real extractors over the positive fixtures, the SET of
 *       kinds / links / diagnostic codes actually emitted is a SUBSET of the declared set (nothing is
 *       emitted that the descriptor does not declare), and the kinds + links the fixtures exercise EQUAL the
 *       declared set (every declared kind/link is reachable). This is the trip-wire that catches a recognizer
 *       emitting a kind/link/diagnostic the descriptor forgot to declare, or vice-versa.</li>
 * </ol>
 */
class SchedulingPluginDescriptorTest {

    private final SchedulingRetrievalPlugin plugin = new SchedulingRetrievalPlugin();

    // The positive fixtures that, together, exercise every declared kind + the declared link type. The
    // ambiguous/unresolved/placeholder fixtures additionally exercise the declared diagnostics.
    private static final List<String> KIND_LINK_FIXTURES = List.of("scheduled-spring", "quartz-jobs");
    private static final List<String> DIAGNOSTIC_FIXTURES =
            List.of("scheduled-ambiguous", "scheduled-unresolved", "scheduled-placeholder");

    // --- Declared half -------------------------------------------------------------------------------

    @Test
    void descriptorDeclaresExactlyTheKindsLinkTypesAndDiagnostics() {
        PluginDescriptor descriptor = plugin.descriptor();
        assertThat(descriptor.id()).isEqualTo("scheduling");
        assertThat(descriptor.artifactKinds())
                .containsExactly("scheduling.scheduled_method", "scheduling.quartz_job");
        assertThat(descriptor.linkTypes()).containsExactly("scheduling.runs");
        assertThat(descriptor.diagnostics()).containsExactly(
                "scheduling.target_unresolved",
                "scheduling.target_ambiguous",
                "scheduling.cron_placeholder_unresolved");
    }

    @Test
    void declaredKindsAndLinkTypesSatisfyTheNamespacedRegexes() {
        for (String kind : plugin.descriptor().artifactKinds()) {
            assertThat(NamespacedName.requireValid(kind, "kind")).isEqualTo(kind);
        }
        for (String type : plugin.descriptor().linkTypes()) {
            assertThat(type).matches("[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)*");
        }
    }

    @Test
    void filePatternsConfigDefaultIsStarDotJava() {
        PluginConfigKey filePatterns = plugin.descriptor().configSchema().stream()
                .filter(k -> "filePatterns".equals(k.key())).findFirst().orElseThrow();
        assertThat(filePatterns.valueType()).isEqualTo("list<string>");
        assertThat(filePatterns.defaultValue()).isEqualTo(List.of("*.java"));
    }

    // --- Declared-vs-emitted half --------------------------------------------------------------------

    @Test
    void everyEmittedKindAndLinkTypeIsDeclaredAndEveryDeclaredKindAndLinkIsReachable() {
        List<Artifact> schedulingArtifacts = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        for (String fixture : KIND_LINK_FIXTURES) {
            Path root = SchedulingFixtures.root(fixture);
            List<Artifact> all = new ArrayList<>();
            all.addAll(new JavaSourceArtifactExtractor().extract(root));
            all.addAll(new ScheduledMethodArtifactExtractor().extract(root));
            all.stream().filter(a -> a.kind().startsWith("scheduling.")).forEach(schedulingArtifacts::add);
            links.addAll(new SchedulingLinkExtractor().extract(all, d -> { }));
        }

        Set<String> declaredKinds = new TreeSet<>(plugin.descriptor().artifactKinds());
        Set<String> declaredLinks = new TreeSet<>(plugin.descriptor().linkTypes());
        Set<String> emittedKinds = new TreeSet<>(schedulingArtifacts.stream().map(Artifact::kind).toList());
        Set<String> emittedLinks = new TreeSet<>(links.stream().map(Link::type).toList());

        // Nothing emitted that is not declared.
        assertThat(declaredKinds).containsAll(emittedKinds);
        assertThat(declaredLinks).containsAll(emittedLinks);
        // Every declared kind/link is reachable from the positive fixtures (the set EQUALS the declared set).
        assertThat(emittedKinds).isEqualTo(declaredKinds);
        assertThat(emittedLinks).isEqualTo(declaredLinks);
    }

    @Test
    void noUndeclaredDiagnosticIsEmittedOverTheUnhappyPathFixtures() {
        // SUBSET direction over the real fixtures: nothing the recognizers/linker emit may be a code the
        // descriptor does not declare. (The fixtures naturally exercise placeholder + ambiguous; the
        // un-indexed-target tier is asserted reachable separately below with a deterministic synthetic input,
        // because java-source indexes every method PRESENT in a fixture, so a self-contained fixture cannot
        // by itself leave a target both method- AND class-unresolved.)
        Set<String> emittedCodes = new TreeSet<>();
        for (String fixture : DIAGNOSTIC_FIXTURES) {
            Path root = SchedulingFixtures.root(fixture);
            List<Artifact> all = new ArrayList<>();
            List<Diagnostic> diagnostics = new ArrayList<>();
            all.addAll(new JavaSourceArtifactExtractor().extract(root));
            all.addAll(new ScheduledMethodArtifactExtractor()
                    .extract(root, null, p -> true, diagnostics::add));
            new SchedulingLinkExtractor().extract(all, diagnostics::add);
            diagnostics.stream().map(Diagnostic::code).forEach(emittedCodes::add);
        }

        Set<String> declaredCodes = new TreeSet<>(plugin.descriptor().diagnostics());
        assertThat(declaredCodes).containsAll(emittedCodes);
        // The fixtures do exercise at least the placeholder + ambiguous tiers (non-trivial coverage).
        assertThat(emittedCodes).contains(
                "scheduling.cron_placeholder_unresolved", "scheduling.target_ambiguous");
    }

    @Test
    void everyDeclaredDiagnosticCodeIsReachableFromTheRecognizersAndLinker() {
        Set<String> emittedCodes = new TreeSet<>();

        // (1) cron_placeholder_unresolved — a real ${...} cron fixture, via the artifact-extraction sink.
        List<Diagnostic> placeholder = new ArrayList<>();
        new ScheduledMethodArtifactExtractor().extract(
                SchedulingFixtures.root("scheduled-placeholder"), null, p -> true, placeholder::add);
        placeholder.stream().map(Diagnostic::code).forEach(emittedCodes::add);

        // (2) target_ambiguous — a ≥2-candidate synthetic snapshot, via the link extractor.
        emittedCodes.addAll(linkDiagnosticCodes(List.of(
                scheduledMethod("com.acme.Amb", "run"),
                javaMethod("com.acme.Amb#run()"),
                javaMethod("com.acme.Amb#run(String)"))));

        // (3) target_unresolved — a target whose method AND class are both un-indexed, via the link extractor.
        emittedCodes.addAll(linkDiagnosticCodes(List.of(
                scheduledMethod("com.acme.Gone", "run"))));

        assertThat(emittedCodes).isEqualTo(new TreeSet<>(plugin.descriptor().diagnostics()));
    }

    private Set<String> linkDiagnosticCodes(List<Artifact> artifacts) {
        List<Diagnostic> diagnostics = new ArrayList<>();
        new SchedulingLinkExtractor().extract(artifacts, diagnostics::add);
        return new TreeSet<>(diagnostics.stream().map(Diagnostic::code).toList());
    }

    private static Artifact scheduledMethod(String fqcn, String method) {
        Map<String, Object> fields = new java.util.LinkedHashMap<>();
        fields.put("targetType", fqcn);
        fields.put("targetMethod", method);
        return synthetic("scheduling.scheduled_method:" + fqcn + "#" + method + "()",
                "scheduling.scheduled_method", fqcn + "#" + method + "()", fields);
    }

    private static Artifact javaMethod(String qualifiedNameWithSig) {
        return synthetic("java.method:" + qualifiedNameWithSig, "java.method", qualifiedNameWithSig, Map.of());
    }

    private static Artifact synthetic(String id, String kind, String qualifiedName, Map<String, Object> fields) {
        io.effective.retrieval.core.api.model.Evidence evidence =
                new io.effective.retrieval.core.api.model.Evidence("scheduling", "src/main/java/Synthetic.java",
                        1, 1, "", "synthetic", io.effective.retrieval.core.api.model.Confidence.EXACT);
        return new Artifact(id, kind, "root", qualifiedName, qualifiedName, id, id,
                "src/main/java/Synthetic.java", fields, "scheduling", "graph-1", List.of(evidence));
    }
}
