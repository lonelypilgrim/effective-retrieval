package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.EntrypointKindDeclaration;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.StructuralPlausibilityRule;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RebindingContext;
import io.effective.retrieval.core.api.plugin.ResolutionKeyDeriver;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.api.plugin.RoleClassifier;
import io.effective.retrieval.core.api.version.VersionConflictPlan;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.PluginStatus;
import io.effective.retrieval.plugin.webxml.WebXmlRetrievalPlugin;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness.IndexCapture;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness.RunType;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 477 (FR-005, US3, spec TQ-003): an index written by {@code web-xml} 0.1.0, which still extracted
 * a test-fixture {@code web.xml} outside the resolved roots, fully re-extracts under 0.2.0 and loses it.
 *
 * <p>The legacy state is reproduced by {@link Legacy} (plan D9): the real plugin with version
 * {@code 0.1.0}, whose artifact extractor returns the live output plus what the live extractor reads from
 * the fixture through a resolved root. A resolved root's walk applies no test filter, so the second call
 * yields exactly the fixture's artifacts, built by the real per-file code; the union is what an old jar
 * left in the index. Reverting only the version bump turns run 2 into a NOOP that keeps the fixture.
 */
class WebXmlNameWalkUpgradeTest {

    private static final String PLUGIN_ID = "web-xml";
    private static final String LEGACY_VERSION = "0.1.0";
    private static final String APP = "app/src/main/webapp/WEB-INF/web.xml";
    private static final String FIXTURE_DIR = "mod/src/test/resources";
    private static final String FIXTURE = FIXTURE_DIR + "/web.xml";
    private static final String FIXTURE_SERVLET = "web.servlet:" + FIXTURE + "#fixture";
    private static final String APP_SERVLET = "web.servlet:" + APP + "#app";
    private static final String PHANTOM = "web.servlet:" + APP + "#phantom";
    private static final String SHRINK_REFUSED = "index.shrink_refused";

    @TempDir
    Path work;

    @Test
    void legacyVersionIndexFullyReExtractsAndDropsTheTestFixture() throws IOException {
        Path root = fixture("proj");

        IndexingManifest first = IncrementalOracleHarness.index(root, List.of(new Legacy(new WebXmlRetrievalPlugin(), false)));

        assertThat(version(first)).isEqualTo(LEGACY_VERSION);
        assertThat(IncrementalOracleHarness.capture(root).artifactsById()).containsKeys(FIXTURE_SERVLET, APP_SERVLET);

        IndexingManifest second = IncrementalOracleHarness.index(root, plugins());

        // A NOOP republishes the prior run's diagnostics, so the absence of INCREMENTAL_NOOP and a new
        // generation are what tell a rebuild from a NOOP (as in NestedPluginRootsUpgradeTest).
        assertThat(second.diagnostics()).noneMatch(d -> d.code().equals(IndexDiagnosticCodes.INCREMENTAL_NOOP));
        // FR-009: the fixture's loss is declared withdrawn, so the shrink guard (337) publishes the run.
        assertThat(second.diagnostics()).noneMatch(d -> d.code().equals(SHRINK_REFUSED));
        assertThat(second.generationId()).isNotEqualTo(first.generationId());
        assertThat(IncrementalOracleHarness.runType(second)).isEqualTo(RunType.INCREMENTAL_FALLBACK);
        assertThat(NestedPluginRootsRuntimeTest.fallbackReason(second)).isEqualTo("plugin_version_changed");
        // The live plugin's version (477 moved it to 0.2.0; 504 to 0.2.1): the upgrade lands on it.
        assertThat(version(second)).isEqualTo(new WebXmlRetrievalPlugin().descriptor().version());
        IndexCapture after = IncrementalOracleHarness.capture(root);
        assertThat(after.artifactsById()).doesNotContainKey(FIXTURE_SERVLET).containsKey(APP_SERVLET);
        IndexCapture fresh = freshFullIndex(root, "fresh");
        assertThat(after.artifactsById()).isEqualTo(fresh.artifactsById());
        assertThat(after.linksByKey()).isEqualTo(fresh.linksByKey());

        IndexingManifest third = IncrementalOracleHarness.index(root, plugins());

        assertThat(third.diagnostics()).anyMatch(d -> d.code().equals(IndexDiagnosticCodes.INCREMENTAL_NOOP));
        assertThat(third.generationId()).isEqualTo(second.generationId());
    }

    @Test
    void aLossThe477RulesDoNotExplainIsStillRefused() throws IOException {
        Path root = fixture("phantom");
        IndexingManifest first = IncrementalOracleHarness.index(root,
                List.of(new Legacy(new WebXmlRetrievalPlugin(), true)));
        assertThat(IncrementalOracleHarness.capture(root).artifactsById()).containsKeys(PHANTOM, FIXTURE_SERVLET);

        IndexingManifest second = IncrementalOracleHarness.index(root, plugins());

        // US3 scenario 3: the phantom sits in an unchanged, non-test file the walk reads, so nothing
        // explains its loss; the withdrawal must not launder it, and the old generation keeps serving.
        // Exactly one artifact is unaccounted: the fixture's two are withdrawn and only the phantom is not.
        // A withdrawal that returned nothing would leave 3 (diff r1, Opus).
        assertThat(second.diagnostics()).filteredOn(d -> d.code().equals(SHRINK_REFUSED))
                .singleElement()
                .satisfies(d -> assertThat(d.details()).containsEntry(IndexDiagnosticCodes.SHRINK_DETAIL_UNACCOUNTED, 1));
        assertThat(IncrementalOracleHarness.capture(root).artifactsById()).containsKeys(PHANTOM, FIXTURE_SERVLET);
        assertThat(second.generationId()).isEqualTo(first.generationId());
    }

