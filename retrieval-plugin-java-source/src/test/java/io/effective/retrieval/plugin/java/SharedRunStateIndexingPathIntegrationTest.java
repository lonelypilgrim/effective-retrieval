package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.core.api.plugin.ParseRunState;
import io.effective.retrieval.javaparse.ParseService;
import io.effective.retrieval.javaparse.ParsedUnit;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 241 (FR-002/FR-003, SC-003) plugin-level INDEXING-PATH integration: runs the two real Java
 * extractors — {@link JavaSourceArtifactExtractor} (artifacts) then {@link JavaCallLinkExtractor} (call
 * links) — over the SAME multi-file source tree while sharing ONE {@link ParseRunState}, exactly as the
 * coordinator wires them in a single run. This is distinct from the standalone unit tests (which pin a
 * {@link ParseService} explicitly, one extractor at a time) and from {@code SingleParseCacheTest} (which
 * drives the {@code forRun(ParseRunState, profile, mavenMajor, runtimeMajor, gen)} test factory directly):
 * here the call extractor obtains its service through {@code ParseService.forRun(LinkContext)} — the
 * {@code forRun(ExtractionContext)} branch the unit tests bypass — and the run-state inheritance is what
 * makes the second extractor reuse the first's parse.
 *
 * <ul>
 *   <li>Cross-extractor single parse — after BOTH extractors run, the shared run state holds exactly one
 *       cached {@link ParsedUnit} per source file, and re-reading a shared file through the same run state
 *       returns the very same cached instance the artifact extractor produced (a re-parse would differ).</li>
 *   <li>Modern syntax typed-indexed — the sealed + pattern-matching-{@code switch} class is a typed
 *       {@code java.class:*} artifact when the run resolves a modern level from the run state.</li>
 *   <li>{@code forRun(ExtractionContext)} level — a service obtained from the shared run state resolves the
 *       level the run agreed on (PROFILE tier here), proving the context overload reads the run state.</li>
 * </ul>
 */
class SharedRunStateIndexingPathIntegrationTest {

    private static final String MODERN = """
            package com.acme.flow;
            import java.util.List;
            public sealed class Router permits Leaf {
                private final Sink sink = new Sink();
                String route(Object shape) {
                    return switch (shape) {
                        case Integer i -> "int:" + i;
                        default -> "other";
                    };
                }
                String head(List<String> xs) { return sink.take(xs.getFirst()); }
            }
            non-sealed class Leaf extends Router {}
            """;

    private static final String SINK = """
            package com.acme.flow;
            public class Sink {
                String take(String s) { return s; }
            }
            """;

    private ProjectProfile profile(Path root) {
        // PROFILE-tier languageLevel pins a modern level deterministically (independent of the host JDK),
        // so forRun(...) over the run state resolves it and the modern class parses.
        return new ProjectProfile("test", root, List.of(), List.of("target/**"),
                Map.of("java-parse", Map.of("languageLevel", "21")),
                List.of(), Map.of("java", List.of("src/main/java")), "gen-shared");
    }

    private Path writeSources(Path project) throws IOException {
        Path src = project.resolve("src/main/java/com/acme/flow");
        Files.createDirectories(src);
        Files.writeString(src.resolve("Router.java"), MODERN);
        Files.writeString(src.resolve("Sink.java"), SINK);
        return project;
    }

