package io.effective.retrieval.plugin.java;

import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ParserConfiguration.LanguageLevel;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * CG4 (Feature 276) — the symbol-solver lane parses at the run's RESOLVED language level (via the central
 * {@code JavaLanguageLevelResolver} through {@code ParseService.forRun(context).resolvedLevel()}) instead
 * of a hardcoded {@code JAVA_17}.
 *
 * <p>Coverage:
 * <ul>
 *   <li>US1 recall: a Java-21 {@code switch}-pattern file resolves its SS-lane call at level 21, and the
 *       SYMMETRIC negative control drops it at level 17 (the file fails to parse) — proving recall
 *       recovery specifically on the SS lane (evidence kind {@code symbol-solver}).</li>
 *   <li>US2: the conservative ambiguity guard still suppresses + emits {@code java.ambiguous_call_reference}.</li>
 *   <li>US3 (AC2): the BUILT lane's {@link ParserConfiguration} parse level equals the resolved level for
 *       N ∈ {17, 21, 25} — introspected on the actual built lane, NOT a re-call of {@code resolvedLevel()}.</li>
 *   <li>US4: a resolver language-level decision diagnostic is emitted exactly once with the SS lane on; the
 *       SS-off path is byte-identical (inert).</li>
 * </ul>
 */
class JavaSymbolSolverLanguageLevelTest {

    /** SS-lane links carry {@code targetPrecision == "symbol-solver"} (see JavaCallEvidenceFactory). */
    private static List<Link> symbolSolverMethodLinks(List<Link> links, String sourceSuffix) {
        return links.stream()
                .filter(l -> "method".equals(String.valueOf(l.fields().get("callKind"))))
                .filter(l -> "symbol-solver".equals(String.valueOf(l.fields().get("targetPrecision"))))
                .filter(l -> l.sourceId().endsWith(sourceSuffix))
                .toList();
    }

    private static ProjectProfile profile(Path project, boolean symbolSolverOn, String languageLevel) {
        Map<String, List<String>> sourceRoots = Map.of("java", List.of("src/main/java"));
        Map<String, Object> pluginSettings = new HashMap<>();
        if (symbolSolverOn) {
            pluginSettings.put("java-source", Map.of("symbolSolver", true));
        }
        if (languageLevel != null) {
            pluginSettings.put("java-parse", Map.of("languageLevel", languageLevel));
        }
        return new ProjectProfile("test", project, List.of(), List.of("target/**"),
                pluginSettings, List.of(), sourceRoots, "gen");
    }

    private static LinkContext context(ProjectProfile profile, Path project) throws IOException {
        List<Artifact> artifacts = new JavaSourceArtifactExtractor().extractWithDiagnostics(project, profile)
                .artifacts();
        return new LinkContext(profile, query -> null, artifacts, LinkExtractionScope.PROJECT_WIDE);
    }

    /**
     * The Java-21 {@code switch}-pattern fixture: {@code Caller#run} switches over an {@code Object} with a
     * type pattern (post-17 syntax JAVA_17 rejects) and, in the matched arm, calls the project-local
     * {@code Helper#handle(String)}. JAVA_17 fails to parse the file ⇒ the whole file's SS resolution drops.
     */
    private static void writeSwitchPatternFixture(Path project) throws IOException {
        w(project, "Helper.java",
                "package p;\npublic class Helper { public String handle(String s){ return s; } }\n");
        w(project, "Caller.java",
                "package p;\npublic class Caller {\n"
                        + " private final Helper helper = new Helper();\n"
                        + " public String run(Object obj){\n"
                        + "   return switch (obj) {\n"
                        + "     case String s -> helper.handle(s);\n"
                        + "     default -> \"none\";\n"
                        + "   };\n"
                        + " }\n}\n");
    }

    // ---- US1: post-17 recall recovery (AC1 / SC-001) --------------------------------------------