    @Test
    void editingAWalkedWebXmlIsAnIncrementalRunThatEqualsAFreshIndex() throws IOException {
        Path root = fixture("edit");
        IncrementalOracleHarness.index(root, plugins());

        NestedPluginRootsRuntimeTest.write(root, APP, webXml("app", "added"));
        IndexingManifest second = IncrementalOracleHarness.index(root, plugins());

        // app/ is outside every default root, so its file reaches the index only through the walk; the
        // changed-file acceptor must still admit it on an incremental run.
        assertThat(IncrementalOracleHarness.runType(second)).isEqualTo(RunType.INCREMENTAL_REINDEX);
        IndexCapture after = IncrementalOracleHarness.capture(root);
        assertThat(after.artifactsById()).containsKeys(APP_SERVLET, "web.servlet:" + APP + "#added")
                .doesNotContainKey(FIXTURE_SERVLET);
        IndexCapture fresh = freshFullIndex(root, "edit-fresh");
        assertThat(after.artifactsById()).isEqualTo(fresh.artifactsById());
        assertThat(after.linksByKey()).isEqualTo(fresh.linksByKey());
    }

    private static List<RetrievalPlugin> plugins() {
        return List.of(new WebXmlRetrievalPlugin());
    }

    /** {@code app/…/web.xml} is reached only by the walk; {@code mod/src/test/resources/web.xml} is a test fixture. */
    private Path fixture(String name) throws IOException {
        Path root = Files.createDirectories(work.resolve(name));
        NestedPluginRootsRuntimeTest.write(root, APP, webXml("app"));
        NestedPluginRootsRuntimeTest.write(root, FIXTURE, webXml("fixture"));
        return root;
    }

    private static String webXml(String... servlets) {
        StringBuilder xml = new StringBuilder("<?xml version=\"1.0\"?>\n<web-app>\n");
        for (String servlet : servlets) {
            xml.append("<servlet><servlet-name>").append(servlet).append("</servlet-name>")
                    .append("<servlet-class>com.acme.").append(servlet).append("</servlet-class></servlet>\n")
                    .append("<servlet-mapping><servlet-name>").append(servlet).append("</servlet-name>")
                    .append("<url-pattern>/").append(servlet).append("</url-pattern></servlet-mapping>\n");
        }
        return xml.append("</web-app>\n").toString();
    }

    private IndexCapture freshFullIndex(Path root, String name) throws IOException {
        Path fresh = Files.createDirectories(work.resolve(name));
        IncrementalOracleHarness.copyTreeExcludingWorkspace(root, fresh);
        IncrementalOracleHarness.index(fresh, plugins());
        return IncrementalOracleHarness.capture(fresh);
    }

    private static String version(IndexingManifest manifest) {
        return manifest.pluginStatuses().stream()
                .filter(s -> s.pluginId().equals(PLUGIN_ID))
                .map(PluginStatus::version)
                .findFirst()
                .orElse("<absent>");
    }

    /** The real plugin as a 0.1.0 jar ran it: same descriptor except the version, plus the test fixture. */
    private static final class Legacy implements RetrievalPlugin {
        private final RetrievalPlugin delegate;
        private final boolean phantom;

        /** {@code phantom} adds a servlet at {@link #APP}'s path that no released version extracts. */
        Legacy(RetrievalPlugin delegate, boolean phantom) {
            this.delegate = delegate;
            this.phantom = phantom;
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
                    .<ArtifactExtractor>map(extractor -> (projectRoot, context) -> {
                        List<Artifact> artifacts = new ArrayList<>(extractor.extract(projectRoot, context));
                        artifacts.addAll(extractor.extract(projectRoot, fixtureScoped(projectRoot, context)));
                        if (phantom) {
                            artifacts.stream().filter(a -> a.id().equals(APP_SERVLET)).findFirst()
                                    .map(a -> new Artifact(PHANTOM, a.kind(), a.module(), "phantom", a.qualifiedName(),
                                            a.summary(), a.searchableText(), a.sourceLocation(), a.fields(),
                                            a.producer(), a.generationId(), a.evidence()))
                                    .ifPresent(artifacts::add);
                        }
                        return artifacts;
                    })
                    .toList();
        }

        /** The run's context with the scope fixed to the fixture's directory; its diagnostics are dropped. */
        private static ExtractionContext fixtureScoped(Path projectRoot, ExtractionContext context) {
            ProjectProfile profile = new ProjectProfile("legacy", projectRoot, List.of(), List.of(),
                    Map.of(PLUGIN_ID, Map.of("roots", List.of(FIXTURE_DIR))),
                    List.of(), Map.of(), null);
            ExtractionContext scoped = new ExtractionContext(profile, context.artifactLookup());
            scoped.setFileSelector(context.fileSelector());
            scoped.setPluginFileSelector(context.pluginFileSelector());
            return scoped;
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
