package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ManualLinkDiagnosticCodes;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 101 Phase 2: the emit + validate matrix. Each test indexes a fixture project whose plugin
 * produces the named artifacts, with a {@code manualLinks} block written to {@code retrieval-profile.yml},
 * then asserts on the on-disk graph snapshot + the manifest diagnostics (the real served surfaces).
 */
class IndexingCoordinatorManualLinkEmitTest {

    @TempDir
    Path tempDir;

    // ---- helpers -----------------------------------------------------------------------------

    /** A plugin that emits one artifact per supplied id (kind taken from the id prefix before ':'). */
    private RetrievalPlugin artifactPlugin(String id, List<String> linkTypes, List<String> artifactIds) {
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor(id, "0.1.0", List.of(), List.of(), List.of(),
                        linkTypes, List.of(), List.of(), List.of(), List.of());
            }

            @Override
            public List<ArtifactExtractor> artifactExtractors() {
                return List.of((projectRoot, context) -> artifactIds.stream()
                        .map(artifactId -> artifact(id, artifactId, context.projectProfile().profileHash()))
                        .toList());
            }

            @Override
            public List<LinkExtractor> linkExtractors() {
                return List.of();
            }
        };
    }

    private Artifact artifact(String pluginId, String artifactId, String generationId) {
        String kind = artifactId.contains(":") ? artifactId.substring(0, artifactId.indexOf(':')) : "node";
        Evidence evidence = new Evidence(pluginId, "src/" + artifactId, 1, 1, "x", "test artifact",
                Confidence.EXACT);
        return new Artifact(artifactId, kind, "root", artifactId, artifactId,
                "Artifact " + artifactId, artifactId, "src/" + artifactId, Map.of(), pluginId,
                generationId, List.of(evidence));
    }

    private IndexingManifest index(List<RetrievalPlugin> plugins, String manualLinksYaml) throws Exception {
        Files.writeString(tempDir.resolve("retrieval-profile.yml"), manualLinksYaml);
        IndexingCoordinator coordinator = new IndexingCoordinator(new LuceneArtifactSearch(),
                new GraphSnapshotStore(), new IndexingManifestStore(), plugins);
        return coordinator.index(tempDir);
    }

    private GraphSnapshot loadSnapshot() {
        return new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(tempDir));
    }

    private List<Link> allLinks(GraphSnapshot snapshot) {
        List<Link> links = new ArrayList<>();
        snapshot.linksUnboundedScan().forEach(links::add);
        return links;
    }

    private List<Diagnostic> diagnostics(IndexingManifest manifest, String code) {
        return manifest.diagnostics().stream().filter(d -> code.equals(d.code())).toList();
    }

    // ---- T009: valid emission ----------------------------------------------------------------

    @Test
    void validSpecEmitsExactlyOneManualLinkWithDeterministicIdAndEvidence() throws Exception {
        RetrievalPlugin plugin = artifactPlugin("p", List.of("configures"), List.of(
                "global_property:connection.pool.timeout", "spring.bean:dataSource"));
        IndexingManifest manifest = index(List.of(plugin), """
                manualLinks:
                  - from: "global_property:connection.pool.timeout"
                    to: "spring.bean:dataSource"
                    type: "configures"
                    rationale: "Pool timeout is read by dataSource on startup"
                """);

        List<Link> manualLinks = allLinks(loadSnapshot()).stream()
                .filter(l -> l.confidence() == Confidence.MANUAL).toList();
        assertThat(manualLinks).hasSize(1);
        Link link = manualLinks.get(0);
        assertThat(link.id()).isEqualTo(
                "manual:configures:global_property:connection.pool.timeout->spring.bean:dataSource");
        assertThat(link.sourceId()).isEqualTo("global_property:connection.pool.timeout");
        assertThat(link.targetId()).isEqualTo("spring.bean:dataSource");
        assertThat(link.type()).isEqualTo("configures");
        assertThat(link.confidence()).isEqualTo(Confidence.MANUAL);
        assertThat(link.reason()).isEqualTo("Pool timeout is read by dataSource on startup");
        assertThat(link.producer()).isEqualTo("retrieval-profile");
        assertThat(link.fields())
                .containsEntry("resolutionStrategy", "MANUAL")
                .containsEntry("candidateCount", 1);
        assertThat(link.evidence()).hasSize(1);
        Evidence evidence = link.evidence().get(0);
        assertThat(evidence.producer()).isEqualTo("retrieval-profile");
        assertThat(evidence.sourcePath()).isEqualTo("retrieval-profile.yml");
        assertThat(evidence.confidence()).isEqualTo(Confidence.MANUAL);
        assertThat(evidence.reason()).isEqualTo("Pool timeout is read by dataSource on startup");
        assertThat(evidence.lineStart()).isNull();
        assertThat(evidence.lineEnd()).isNull();
        assertThat(evidence.snippet()).isNull();
        // aggregate emitted INFO == 1
        assertThat(diagnostics(manifest, ManualLinkDiagnosticCodes.EMITTED))
                .singleElement()
                .satisfies(d -> assertThat(d.severity()).isEqualTo(DiagnosticSeverity.INFO));
    }

    // ---- T010: the five reject paths ---------------------------------------------------------

    private long manualLinkCount() {
        return allLinks(loadSnapshot()).stream().filter(l -> l.confidence() == Confidence.MANUAL).count();
    }

    @Test
    void unresolvedFromOrToEmitsUnresolvedWarnAndZeroLinks() throws Exception {
        RetrievalPlugin plugin = artifactPlugin("p", List.of("configures"), List.of("a:1"));
        IndexingManifest manifest = index(List.of(plugin), """
                manualLinks:
                  - from: "a:1"
                    to: "missing:99"
                    type: "configures"
                    rationale: "points at a non-existent artifact"
                """);

        assertThat(diagnostics(manifest, ManualLinkDiagnosticCodes.UNRESOLVED))
                .singleElement()
                .satisfies(d -> {
                    assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
                    assertThat(d.message()).contains("missing:99")
                            .contains("points at a non-existent artifact");
                });
        assertThat(manualLinkCount()).isZero();
        assertThat(diagnostics(manifest, ManualLinkDiagnosticCodes.EMITTED)).isEmpty();
    }

    @Test
    void blankFromAndBlankToBothEmitUnresolvedWarnAndZeroLinks() throws Exception {
        RetrievalPlugin plugin = artifactPlugin("p", List.of("configures"), List.of("a:1", "b:2"));
        IndexingManifest manifest = index(List.of(plugin), """
                manualLinks:
                  - from: "   "
                    to: "b:2"
                    type: "configures"
                    rationale: "blank from"
                  - from: "a:1"
                    to: ""
                    type: "configures"
                    rationale: "blank to"
                """);

        assertThat(diagnostics(manifest, ManualLinkDiagnosticCodes.UNRESOLVED))
                .hasSize(2)
                .allSatisfy(d -> assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN));
        assertThat(manualLinkCount()).isZero();
    }

    @Test
    void missingRationaleEmitsMissingRationaleWarnAndZeroLinks() throws Exception {
        RetrievalPlugin plugin = artifactPlugin("p", List.of("configures"), List.of("a:1", "b:2"));
        IndexingManifest manifest = index(List.of(plugin), """
                manualLinks:
                  - from: "a:1"
                    to: "b:2"
                    type: "configures"
                    rationale: "   "
                """);

        assertThat(diagnostics(manifest, ManualLinkDiagnosticCodes.MISSING_RATIONALE))
                .singleElement()
                .satisfies(d -> assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN));
        assertThat(manualLinkCount()).isZero();
    }

    @Test
    void selfLinkEmitsSelfLinkWarnAndZeroLinks() throws Exception {
        RetrievalPlugin plugin = artifactPlugin("p", List.of("configures"), List.of("a:1"));
        IndexingManifest manifest = index(List.of(plugin), """
                manualLinks:
                  - from: "a:1"
                    to: "a:1"
                    type: "configures"
                    rationale: "self loop"
                """);

        assertThat(diagnostics(manifest, ManualLinkDiagnosticCodes.SELF_LINK))
                .singleElement()
                .satisfies(d -> assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN));
        assertThat(manualLinkCount()).isZero();
    }

    @Test
    void selfLinkRuleTakesPrecedenceOverMissingRationaleFirstFailingRuleWins() throws Exception {
        // ONE entry that violates BOTH self-link (from == to, a valid resolvable artifact id) AND
        // missing-rationale (blank rationale). The emitter validates blank → self → rationale → type →
        // resolve, "first failing rule wins" with a continue per rule. So the self check must fire and
        // short-circuit BEFORE the rationale check: EXACTLY one manual_link.self_link (WARN) and ZERO
        // manual_link.missing_rationale. This locks the documented order so a refactor cannot silently
        // reorder self vs rationale.
        RetrievalPlugin plugin = artifactPlugin("p", List.of("configures"), List.of("a:1"));
        IndexingManifest manifest = index(List.of(plugin), """
                manualLinks:
                  - from: "a:1"
                    to: "a:1"
                    type: "configures"
                    rationale: "   "
                """);

        assertThat(diagnostics(manifest, ManualLinkDiagnosticCodes.SELF_LINK))
                .singleElement()
                .satisfies(d -> assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN));
        assertThat(diagnostics(manifest, ManualLinkDiagnosticCodes.MISSING_RATIONALE)).isEmpty();
        assertThat(manualLinkCount()).isZero();
    }

    @Test
    void unknownBareTypeEmitsInvalidTypeWarnAndZeroLinks() throws Exception {
        RetrievalPlugin plugin = artifactPlugin("p", List.of("configures"), List.of("a:1", "b:2"));
        IndexingManifest manifest = index(List.of(plugin), """
                manualLinks:
                  - from: "a:1"
                    to: "b:2"
                    type: "controls"
                    rationale: "unknown bare type"
                """);

        assertThat(diagnostics(manifest, ManualLinkDiagnosticCodes.INVALID_TYPE))
                .singleElement()
                .satisfies(d -> assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN));
        assertThat(manualLinkCount()).isZero();
    }

    // ---- T011: duplicate(triple) + I1 id-collision -------------------------------------------

    @Test
    void duplicateTripleEmitsOneLinkAndOneDuplicateInfo() throws Exception {
        RetrievalPlugin plugin = artifactPlugin("p", List.of("configures"), List.of("a:1", "b:2"));
        IndexingManifest manifest = index(List.of(plugin), """
                manualLinks:
                  - from: "a:1"
                    to: "b:2"
                    type: "configures"
                    rationale: "first"
                  - from: "a:1"
                    to: "b:2"
                    type: "configures"
                    rationale: "second (duplicate triple)"
                """);

        assertThat(manualLinkCount()).isEqualTo(1);
        assertThat(diagnostics(manifest, ManualLinkDiagnosticCodes.DUPLICATE))
                .singleElement()
                .satisfies(d -> assertThat(d.severity()).isEqualTo(DiagnosticSeverity.INFO));
        // emitted count counts the single appended link, not the skipped duplicate
        assertThat(diagnostics(manifest, ManualLinkDiagnosticCodes.EMITTED))
                .singleElement()
                .satisfies(d -> assertThat(d.message()).contains("1 manual link"));
    }

    @Test
    void twoDistinctTriplesWhoseRenderedIdsCollideYieldTwoLinksAndZeroDuplicate() throws Exception {
        // Both ids contain '->' so the rendered "manual:<type>:<from>-><to>" string is non-injective:
        //   triple A: from="x", type="t", to="a->b"   → "manual:t:x->a->b"
        //   triple B: from="x->a", type="t", to="b"   → "manual:t:x->a->b"  (SAME rendered id)
        // The in-run dedup key is the TRIPLE, so both must emit (TWO links, ZERO duplicate).
        // ids carry a kind prefix (k:) AND embed '->', engineered so the two distinct triples render to
        // the SAME id string "manual:t:k:x->k:a->k:b":
        //   triple A: from="k:x",      to="k:a->k:b" → "manual:t:k:x->k:a->k:b"
        //   triple B: from="k:x->k:a", to="k:b"      → "manual:t:k:x->k:a->k:b"
        RetrievalPlugin plugin = artifactPlugin("p", List.of("t"),
                List.of("k:x", "k:a->k:b", "k:x->k:a", "k:b"));
        IndexingManifest manifest = index(List.of(plugin), """
                manualLinks:
                  - from: "k:x"
                    to: "k:a->k:b"
                    type: "t"
                    rationale: "triple A"
                  - from: "k:x->k:a"
                    to: "k:b"
                    type: "t"
                    rationale: "triple B"
                """);

        // Snapshot dedups by sourceId|type|targetId too, so two distinct triples = two snapshot links.
        assertThat(manualLinkCount()).isEqualTo(2);
        assertThat(diagnostics(manifest, ManualLinkDiagnosticCodes.DUPLICATE)).isEmpty();
        assertThat(diagnostics(manifest, ManualLinkDiagnosticCodes.EMITTED))
                .singleElement()
                .satisfies(d -> assertThat(d.message()).contains("2 manual link"));
    }

    // ---- T012: I2 whitespace boundary --------------------------------------------------------

    @Test
    void whitespacePaddedFromResolvesIdenticallyToTheTrimmedId() throws Exception {
        RetrievalPlugin plugin = artifactPlugin("p", List.of("configures"), List.of("a:1", "b:2"));
        index(List.of(plugin), """
                manualLinks:
                  - from: "  a:1  "
                    to: "b:2"
                    type: "  configures  "
                    rationale: "  padded everywhere  "
                """);

        List<Link> manualLinks = allLinks(loadSnapshot()).stream()
                .filter(l -> l.confidence() == Confidence.MANUAL).toList();
        assertThat(manualLinks).hasSize(1);
        Link link = manualLinks.get(0);
        assertThat(link.sourceId()).isEqualTo("a:1");
        assertThat(link.targetId()).isEqualTo("b:2");
        assertThat(link.type()).isEqualTo("configures");
        assertThat(link.reason()).isEqualTo("padded everywhere");
        assertThat(link.id()).isEqualTo("manual:configures:a:1->b:2");
    }

    // ---- T013: type-policy matrix (I3 AND-gate) ----------------------------------------------

    @Test
    void typePolicyMatrixIsAnIndependentAndOfPolicyAndSyntacticValidity() throws Exception {
        RetrievalPlugin plugin = artifactPlugin("p", List.of("configures"), List.of(
                "a:1", "b:2", "c:3", "d:4", "e:5", "f:6", "g:7", "h:8", "i:9", "j:10"));
        // known accepted; manual.owns accepted; bare unknown rejected; Has-Risk rejected;
        // manual.Has-Risk rejected (manual-prefixed BUT syntactically invalid → proves independent AND).
        IndexingManifest manifest = index(List.of(plugin), """
                manualLinks:
                  - from: "a:1"
                    to: "b:2"
                    type: "configures"
                    rationale: "known engine type accepted"
                  - from: "c:3"
                    to: "d:4"
                    type: "manual.owns"
                    rationale: "manual-prefixed valid accepted"
                  - from: "e:5"
                    to: "f:6"
                    type: "controls"
                    rationale: "bare unknown rejected"
                  - from: "g:7"
                    to: "h:8"
                    type: "Has-Risk"
                    rationale: "syntactically invalid bare rejected"
                  - from: "i:9"
                    to: "j:10"
                    type: "manual.Has-Risk"
                    rationale: "manual-prefixed but syntactically invalid rejected"
                """);

        List<Link> manualLinks = allLinks(loadSnapshot()).stream()
                .filter(l -> l.confidence() == Confidence.MANUAL).toList();
        assertThat(manualLinks).extracting(Link::type)
                .containsExactlyInAnyOrder("configures", "manual.owns");
        // three rejections, all manual_link.invalid_type
        assertThat(diagnostics(manifest, ManualLinkDiagnosticCodes.INVALID_TYPE))
                .hasSize(3)
                .allSatisfy(d -> assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN));
        assertThat(diagnostics(manifest, ManualLinkDiagnosticCodes.EMITTED))
                .singleElement()
                .satisfies(d -> assertThat(d.message()).contains("2 manual link"));
    }

    @Test
    void invalidTypeIsCaughtBeforeTheLinkCtorAndNeverThrows() {
        RetrievalPlugin plugin = artifactPlugin("p", List.of("configures"), List.of("a:1", "b:2"));
        // manual.Has-Risk would throw in the Link ctor (requireLinkType); the emitter must pre-reject it.
        assertThatCode(() -> index(List.of(plugin), """
                manualLinks:
                  - from: "a:1"
                    to: "b:2"
                    type: "manual.Has-Risk"
                    rationale: "must not throw"
                """)).doesNotThrowAnyException();
        assertThat(manualLinkCount()).isZero();
    }
}