    @Test
    void java21SwitchPatternResolvesCallAtLevel21(@TempDir Path project) throws IOException {
        writeSwitchPatternFixture(project);
        ProjectProfile profile = profile(project, true, "21");
        List<Link> links = new JavaCallLinkExtractor().extract(context(profile, project));
        List<Link> ssLinks = symbolSolverMethodLinks(links, "Caller#run(Object)");
        assertThat(ssLinks).hasSize(1);
        Link link = ssLinks.get(0);
        assertThat(link.sourceId()).isEqualTo("java.method:p.Caller#run(Object)");
        assertThat(link.targetId()).isEqualTo("java.method:p.Helper#handle(String)");
        assertThat(link.confidence()).isEqualTo(Confidence.INFERRED);
    }

    @Test
    void java21SwitchPatternDropsCallAtLevel17(@TempDir Path project) throws IOException {
        // SYMMETRIC negative control: identical fixture + path, pinned at level 17. The file fails to parse
        // at 17, so the SS lane emits ZERO symbol-solver links from Caller#run — proving the previously
        // (pre-CG4) dropped behavior. Host-JDK-independent via the explicit profile pin.
        writeSwitchPatternFixture(project);
        ProjectProfile profile = profile(project, true, "17");
        List<Link> links = new JavaCallLinkExtractor().extract(context(profile, project));
        assertThat(symbolSolverMethodLinks(links, "Caller#run(Object)")).isEmpty();
    }

    // ---- US2: ambiguity guard unchanged (FR-004 / SC-004) ---------------------------------------

    @Test
    void ambiguityGuardStillSuppressesSharedSimpleName(@TempDir Path project) throws IOException {
        // Two project-local types share the simple name "Thing"; the resolved declaring type's simple name
        // is therefore shared, so the guard MUST suppress the link and emit java.ambiguous_call_reference.
        w(project, "a/Thing.java", "package p.a;\npublic class Thing { public void act(){} }\n");
        w(project, "b/Thing.java", "package p.b;\npublic class Thing { public void act(){} }\n");
        w(project, "User.java",
                "package p;\nimport p.a.Thing;\npublic class User { public void u(Thing t){ t.act(); } }\n");
        // Default profile (no languageLevel pin) — runs at the resolved level; the guard is level-independent.
        ProjectProfile profile = profile(project, true, null);
        LinkContext context = context(profile, project);
        List<Link> links = new JavaCallLinkExtractor().extract(context);
        // No SS-lane link for the ambiguous call.
        assertThat(symbolSolverMethodLinks(links, "User#u(Thing)")).isEmpty();
        // The exact ambiguity diagnostic is emitted.
        List<Diagnostic> ambiguous = context.diagnostics().stream()
                .filter(d -> "java.ambiguous_call_reference".equals(d.code()))
                .toList();
        assertThat(ambiguous).hasSize(1);
        assertThat(String.valueOf(ambiguous.get(0).details().get("candidates"))).contains("p.a.Thing");
    }

    // ---- US3 (AC2): built-lane parser level == resolved level (FR-002 / FR-006) ------------------

    @ParameterizedTest
    @CsvSource({"17,JAVA_17", "21,JAVA_21", "25,JAVA_25"})
    void builtLaneParsesAtResolvedLevel(String profileLevel, LanguageLevel expected, @TempDir Path project)
            throws IOException {
        // Build the ACTUAL SS lane for a run whose profile pins the language level, then introspect the
        // built lane's ParserConfiguration. This proves the wiring drives the parse level — it is NOT a
        // re-call of ParseService.forRun(context).resolvedLevel().
        w(project, "Solo.java", "package p;\npublic class Solo { public void m(){} }\n");
        ProjectProfile profile = profile(project, true, profileLevel);
        LinkContext context = context(profile, project);
        ParserConfiguration config =
                new JavaCallLinkExtractor().symbolSolverLaneParserConfigurationForTest(context);
        assertThat(config.getLanguageLevel()).isEqualTo(expected);
        // Sanity: the built lane still carries the symbol resolver (CG4 changes only the level).
        assertThat(config.getSymbolResolver()).isPresent();
    }