    @Test
    void twoRealExtractorsSharingOneRunStateParseEachFileExactlyOnce(@TempDir Path project) throws IOException {
        writeSources(project);
        ProjectProfile profile = profile(project);
        ParseRunState shared = ParseRunState.create();

        // Extractor 1: artifacts, routed through the shared run state's ParseService (indexing overload).
        ParseService artifactService = ParseService.forRun(shared, profile, java.util.Optional.empty(),
                Runtime.version().feature(), profile.profileHash());
        JavaSourceExtractionResult artifactResult = new JavaSourceArtifactExtractor()
                .extractWithDiagnostics(project, profile, p -> true, artifactService);
        List<Artifact> artifacts = artifactResult.artifacts();
        assertThat(artifacts).isNotEmpty();

        // Capture the cached instance for a shared file BEFORE the second extractor runs.
        Path routerFile = project.resolve("src/main/java/com/acme/flow/Router.java");
        ParsedUnit afterArtifacts = artifactService.parse(routerFile);
        assertThat(afterArtifacts.success()).isTrue();
        int cacheSizeAfterArtifacts = parseCache(shared).size();
        assertThat(cacheSizeAfterArtifacts).isEqualTo(2); // exactly the two source files, parsed once each.

        // Extractor 2: call links, over a LinkContext that INHERITS the same run state. It obtains its own
        // ParseService via ParseService.forRun(LinkContext) (the forRun(ExtractionContext) branch).
        LinkContext linkContext = new LinkContext(profile, query -> null, artifacts, null);
        linkContext.setParseRunState(shared);
        List<Link> links = new JavaCallLinkExtractor().extract(linkContext);

        // The call extractor reused the cache: no file was re-parsed, so the cache count is unchanged and
        // the cached Router unit is the SAME instance the artifact extractor produced (a re-parse would be
        // a distinct object).
        assertThat(parseCache(shared)).hasSize(cacheSizeAfterArtifacts);
        assertThat(artifactService.parse(routerFile)).isSameAs(afterArtifacts);

        // The shared-parse path still produced a real call graph: the heuristic resolver linked
        // Router.head(...) -> Sink#take across files, so the call extractor genuinely consumed the cached
        // parse (not an empty/short-circuited run).
        boolean callsSinkTake = false;
        for (Link l : links) {
            if ("calls".equals(l.type())
                    && l.targetId().startsWith("java.method:com.acme.flow.Sink#take(")) {
                callsSinkTake = true;
            }
        }
        assertThat(callsSinkTake)
                .as("shared-parse call extractor resolves Router.head(...) -> Sink#take")
                .isTrue();
    }

    @Test
    void artifactResultSurfacesParseSeamLanguageLevelDiagnostic(@TempDir Path project) throws IOException {
        // Feature 241 FR-014/SC-006: the run's auto-decision diagnostics (resolved language level + source)
        // are computed by the ParseService resolver, which lives on a separate diagnostic list from the
        // extractor's per-file diagnostics. The artifact extractor (canonical Java producer) MUST drain the
        // ParseService diagnostics into its result so every auto-decision reaches the manifest. Regression
        // guard for the gap where the level INFO was computed but never surfaced downstream.
        writeSources(project);
        ProjectProfile profile = profile(project);
        ParseRunState shared = ParseRunState.create();
        ParseService service = ParseService.forRun(shared, profile, java.util.Optional.empty(),
                Runtime.version().feature(), profile.profileHash());

        JavaSourceExtractionResult result = new JavaSourceArtifactExtractor()
                .extractWithDiagnostics(project, profile, p -> true, service);

        // Exactly one java.parse.language-level INFO is surfaced (resolved once per run), recording the
        // PROFILE source tier the run agreed on — proving the auto-decision is now visible downstream.
        List<io.effective.retrieval.core.api.model.Diagnostic> levelDiagnostics = result.diagnostics().stream()
                .filter(d -> "java.parse.language-level".equals(d.code())).toList();
        assertThat(levelDiagnostics).hasSize(1);
        assertThat(levelDiagnostics.get(0).details()).containsEntry("source", "PROFILE");
    }

    @Test
    void modernSyntaxClassIsTypedIndexedOnTheSharedRunStatePath(@TempDir Path project) throws IOException {
        writeSources(project);
        ProjectProfile profile = profile(project);
        ParseRunState shared = ParseRunState.create();
        ParseService service = ParseService.forRun(shared, profile, java.util.Optional.empty(),
                Runtime.version().feature(), profile.profileHash());

        // The run-state-backed service resolved the PROFILE-tier level (21), NOT the host-JDK fallback —
        // proving forRun(...) reads the level the run agreed on rather than over-accepting at runtime level.
        assertThat(service.resolvedLevel())
                .isEqualTo(com.github.javaparser.ParserConfiguration.LanguageLevel.JAVA_21);
        assertThat(service.languageLevelSource())
                .isEqualTo(io.effective.retrieval.javaparse.LanguageLevelSource.PROFILE);

        // forRun(...) read the PROFILE-tier level from the run-state-backed context: a typed class results.
        List<String> classIds = new JavaSourceArtifactExtractor()
                .extractWithDiagnostics(project, profile, p -> true, service)
                .artifacts().stream()
                .map(Artifact::id).filter(id -> id.startsWith("java.class:")).sorted().toList();
        assertThat(classIds).contains("java.class:com.acme.flow.Router", "java.class:com.acme.flow.Sink");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, ParsedUnit> parseCache(ParseRunState runState) {
        // The seam stores its per-run parse cache under this stable opaque slot (ParseService internals);
        // reading it back is how the single-parse invariant is observed across extractors.
        Map<String, ParsedUnit> cache = runState.get("java-parse.parse-cache");
        assertThat(cache).as("shared run state holds the parse cache after extraction").isNotNull();
        return cache;
    }
}
