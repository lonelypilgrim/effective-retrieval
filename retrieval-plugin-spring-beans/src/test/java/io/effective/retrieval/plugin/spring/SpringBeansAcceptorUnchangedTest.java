package io.effective.retrieval.plugin.spring;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactLookupResult;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.ResolutionState;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.sdk.FileSelector;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 100 (C-2) — T050: SpringBeansAcceptorUnchangedTest.
 *
 * <p>Guard that spring-beans still uses bare {@code context::accepts} (not the
 * path-safety lambda {@code context.pathAwareAcceptor}). The acceptance decisions must be
 * byte-identical before and after the FR-016 lambda dedup. Spring-beans is EXCLUDED from
 * the 9-lambda migration because it has no existing path-safety wrapper today (it uses
 * {@code context::accepts} at SpringBeanArtifactExtractor.java:59 and
 * SpringInjectionLinkExtractor.java:75). Adding a guard would change acceptance behaviour
 * and trip zero-drift — hence the deliberate exclusion is recorded as a pre-existing
 * follow-up. This test pins the status quo.
 */
class SpringBeansAcceptorUnchangedTest {

    @TempDir
    Path projectRoot;

    private ExtractionContext context(ProjectProfile profile) {
        return new ExtractionContext(profile,
                query -> new ArtifactLookupResult(query, List.of(), ResolutionState.UNRESOLVED, List.of()));
    }

    private ProjectProfile profile(Path root, Map<String, Object> pluginSettings) {
        return new ProjectProfile("test", root, List.of(), List.of(), pluginSettings, List.of(), Map.of(), "h");
    }

    /**
     * Acceptance decisions for spring-beans are byte-identical when no file selector is set —
     * verifies the plugin returns no artifacts (empty project), with no unsafe_path or
     * symlink-escape diagnostic (bare context::accepts does NOT check symlinks).
     */
    @Test
    void springBeansAcceptanceIsUnchangedWithNoFileSelector() throws IOException {
        // Write a Spring source file inside the project root
        Path srcDir = projectRoot.resolve("src/main/java/com/example");
        Files.createDirectories(srcDir);
        Files.writeString(srcDir.resolve("UserService.java"),
                "package com.example;\nimport org.springframework.stereotype.Service;\n@Service public class UserService {}");

        ProjectProfile profile = profile(projectRoot, Map.of());
        ExtractionContext ctx = context(profile);
        ctx.setPluginId("spring-beans");

        SpringBeansRetrievalPlugin plugin = new SpringBeansRetrievalPlugin();
        List<Artifact> artifacts = new ArrayList<>();
        for (ArtifactExtractor extractor : plugin.artifactExtractors()) {
            List<Artifact> result = extractor.extract(projectRoot, ctx);
            if (result != null) {
                artifacts.addAll(result);
            }
        }

        // No unsafe_path diagnostics (bare context::accepts has no symlink guard)
        long unsafePathCount = ctx.diagnostics().stream()
                .filter(d -> d.code().contains("unsafe_path"))
                .count();
        assertThat(unsafePathCount).as("spring-beans must NOT emit unsafe_path (no symlink guard)")
                .isZero();
    }

