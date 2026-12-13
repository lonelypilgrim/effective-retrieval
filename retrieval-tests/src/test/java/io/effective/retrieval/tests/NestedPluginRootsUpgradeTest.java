package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.EntrypointKindDeclaration;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.StructuralPlausibilityRule;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RebindingContext;
import io.effective.retrieval.core.api.plugin.ResolutionKeyDeriver;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.api.plugin.RoleClassifier;
import io.effective.retrieval.core.api.version.VersionConflictPlan;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.PluginStatus;
import io.effective.retrieval.plugin.freemarker.FreeMarkerRetrievalPlugin;
import io.effective.retrieval.plugin.js.JavaScriptRetrievalPlugin;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness.IndexCapture;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness.RunType;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Feature 466 (FR-009, TQ-008, RC-004): an index written while a plugin was at {@code 0.1.0}, and
 * therefore without the walked files, fully re-extracts on the next run and gains them.
 *
 * <p>The legacy state is reproduced by {@link Legacy}: a wrapper around ONE real plugin whose
 * descriptor is the real one with {@code version = "0.1.0"}, and whose artifact extractor drops what
 * an old jar would not have produced (the artifacts under the fixture's walked directory). The other
 * plugin runs as itself, so reverting only the wrapped plugin's version bump turns run 2 into a NOOP
 * (plan D26).
 */
class NestedPluginRootsUpgradeTest {

    private static final String LEGACY_VERSION = "0.1.0";
    private static final String PAGE = "modA/template/x/Page.ftl";
    private static final String APP = "web/src/main/webapp/js/app.js";

    @TempDir
    Path work;

    @ParameterizedTest(name = "legacy {0}")
    @ValueSource(strings = {"freemarker", "javascript"})
    void legacyVersionIndexFullyReExtractsAndGainsWalkedFiles(String legacyId) throws IOException {
        Path root = fixture("proj");
        LegacyCase legacy = LegacyCase.of(legacyId);

        IndexingManifest first = IncrementalOracleHarness.index(root, legacy.run1Plugins());

        assertThat(version(first, legacyId)).isEqualTo(LEGACY_VERSION);
        assertThat(version(first, legacy.otherId())).isEqualTo(legacy.liveOtherVersion());
        assertThat(IncrementalOracleHarness.capture(root).artifactsById()).doesNotContainKey(legacy.walkedId());

        IndexingManifest second = IncrementalOracleHarness.index(root, NestedPluginRootsRuntimeTest.plugins());

        // A NOOP manifest republishes the prior run's diagnostics, so runType alone cannot tell a NOOP
        // from a fallback; the absence of INCREMENTAL_NOOP and a fresh generation can.
        assertThat(second.diagnostics()).noneMatch(d -> d.code().equals(IndexDiagnosticCodes.INCREMENTAL_NOOP));
        assertThat(second.generationId()).isNotEqualTo(first.generationId());
        assertThat(IncrementalOracleHarness.runType(second)).isEqualTo(RunType.INCREMENTAL_FALLBACK);
        assertThat(NestedPluginRootsRuntimeTest.fallbackReason(second)).isEqualTo("plugin_version_changed");
        IndexCapture after = IncrementalOracleHarness.capture(root);
        assertThat(after.artifactsById()).containsKey(legacy.walkedId());
        IndexCapture fresh = freshFullIndex(root);
        assertThat(after.artifactsById()).isEqualTo(fresh.artifactsById());
        assertThat(after.linksByKey()).isEqualTo(fresh.linksByKey());
    }

    @Test
    void unchangedTreeAfterRebuildIsNoop() throws IOException {
        Path root = fixture("proj");
        IncrementalOracleHarness.index(root, LegacyCase.of("freemarker").run1Plugins());
        IndexingManifest second = IncrementalOracleHarness.index(root, NestedPluginRootsRuntimeTest.plugins());

        IndexingManifest third = IncrementalOracleHarness.index(root, NestedPluginRootsRuntimeTest.plugins());

        // runType reports a NOOP that republishes a prior fallback as INCREMENTAL_FALLBACK, so the NOOP is
        // asserted directly: the INCREMENTAL_NOOP code and the unchanged generation (as in
        // ManifestGenerationParityTest).
        assertThat(second.diagnostics()).noneMatch(d -> d.code().equals(IndexDiagnosticCodes.INCREMENTAL_NOOP));
        assertThat(third.diagnostics()).anyMatch(d -> d.code().equals(IndexDiagnosticCodes.INCREMENTAL_NOOP));
        assertThat(third.generationId()).isEqualTo(second.generationId());
        assertThat(IncrementalOracleHarness.capture(root).artifactsById())
                .containsKeys(NestedPluginRootsRuntimeTest.ftl(PAGE), NestedPluginRootsRuntimeTest.js(APP));
    }

    /**
     * Root pom with modules {@code modA} and {@code web}. Both modules have {@code src/main/resources},
     * so both plugins resolve sourceRoots and walk {@code modA/template/x/Page.ftl} and
     * {@code web/src/main/webapp/js/app.js}.
     */
    private Path fixture(String name) throws IOException {
        Path root = Files.createDirectories(work.resolve(name));
        NestedPluginRootsRuntimeTest.write(root, "pom.xml", NestedPluginRootsRuntimeTest.aggregatorPom("modA", "web"));
        NestedPluginRootsRuntimeTest.write(root, "modA/pom.xml", NestedPluginRootsRuntimeTest.modulePom("modA"));
        NestedPluginRootsRuntimeTest.write(root, "web/pom.xml", NestedPluginRootsRuntimeTest.modulePom("web"));
        NestedPluginRootsRuntimeTest.write(root, "modA/src/main/resources/r.ftl", "<#macro r></#macro>");
        NestedPluginRootsRuntimeTest.write(root, PAGE, "<#macro page>${shoppingCartProductStore}</#macro>");
        Files.createDirectories(root.resolve("web/src/main/resources"));
        NestedPluginRootsRuntimeTest.write(root, APP, "function app() { return 1; }\n");
        return root;
    }

    private IndexCapture freshFullIndex(Path root) throws IOException {
        Path fresh = Files.createDirectories(work.resolve(root.getFileName() + "-fresh"));
        IncrementalOracleHarness.copyTreeExcludingWorkspace(root, fresh);
        IncrementalOracleHarness.index(fresh, NestedPluginRootsRuntimeTest.plugins());
        return IncrementalOracleHarness.capture(fresh);
    }

    private static String version(IndexingManifest manifest, String pluginId) {
        return manifest.pluginStatuses().stream()
                .filter(s -> s.pluginId().equals(pluginId))
                .map(PluginStatus::version)
                .findFirst()
                .orElse("<absent>");
    }

    /** One parameter of the upgrade test: which plugin is legacy, and what it would not have produced. */
    private record LegacyCase(String legacyId, Supplier<RetrievalPlugin> legacy, Supplier<RetrievalPlugin> other,
            String walkedDirectory, String walkedId) {

        static LegacyCase of(String legacyId) {
            return switch (legacyId) {
                case "freemarker" -> new LegacyCase(legacyId, FreeMarkerRetrievalPlugin::new,
                        JavaScriptRetrievalPlugin::new, "modA/template/", NestedPluginRootsRuntimeTest.ftl(PAGE));
                case "javascript" -> new LegacyCase(legacyId, JavaScriptRetrievalPlugin::new,
                        FreeMarkerRetrievalPlugin::new, "web/src/main/webapp/", NestedPluginRootsRuntimeTest.js(APP));
                default -> throw new IllegalArgumentException(legacyId);
            };
        }

        String otherId() {
            return other.get().descriptor().id();
        }

        String liveOtherVersion() {
            return other.get().descriptor().version();
        }

        List<RetrievalPlugin> run1Plugins() {
            RetrievalPlugin wrapped = new Legacy(legacy.get(), walkedDirectory);
            RetrievalPlugin real = other.get();
            return legacyId.equals("freemarker") ? List.of(wrapped, real) : List.of(real, wrapped);
        }
    }

    /**
     * A real plugin as an old jar would have run it: the descriptor's 17 components are copied with only
     * {@code version} replaced (so {@code PER_FILE_SAFE} and everything else are kept), every SPI method
     * delegates, and the artifact extractor drops artifacts under the directory the walk now reaches.
     */
    private static final class Legacy implements RetrievalPlugin {
        private final RetrievalPlugin delegate;
        private final String walkedDirectory;

        Legacy(RetrievalPlugin delegate, String walkedDirectory) {
            this.delegate = delegate;
            this.walkedDirectory = walkedDirectory;
        }

        @Override
        public PluginDescriptor descriptor() {
            PluginDescriptor d = delegate.descriptor();
            return new PluginDescriptor(d.id(), LEGACY_VERSION, d.required(), d.optional(), d.artifactKinds(),
                    d.linkTypes(), d.diagnostics(), d.integrations(), d.tools(), d.documentation(), d.surfaces(),
                    d.workflows(), d.playbooks(), d.capabilities(), d.configSchema(), d.edgeTypeDeclarations(),
                    d.structuralAttributes());
        }

        @Override
        public List<ArtifactExtractor> artifactExtractors() {
            return delegate.artifactExtractors().stream()
                    .<ArtifactExtractor>map(extractor -> (projectRoot, context) -> extractor.extract(projectRoot, context)
                            .stream()
                            .filter(a -> a.sourceLocation() == null || !a.sourceLocation().startsWith(walkedDirectory))
                            .toList())
                    .toList();
        }

        @Override
        public Set<String> reboundArtifactIds(List<Artifact> artifacts, Set<String> priorArtifactIds) {
            return delegate.reboundArtifactIds(artifacts, priorArtifactIds);
        }

        @Override
        public Set<String> reboundArtifactIds(List<Artifact> artifacts, RebindingContext context) {
            return delegate.reboundArtifactIds(artifacts, context);
        }

        @Override
        public Optional<VersionConflictPlan> versionConflictPlan() {
            return delegate.versionConflictPlan();
        }

        @Override
        public List<LinkExtractor> linkExtractors() {
            return delegate.linkExtractors();
        }

        @Override
        public List<RoleClassifier> roleClassifiers() {
            return delegate.roleClassifiers();
        }

        @Override
        public Optional<ResolutionKeyDeriver> resolutionKeyDeriver() {
            return delegate.resolutionKeyDeriver();
        }

        @Override
        public String summarize(Artifact artifact) {
            return delegate.summarize(artifact);
        }

        @Override
        public List<EntrypointKindDeclaration> entrypointKinds() {
            return delegate.entrypointKinds();
        }

        @Override
        public List<StructuralPlausibilityRule> structuralPlausibilityRules() {
            return delegate.structuralPlausibilityRules();
        }
    }
}
