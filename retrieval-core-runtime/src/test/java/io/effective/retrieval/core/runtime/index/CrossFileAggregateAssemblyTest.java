package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AggregateEvidence;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.RoleClassificationDiagnosticCodes;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 499 (T006, T008): the generic assembly of a declared cross-file aggregate kind, driven
 * through {@link IndexingCoordinator} with a synthetic kind, plus the FR-012 counts.
 *
 * <p>The fixture plugin emits one contribution per "file" for {@code test.aggregate:Ext}; every
 * contribution has the same non-evidence identity, as the SPI contract requires, unless a case breaks
 * it on purpose.
 */
class CrossFileAggregateAssemblyTest {

    private static final String KIND = "test.aggregate";
    private static final String ID = KIND + ":Ext";
    private static final String MERGED = "index.duplicate_artifact_merged";

    private static Evidence site(String path, int line) {
        return new Evidence("fixture", path, line, line, "", "Ext referenced at " + path + ":" + line,
                Confidence.EXACT, EvidencePrecision.PARTIAL_LINE);
    }

    private static List<Evidence> sites(String path, int... lines) {
        List<Evidence> out = new ArrayList<>();
        for (int line : lines) {
            out.add(site(path, line));
        }
        return out;
    }

    private static Artifact contribution(String generationId, List<Evidence> evidence) {
        return contribution("Ext summary", Map.of(), generationId, evidence);
    }

    private static Artifact contribution(String summary, Map<String, Object> fields, String generationId,
            List<Evidence> evidence) {
        return new Artifact(ID, KIND, "root", "Ext", "org.vendor.Ext", summary, "org.vendor.Ext Ext", null,
                fields, "fixture", generationId, evidence);
    }

    private static Artifact ordinary(String id, String path) {
        return new Artifact("test.ordinary:" + id, "test.ordinary", "root", id, id, "s", "t", path, Map.of(),
                "fixture", "gen-1", List.of(site(path, 1)));
    }

    private static RetrievalPlugin plugin(boolean declares, List<Artifact> emitted) {
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor("fixture", "0.1.0", List.of(), List.of(), List.of(), List.of(),
                        List.of(), List.of(), List.of(), List.of());
            }

            @Override
            public List<ArtifactExtractor> artifactExtractors() {
                return List.of((root, context) -> emitted);
            }