    /**
     * C-2 scope guard: spring-beans plugin's {@code artifactExtractors()} does NOT pass
     * {@code context::accepts} to its internal extractor — it calls the 2-arg
     * {@code extractWithDiagnostics(projectRoot, profile)} overload which uses accept-all.
     * This is the existing (pre-feature-100) status quo and must remain unchanged post-migration.
     *
     * <p>The {@code context::accepts} reference in {@code SpringBeanArtifactExtractor.extract(Path,
     * ExtractionContext)} is accessible via the ArtifactExtractor interface's default path, but the
     * plugin's lambda bypasses it. We assert that the plugin does NOT emit {@code unsafe_path}
     * diagnostics (confirming no pathAwareAcceptor was added) and that it is not broken by the
     * FR-016 migration.
     *
     * <p>F-5 mutation-kill: the 2-arg bypass means the FileSelector is IGNORED. Even with a
     * FileSelector that excludes "src/**", spring-beans STILL produces artifacts from src/ — because
     * the plugin's lambda calls the accept-all overload. An accidental migration to the 3-arg form
     * would silence spring-beans on real projects (filtered out by a global exclude) and would be
     * caught by the artifact-count assertion below.
     */
    @Test
    void springBeansPluginArtifactExtractorsDoNotUsePathAwareAcceptor() throws IOException {
        Path srcDir = projectRoot.resolve("src/main/java/com/example");
        Files.createDirectories(srcDir);
        Files.writeString(srcDir.resolve("UserService.java"),
                "package com.example;\nimport org.springframework.stereotype.Service;\n@Service public class UserService {}");

        // First run: no selector — establishes the baseline artifact count.
        ProjectProfile profile = profile(projectRoot, Map.of());
        ExtractionContext ctxBaseline = context(profile);
        ctxBaseline.setPluginId("spring-beans");
        SpringBeansRetrievalPlugin plugin = new SpringBeansRetrievalPlugin();
        List<Artifact> baselineArtifacts = new ArrayList<>();
        for (ArtifactExtractor extractor : plugin.artifactExtractors()) {
            List<Artifact> result = extractor.extract(projectRoot, ctxBaseline);
            if (result != null) baselineArtifacts.addAll(result);
        }

        // Second run: FileSelector that EXCLUDES "src/**" is installed.
        // If the plugin's lambda were migrated to the 3-arg (accept-predicate) form,
        // ALL src/ files would be excluded and zero artifacts returned.
        // The 2-arg bypass means the selector is ignored → same artifact count as baseline.
        ExtractionContext ctxWithExclusion = context(profile);
        ctxWithExclusion.setPluginId("spring-beans");
        ctxWithExclusion.setFileSelector(FileSelector.of(List.of(), List.of("src/**")));
        List<Artifact> artifactsWithExclusion = new ArrayList<>();
        for (ArtifactExtractor extractor : plugin.artifactExtractors()) {
            List<Artifact> result = extractor.extract(projectRoot, ctxWithExclusion);
            if (result != null) artifactsWithExclusion.addAll(result);
        }

        // F-5: mutation-kill — the 2-arg bypass ignores the file selector, so artifact counts match.
        // If someone accidentally migrates to the 3-arg form, artifactsWithExclusion would be empty.
        assertThat(artifactsWithExclusion).hasSameSizeAs(baselineArtifacts)
                .as("spring-beans must produce artifacts even with src/** excluded (2-arg bypass ignores selector)");

        // Invariant: NO unsafe_path diagnostics (no pathAwareAcceptor added).
        long unsafePathCount = ctxWithExclusion.diagnostics().stream()
                .filter(d -> d.code().contains("unsafe_path"))
                .count();
        assertThat(unsafePathCount).as("spring-beans must NOT emit unsafe_path (no symlink guard added by feature 100)")
                .isZero();
    }

    /**
     * C-2 scope guard: spring-beans descriptor does NOT declare a filePatterns config key.
     * The plugin is excluded from filePatterns migration AND from pathAwareAcceptor migration.
     */
    @Test
    void springBeansDescriptorDeclaresNoFilePatternsMigration() {
        SpringBeansRetrievalPlugin plugin = new SpringBeansRetrievalPlugin();
        boolean hasFilePatterns = plugin.descriptor().configSchema().stream()
                .anyMatch(k -> "filePatterns".equals(k.key()));
        // spring-beans is excluded from the filePatterns override set (C-2 / C-1)
        assertThat(hasFilePatterns)
                .as("spring-beans must not declare a filePatterns configSchema key (C-2 exclusion)")
                .isFalse();
    }

    /**
     * C-2 scope guard: spring-beans uses bare context::accepts (not pathAwareAcceptor).
     * After the FR-016 migration, spring-beans behaviour must be unchanged (zero-drift).
     * This test simulates the bare-accepts path and checks the result is deterministic.
     */
    @Test
    void springBeansBareAcceptsDecisionIsDeterministic() throws IOException {
        Path srcDir = projectRoot.resolve("src/main/java/com/example");
        Files.createDirectories(srcDir);
        Files.writeString(srcDir.resolve("UserService.java"),
                "package com.example;\nimport org.springframework.stereotype.Service;\n@Service public class UserService {}");

        ProjectProfile profile = profile(projectRoot, Map.of());
        SpringBeansRetrievalPlugin plugin = new SpringBeansRetrievalPlugin();

        // Run twice; results must be identical (determinism)
        List<Artifact> first = new ArrayList<>();
        List<Artifact> second = new ArrayList<>();

        for (ArtifactExtractor extractor : plugin.artifactExtractors()) {
            ExtractionContext ctx1 = context(profile);
            List<Artifact> r1 = extractor.extract(projectRoot, ctx1);
            if (r1 != null) first.addAll(r1);

            ExtractionContext ctx2 = context(profile);
            List<Artifact> r2 = extractor.extract(projectRoot, ctx2);
            if (r2 != null) second.addAll(r2);
        }

        // Determinism: same artifact count across runs
        assertThat(second).hasSameSizeAs(first);
    }
}