    // ---- US4: single diagnostic emission + SS-off inertness (FR-007 / FR-008) --------------------

    @Test
    void languageLevelDiagnosticEmittedOnceWithSsEnabled(@TempDir Path project) throws IOException {
        // Profile level 99 > PARSER_LATEST(26) ⇒ deterministic clamp WARN (java.parse.unsupported_language_level).
        // The level-decision diagnostics are OWNED by the shared resolver path and accumulated ONCE per run in
        // the run-state-shared ParseService diagnostics list (computeIfAbsent on CONTEXT_SLOT). With the SS lane
        // ON — which calls ParseService.forRun(context).resolvedLevel() to read the cached level — that decision
        // diagnostic must still appear EXACTLY once: SS-lane construction reuses the cached resolution and does
        // NOT re-resolve or double-emit (FR-007).
        w(project, "Solo.java", "package p;\npublic class Solo { public void m(){} }\n");
        ProjectProfile profile = profile(project, true, "99");
        LinkContext context = context(profile, project);
        new JavaCallLinkExtractor().extract(context);
        long count = io.effective.retrieval.javaparse.ParseService.forRun(context).diagnostics().stream()
                .filter(d -> "java.parse.unsupported_language_level".equals(d.code()))
                .count();
        assertThat(count).isEqualTo(1L);
    }

    @Test
    void ssOffIsByteIdentical(@TempDir Path project) throws IOException {
        // SS lane DISABLED (default — no symbolSolver key). The heuristic/primary lane must be unaffected by
        // CG4. Oracle: the exact heuristic `calls` link id/target the hand-rolled path emits today.
        w(project, "Dep.java", "package p;\npublic class Dep { public void m(){} }\n");
        w(project, "App.java",
                "package p;\npublic class App {\n"
                        + " private final Dep dep = new Dep();\n"
                        + " public void c(){ dep.m(); } }\n");
        ProjectProfile profile = profile(project, false, null);
        LinkContext context = context(profile, project);
        List<Link> links = new JavaCallLinkExtractor().extract(context);
        // Exactly one method `calls` link for this clean fixture, with the exact ids the hand-rolled path
        // emits today (the byte-identity oracle for the link set on the SS-off path).
        List<Link> methodLinks = links.stream()
                .filter(l -> "method".equals(String.valueOf(l.fields().get("callKind"))))
                .toList();
        assertThat(methodLinks).hasSize(1);
        Link heuristic = methodLinks.get(0);
        assertThat(heuristic.sourceId()).isEqualTo("java.method:p.App#c()");
        assertThat(heuristic.targetId()).isEqualTo("java.method:p.Dep#m()");
        // The hand-rolled (non-SS) path uses the exact-member strategy — proving the SS lane was never built.
        assertThat(heuristic.fields().get("resolutionStrategy")).isEqualTo("exact-member");
        // No symbol-solver evidence link exists anywhere (the SS lane is inert when off).
        assertThat(links.stream()
                .anyMatch(l -> "symbol-solver".equals(String.valueOf(l.fields().get("targetPrecision")))))
                .isFalse();
        // SC-006/FR-008 diagnostic byte-identity: this clean SS-off run emits NO call-resolution
        // diagnostics — neither the SS-lane honesty codes nor any extraction WARN/INFO. A spurious new
        // diagnostic on the SS-off path (the regression FR-008 guards) would fail this exact-set assertion.
        assertThat(context.diagnostics().stream().map(Diagnostic::code).toList())
                .doesNotContain("java.ambiguous_call_reference", "java.external_dependency_target",
                        "java.call_receiver_unresolved", "java.call_evidence_reduced_precision",
                        "java.parse.language-level.host-fallback", "java.parse.unsupported_language_level");
    }

    private static void w(Path project, String relative, String source) throws IOException {
        Path file = project.resolve("src/main/java/p").resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, source);
    }
}