            @Override
            public Set<String> crossFileAggregateKinds() {
                return declares ? Set.of(KIND) : Set.of();
            }
        };
    }

    private record Run(IndexingManifest manifest, List<Artifact> artifacts) {
        Artifact byId(String id) {
            return artifacts.stream().filter(a -> a.id().equals(id)).findFirst().orElseThrow();
        }

        long countOf(String id) {
            return artifacts.stream().filter(a -> a.id().equals(id)).count();
        }

        List<Diagnostic> withCode(String code) {
            return manifest.diagnostics().stream().filter(d -> code.equals(d.code())).toList();
        }
    }

    private static Run index(Path root, boolean declares, List<Artifact> emitted) {
        IndexingManifest manifest = new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), List.of(plugin(declares, emitted))).index(root);
        List<Artifact> all = new ArrayList<>();
        new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(root)).artifacts().forEach(all::add);
        return new Run(manifest, all);
    }

    private static List<Evidence> unionOf(List<Artifact> contributions) {
        return contributions.stream().flatMap(c -> c.evidence().stream()).toList();
    }

    private static List<Artifact> threeFiles() {
        return List.of(
                contribution("gen-1", sites("c/C.java", 4, 2)),
                contribution("gen-1", sites("a/A.java", 9, 3)),
                contribution("gen-1", sites("b/B.java", 7)));
    }

    // ---- through the coordinator ----------------------------------------------------------------

    @Test
    void declaredContributionsAssembleSilentlyIntoOneRecord(@TempDir Path root) {
        List<Artifact> emitted = threeFiles();
        Run run = index(root, true, emitted);

        assertThat(run.countOf(ID)).isEqualTo(1);
        Artifact record = run.byId(ID);
        assertThat(record.evidence()).isEqualTo(AggregateEvidence.assemble(unionOf(emitted)));
        assertThat(record.evidence()).extracting(Evidence::sourcePath)
                .containsExactly("a/A.java", "a/A.java", "b/B.java", "c/C.java", "c/C.java");
        assertThat(record.evidence()).extracting(Evidence::lineStart).containsExactly(3, 9, 7, 2, 4);
        // Silent: no merge WARN, no merge summary, no occurrence count.
        assertThat(run.withCode(MERGED)).isEmpty();
        assertThat(run.manifest().diagnosticSummaries()).noneMatch(summary -> MERGED.equals(summary.code()));
        assertThat(record.fields()).doesNotContainKey("duplicateOccurrenceCount");
    }

    @Test
    void anUndeclaredKindKeepsTheOrdinaryVisibleMerge(@TempDir Path root) {
        List<Artifact> emitted = threeFiles();
        Run run = index(root, false, emitted);

        Artifact record = run.byId(ID);
        assertThat(run.countOf(ID)).isEqualTo(1);
        assertThat(run.withCode(MERGED)).hasSize(2);
        assertThat(record.fields().get("duplicateOccurrenceCount")).hasToString("3");
        // The ordinary rule: sortAndCap, no collapse.
        assertThat(record.evidence()).isEqualTo(AggregateEvidence.sortAndCap(unionOf(emitted)));
    }

    @Test
    void aDifferingSummaryViolatesTheContractAndGetsTheOrdinaryMerge(@TempDir Path root) {
        List<Artifact> emitted = List.of(
                contribution("Ext summary", Map.of(), "gen-1", sites("a/A.java", 1)),
                contribution("another summary", Map.of(), "gen-1", sites("b/B.java", 1)));
        Run run = index(root, true, emitted);

        assertThat(run.countOf(ID)).isEqualTo(1);
        assertThat(run.withCode(MERGED)).hasSize(1);
        assertThat(run.byId(ID).fields().get("duplicateOccurrenceCount")).hasToString("2");
    }

    @Test
    void differingFieldsViolateTheContractAndGetTheOrdinaryMerge(@TempDir Path root) {
        List<Artifact> emitted = List.of(
                contribution("Ext summary", Map.of("k", "v1"), "gen-1", sites("a/A.java", 1)),
                contribution("Ext summary", Map.of("k", "v2"), "gen-1", sites("b/B.java", 1)));
        Run run = index(root, true, emitted);

        assertThat(run.withCode(MERGED)).hasSize(1);
        assertThat(run.byId(ID).fields().get("duplicateOccurrenceCount")).hasToString("2");
    }

    @Test
    void anAssembledRecordStillLetsTheOrdinaryMergeHandleOtherCollisions(@TempDir Path root) {
        // Plan mutant #9: the ordinary merge's early return must see the ASSEMBLED list, and a real
        // collision elsewhere must still merge visibly while the aggregate stays silent.
        List<Artifact> emitted = new ArrayList<>(threeFiles());
        emitted.add(ordinary("Dup", "x/X.java"));
        emitted.add(ordinary("Dup", "y/Y.java"));
        Run run = index(root, true, emitted);

        assertThat(run.countOf(ID)).isEqualTo(1);
        assertThat(run.byId(ID).fields()).doesNotContainKey("duplicateOccurrenceCount");
        assertThat(run.byId("test.ordinary:Dup").fields().get("duplicateOccurrenceCount")).hasToString("2");
        assertThat(run.withCode(MERGED)).hasSize(1)
                .allSatisfy(d -> assertThat(d.message()).contains("test.ordinary:Dup"));
    }

    @Test
    void arrivalOrderDoesNotChangeTheIndexedRecord(@TempDir Path a, @TempDir Path b) {
        List<Artifact> forward = threeFiles();
        List<Artifact> reversed = new ArrayList<>(forward);
        Collections.reverse(reversed);
        assertThat(index(a, true, forward).byId(ID)).isEqualTo(index(b, true, reversed).byId(ID));
    }

    // ---- FR-012 counts ---------------------------------------------------------------------------

    @Test
    void pluginStatusAndCensusCountAnAggregateIdOnce(@TempDir Path declared, @TempDir Path undeclared) {
        List<Artifact> emitted = new ArrayList<>(threeFiles());
        emitted.add(ordinary("One", "x/X.java"));
        emitted.add(ordinary("Two", "y/Y.java"));

        IndexingManifest assembled = index(declared, true, emitted).manifest();
        assertThat(assembled.pluginStatuses()).singleElement()
                .satisfies(status -> assertThat(status.artifactCount()).isEqualTo(3));
        assertThat(assembled.coverageCensus().extractorRows()).singleElement()
                .satisfies(row -> assertThat(row.artifactCount()).isEqualTo(3));

        // An undeclared kind keeps today's raw count: every emitted artifact.
        IndexingManifest ordinaryMerge = index(undeclared, false, emitted).manifest();
        assertThat(ordinaryMerge.pluginStatuses()).singleElement()
                .satisfies(status -> assertThat(status.artifactCount()).isEqualTo(5));
    }

    @Test
    void roleUnknownCountsAndSamplesAnAggregateIdOnce(@TempDir Path declared, @TempDir Path undeclared) {
        Diagnostic assembled = unknownFor(index(declared, true, threeFiles()));
        assertThat(assembled.details()).containsEntry("count", 1);
        assertThat(assembled.details().get("sampleIds")).isEqualTo(List.of(ID));

        // Undeclared: today's per-contribution counting is unchanged.
        Diagnostic ordinaryMerge = unknownFor(index(undeclared, false, threeFiles()));
        assertThat(ordinaryMerge.details()).containsEntry("count", 3);
    }

    private static Diagnostic unknownFor(Run run) {
        return run.withCode(RoleClassificationDiagnosticCodes.UNKNOWN).stream()
                .filter(d -> KIND.equals(d.details().get("category")))
                .findFirst().orElseThrow();
    }

    // ---- the assembly rule in isolation ------------------------------------------------------------

    private static final Set<String> KINDS = Set.of(KIND);

    @Test
    void identicalEntriesAcrossContributionsCollapse() {
        Evidence shared = site("a/A.java", 5);
        List<Artifact> out = CrossFileAggregateAssembly.assemble(List.of(
                contribution("gen-1", List.of(shared, site("a/A.java", 6))),
                contribution("gen-1", List.of(shared))), KINDS);
        assertThat(out).singleElement().satisfies(record ->
                assertThat(record.evidence()).containsExactly(shared, site("a/A.java", 6)));
    }

    @Test
    void cappingEachContributionFirstDoesNotChangeTheRecord() {
        // TQ-006: one file above the cap, one below, one far above. The record from the raw per-file
        // lists equals the record from the per-file lists each already assembled (capped) — the
        // property that lets a producer cap its own contribution.
        List<Evidence> a = sites("a/A.java", 30, 1, 29, 2, 28, 3, 27, 4, 26, 5);
        List<Evidence> b = sites("b/B.java", 2, 1);
        List<Evidence> c = sites("0/Z.java", 12, 11, 10, 9, 8, 7, 6, 5, 4, 3, 2, 1);
        Artifact raw = CrossFileAggregateAssembly.assemble(List.of(
                contribution("gen-1", a), contribution("gen-1", b), contribution("gen-1", c)), KINDS).getFirst();
        Artifact capped = CrossFileAggregateAssembly.assemble(List.of(
                contribution("gen-1", AggregateEvidence.assemble(a)),
                contribution("gen-1", AggregateEvidence.assemble(b)),
                contribution("gen-1", AggregateEvidence.assemble(c))), KINDS).getFirst();
        assertThat(capped).isEqualTo(raw);
        assertThat(raw.evidence()).hasSize(AggregateEvidence.CAP)
                .extracting(Evidence::sourcePath).containsOnly("0/Z.java");
    }

    @Test
    void aSingletonIsNormalised() {
        List<Evidence> messy = new ArrayList<>(sites("a/A.java", 10, 9, 8, 7, 6, 5, 4, 3, 2, 1));
        messy.add(site("a/A.java", 1));
        Artifact record = CrossFileAggregateAssembly.assemble(List.of(contribution("gen-1", messy)), KINDS)
                .getFirst();
        assertThat(record.evidence()).extracting(Evidence::lineStart).containsExactly(1, 2, 3, 4, 5, 6, 7, 8);
    }

    @Test
    void theGenerationIdComesFromTheContributionHoldingTheFirstEntry() {
        Artifact later = contribution("gen-a", sites("b/B.java", 1));
        Artifact first = contribution("gen-z", sites("a/A.java", 1));
        assertThat(CrossFileAggregateAssembly.assemble(List.of(later, first), KINDS).getFirst().generationId())
                .isEqualTo("gen-z");
        assertThat(CrossFileAggregateAssembly.assemble(List.of(first, later), KINDS).getFirst().generationId())
                .isEqualTo("gen-z");
    }

    @Test
    void aTieOnTheFirstEntryGoesToTheMinimumGenerationId() {
        Evidence shared = site("a/A.java", 1);
        Artifact z = contribution("gen-z", List.of(shared));
        Artifact c = contribution("gen-c", List.of(shared, site("b/B.java", 2)));
        assertThat(CrossFileAggregateAssembly.assemble(List.of(z, c), KINDS).getFirst().generationId())
                .isEqualTo("gen-c");
        assertThat(CrossFileAggregateAssembly.assemble(List.of(c, z), KINDS).getFirst().generationId())
                .isEqualTo("gen-c");
    }

    @Test
    void theRecordTakesThePositionOfItsFirstContributionAndOthersAreUntouched() {
        Artifact x = ordinary("X", "x/X.java");
        Artifact y = ordinary("Y", "y/Y.java");
        List<Artifact> threeFiles = threeFiles();
        List<Artifact> input = List.of(x, threeFiles.get(0), y, threeFiles.get(1), threeFiles.get(2));
        List<Artifact> out = CrossFileAggregateAssembly.assemble(input, KINDS);
        assertThat(out).extracting(Artifact::id).containsExactly(x.id(), ID, y.id());
        assertThat(out.get(0)).isSameAs(x);
        assertThat(out.get(2)).isSameAs(y);
    }

    @Test
    void anotherKindSharingTheIdFallsBackRatherThanAssembling() {
        // An id collision across kinds is impossible through the Artifact constructor (the id carries
        // its kind), so the cross-kind guard is exercised through differing identity components instead.
        Artifact one = contribution("gen-1", sites("a/A.java", 1));
        Artifact differentModule = new Artifact(ID, KIND, "other", "Ext", "org.vendor.Ext", "Ext summary",
                "org.vendor.Ext Ext", null, Map.of(), "fixture", "gen-1", sites("b/B.java", 1));
        List<Artifact> input = List.of(one, differentModule);
        assertThat(CrossFileAggregateAssembly.assemble(input, KINDS)).isSameAs(input);
    }

    @Test
    void nothingToAssembleReturnsTheSameList() {
        List<Artifact> input = List.of(ordinary("X", "x/X.java"));
        assertThat(CrossFileAggregateAssembly.assemble(input, KINDS)).isSameAs(input);
        assertThat(CrossFileAggregateAssembly.assemble(threeFiles(), Set.of())).hasSize(3);
    }

    @Test
    void aggregateKindsIsTheUnionAndToleratesNullDeclarations() {
        RetrievalPlugin nullDeclaring = new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return null;
            }

            @Override
            public Set<String> crossFileAggregateKinds() {
                return null;
            }
        };
        assertThat(CrossFileAggregateAssembly.aggregateKinds(List.of(nullDeclaring, plugin(true, List.of()))))
                .containsExactly(KIND);
        assertThat(CrossFileAggregateAssembly.aggregateKinds(Stream.of(nullDeclaring).toList())).isEmpty();
    }
}
