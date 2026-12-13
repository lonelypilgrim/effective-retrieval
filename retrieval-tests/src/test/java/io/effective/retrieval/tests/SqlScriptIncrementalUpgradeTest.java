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
import io.effective.retrieval.plugin.sql.SqlSchemaRetrievalPlugin;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness.IndexCapture;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness.RunType;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 509 (SC-006, US4, plan R6): the script facts follow edits and deletions incrementally, and an
 * index written by sql-schema 0.1.0 upgrades without {@code --force}.
 *
 * <p>The 0.1.0 state is reproduced by {@link Legacy}: the real plugin with {@code version = "0.1.0"}, whose
 * extractor drops every {@code sql.script} and re-mints the old identity defect, a single {@code db.table}
 * named {@code IF} for both {@code CREATE TABLE IF NOT EXISTS} statements. Run 2 must therefore both GAIN
 * artifacts and LOSE one from a file that did not change.
 */
class SqlScriptIncrementalUpgradeTest {

    private static final String LEGACY_VERSION = "0.1.0";
    private static final String OLD_IF = "db.table:catalog=@missing;schema=@missing;table=u:IF";
    private static final String AUDIT = "db.table:catalog=@missing;schema=@missing;table=u:ACME_AUDIT";
    private static final String AUDIT_LOG = "db.table:catalog=@missing;schema=u:ACME;table=u:AUDIT_LOG";
    private static final String V2 = "sql.script:db/V2__orders.sql";
    private static final String PHANTOM = "db.table:catalog=@missing;schema=@missing;table=u:ACME_PHANTOM";
    private static final String ORDER = "db.table:catalog=@missing;schema=@missing;table=u:ACME_ORDER";

    @TempDir
    Path work;

    @Test
    void editingAScriptUpdatesOnlyItsFactsAndEqualsAFreshIndex() throws IOException {
        Path root = fixture("edit", "scripts");
        IncrementalOracleHarness.index(root, plugins());
        Path v2 = root.resolve("db/V2__orders.sql");
        List<String> lines = new ArrayList<>(Files.readAllLines(v2));
        lines.removeIf(l -> l.startsWith("CREATE UNIQUE INDEX IDX_ACME_ORDER_DATE"));
        Files.write(v2, lines);

        IncrementalOracleHarness.index(root, plugins());

        IndexCapture after = IncrementalOracleHarness.capture(root);
        IndexCapture fresh = freshFullIndex(root, "edit-fresh");
        assertThat(after.artifactsById()).isEqualTo(fresh.artifactsById());
        assertThat(after.linksByKey()).isEqualTo(fresh.linksByKey());
        assertThat(String.valueOf(after.artifactsById().get(V2))).doesNotContain("IDX_ACME_ORDER_DATE");
    }

    @Test
    void deletingAScriptRemovesItAndItsLinks() throws IOException {
        Path root = fixture("delete", "scripts");
        IncrementalOracleHarness.index(root, plugins());
        Files.delete(root.resolve("db/V2__orders.sql"));

        IncrementalOracleHarness.index(root, plugins());

        IndexCapture after = IncrementalOracleHarness.capture(root);
        assertThat(after.artifactsById()).doesNotContainKey(V2);
        assertThat(after.linksByKey().keySet()).noneMatch(k -> k.contains(V2));
        IndexCapture fresh = freshFullIndex(root, "delete-fresh");
        assertThat(after.artifactsById()).isEqualTo(fresh.artifactsById());
        assertThat(after.linksByKey()).isEqualTo(fresh.linksByKey());
    }

    @Test
    void aLegacyIndexUpgradesWithoutForceGainingScriptsAndLosingTheIfTable() throws IOException {
        Path root = fixture("upgrade", "scripts");
        IndexingManifest first = IncrementalOracleHarness.index(root, List.of(new Legacy(new SqlSchemaRetrievalPlugin(), false)));
        IndexCapture before = IncrementalOracleHarness.capture(root);
        assertThat(before.artifactsById()).containsKey(OLD_IF).doesNotContainKeys(AUDIT, AUDIT_LOG, V2);

        IndexingManifest second = IncrementalOracleHarness.index(root, plugins());

        assertThat(second.diagnostics()).noneMatch(d -> d.code().equals(IndexDiagnosticCodes.INCREMENTAL_NOOP));
        assertThat(second.generationId()).isNotEqualTo(first.generationId());
        assertThat(IncrementalOracleHarness.runType(second)).isEqualTo(RunType.INCREMENTAL_FALLBACK);
        assertThat(NestedPluginRootsRuntimeTest.fallbackReason(second)).isEqualTo("plugin_version_changed");
        IndexCapture after = IncrementalOracleHarness.capture(root);
        assertThat(after.artifactsById()).containsKeys(AUDIT, AUDIT_LOG, V2).doesNotContainKey(OLD_IF);
        IndexCapture fresh = freshFullIndex(root, "upgrade-fresh");
        assertThat(after.artifactsById()).isEqualTo(fresh.artifactsById());
        assertThat(after.linksByKey()).isEqualTo(fresh.linksByKey());
    }

    /**
     * Plan R6: the 337 shrink guard counts NET loss. In {@code ifcollapse} the IF NOT EXISTS statement names a
     * table another file also creates and no file gains a script, so the upgrade's only change is that
     * {@code db.table:IF} disappears from a byte-identical file: a real net loss the change set cannot
     * explain. It must still publish, without {@code --force}.
     */
    @Test
    void aLegacyIfTableWhoseRealNameAlreadyExistsIsWithdrawnNotRefused() throws IOException {
        Path root = fixture("collapse", "ifcollapse");
        IndexingManifest first = IncrementalOracleHarness.index(root, List.of(new Legacy(new SqlSchemaRetrievalPlugin(), false)));
        assertThat(IncrementalOracleHarness.capture(root).artifactsById()).containsKeys(OLD_IF, ORDER);

        IndexingManifest second = IncrementalOracleHarness.index(root, plugins());

        assertThat(second.diagnostics()).noneMatch(d -> d.code().equals(IndexDiagnosticCodes.SHRINK_REFUSED) || d.code().equals(IndexDiagnosticCodes.SHRINK_OVERRIDE));
        assertThat(second.generationId()).isNotEqualTo(first.generationId());
        assertThat(NestedPluginRootsRuntimeTest.fallbackReason(second)).isEqualTo("plugin_version_changed");
        IndexCapture after = IncrementalOracleHarness.capture(root);
        assertThat(after.artifactsById()).containsKey(ORDER).doesNotContainKey(OLD_IF);
        IndexCapture fresh = freshFullIndex(root, "collapse-fresh");
        assertThat(after.artifactsById()).isEqualTo(fresh.artifactsById());
        assertThat(after.linksByKey()).isEqualTo(fresh.linksByKey());
    }

    /** The withdrawal names only IF NOT EXISTS ids; a loss it does not explain is still refused. */
    @Test
    void aLossTheWithdrawalDoesNotExplainIsStillRefused() throws IOException {
        Path root = fixture("phantom", "ifcollapse");
        IndexingManifest first = IncrementalOracleHarness.index(root,
                List.of(new Legacy(new SqlSchemaRetrievalPlugin(), true)));
        assertThat(IncrementalOracleHarness.capture(root).artifactsById()).containsKeys(OLD_IF, PHANTOM);

        IndexingManifest second = IncrementalOracleHarness.index(root, plugins());

        // Two ids go (IF and the phantom); only IF is withdrawn, so exactly one is unaccounted. A
        // withdrawal that named nothing would leave 2, and one that named every lost id would leave 0.
        assertThat(second.diagnostics()).filteredOn(d -> d.code().equals(IndexDiagnosticCodes.SHRINK_REFUSED))
                .singleElement()
                .satisfies(d -> assertThat(d.details()).containsEntry(IndexDiagnosticCodes.SHRINK_DETAIL_UNACCOUNTED, 1));
        assertThat(second.generationId()).isEqualTo(first.generationId());
    }

    private static List<RetrievalPlugin> plugins() {
        return List.of(new SqlSchemaRetrievalPlugin());
    }

    private Path fixture(String name, String resource) throws IOException {
        Path root = Files.createDirectories(work.resolve(name));
        try {
            Path source = Path.of(SqlScriptIncrementalUpgradeTest.class.getResource("/509/" + resource).toURI());
            try (Stream<Path> walk = Files.walk(source)) {
                for (Path path : walk.toList()) {
                    Path dest = root.resolve(source.relativize(path).toString());
                    if (Files.isDirectory(path)) {
                        Files.createDirectories(dest);
                    } else {
                        Files.copy(path, dest);
                    }
                }
            }
        } catch (URISyntaxException ex) {
            throw new IllegalStateException(ex);
        }
        return root;
    }

    private IndexCapture freshFullIndex(Path root, String name) throws IOException {
        Path fresh = Files.createDirectories(work.resolve(name));
        IncrementalOracleHarness.copyTreeExcludingWorkspace(root, fresh);
        IncrementalOracleHarness.index(fresh, plugins());
        return IncrementalOracleHarness.capture(fresh);
    }

    /** sql-schema as the 0.1.0 jar ran it: no scripts, and IF NOT EXISTS minted one table named IF. */
    private static final class Legacy implements RetrievalPlugin {
        private final RetrievalPlugin delegate;
        private final boolean phantom;

        /** {@code phantom}: also mint a table from a.sql that the live plugin never produces. */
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
                    .<ArtifactExtractor>map(extractor -> (projectRoot, context) -> legacy(
                            extractor.extract(projectRoot, context), phantom))
                    .toList();
        }

        /** Each IF NOT EXISTS table became one artifact with the id {@code IF}, as 0.1.0 minted it. */
        private static List<Artifact> legacy(List<Artifact> artifacts, boolean phantom) {
            List<Artifact> out = new ArrayList<>();
            for (Artifact a : artifacts) {
                if (a.kind().equals("sql.script")) {
                    continue;
                }
                boolean ifNotExists = a.kind().equals("db.table") && a.evidence().stream()
                        .anyMatch(e -> e.snippet().toUpperCase(java.util.Locale.ROOT)
                                .startsWith("CREATE TABLE IF NOT EXISTS "));
                out.add(ifNotExists
                        ? new Artifact(OLD_IF, a.kind(), a.module(), "IF", "IF", "Database table IF",
                                a.searchableText(), a.sourceLocation(), a.fields(), a.producer(), a.generationId(),
                                a.evidence())
                        : a);
                if (phantom && a.kind().equals("db.table") && a.sourceLocation().equals("db/a.sql")) {
                    out.add(new Artifact(PHANTOM, a.kind(), a.module(), "ACME_PHANTOM", "ACME_PHANTOM",
                            "Database table ACME_PHANTOM", a.searchableText(), a.sourceLocation(), a.fields(),
                            a.producer(), a.generationId(), a.evidence()));
                }
            }
            return out;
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
