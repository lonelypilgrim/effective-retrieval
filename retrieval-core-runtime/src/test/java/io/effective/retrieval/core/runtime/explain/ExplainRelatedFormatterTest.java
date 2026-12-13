package io.effective.retrieval.core.runtime.explain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.context.EvidenceRecord;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 182 — formatter-layer behavior over a hand-built graph: golden exact hops + per-hop evidence
 * (US1), aggregate-band no-inflation (T012), and all honest why-not codes (US2). Exercises the entire
 * mapping (rules 1-10) without the MCP/CLI transport.
 */
class ExplainRelatedFormatterTest {
    @TempDir
    Path projectRoot;

    private static final String ACTION = "action:CancelInvoice";
    private static final String SERVICE = "java.method:InvoiceService#cancel()";
    private static final String MAPPER = "java.method:InvoiceMapper#deleteByPk()";
    private static final String TABLE = "db.table:INVOICE";

    // -------- US1: golden exact hops + per-hop file:line evidence --------

    @Test
    void connectedPairReturnsExactOrderedHopsWithPerHopEvidence() {
        ExplainRelatedFormatter formatter = new ExplainRelatedFormatter(chainService(), null);
        ProofTrace trace = formatter.formatTargetMode(ExplainRelatedRequest.of(ACTION, TABLE));

        assertThat(trace.whyNot()).isNull();
        assertThat(trace.paths()).hasSize(1);
        ProofPath path = trace.paths().get(0);
        assertThat(path.pathLength()).isEqualTo(3);
        assertThat(path.hops()).extracting(ProofHop::sourceId)
                .containsExactly(ACTION, SERVICE, MAPPER);
        assertThat(path.hops()).extracting(ProofHop::targetId)
                .containsExactly(SERVICE, MAPPER, TABLE);
        assertThat(path.hops()).extracting(ProofHop::linkType)
                .containsExactly("calls", "calls", "writes");
        assertThat(path.hops()).extracting(ProofHop::confidence)
                .containsExactly("EXACT", "EXACT", "INFERRED");

        // Every hop resolves at least one evidence ref into the deduped packet.
        for (ProofHop hop : path.hops()) {
            assertThat(hop.evidenceRefs()).isNotEmpty();
        }
        // The first hop's evidence record carries exact file:line + producer.
        String firstRef = path.hops().get(0).evidenceRefs().get(0);
        EvidenceRecord rec = trace.evidencePacket().stream()
                .filter(r -> r.id().equals(firstRef)).findFirst().orElseThrow();
        assertThat(rec.sourcePath()).isEqualTo("src/CancelInvoiceAction.java");
        assertThat(rec.lineStart()).isEqualTo(12);
        assertThat(rec.lineEnd()).isEqualTo(12);
        assertThat(rec.producer()).isEqualTo("java-source");
    }

    @Test
    void everyHopResolvesItsExactEvidenceRecordWithFileLineAndProducer() {
        ExplainRelatedFormatter formatter = new ExplainRelatedFormatter(chainService(), null);
        ProofTrace trace = formatter.formatTargetMode(ExplainRelatedRequest.of(ACTION, TABLE));
        ProofPath path = trace.paths().get(0);

        // Each of the 3 hops interns exactly one evidence ref, and the packet has 3 distinct records.
        assertThat(path.hops()).allSatisfy(h -> assertThat(h.evidenceRefs()).hasSize(1));
        assertThat(trace.evidencePacket()).hasSize(3);
        // Refs are assigned ev-1.. in first-encounter (hop) order.
        assertThat(path.hops()).flatExtracting(ProofHop::evidenceRefs)
                .containsExactly("ev-1", "ev-2", "ev-3");
        // Exact file:line per hop.
        assertThat(recordFor(trace, "ev-1")).extracting(EvidenceRecord::sourcePath, EvidenceRecord::lineStart,
                        EvidenceRecord::producer)
                .containsExactly("src/CancelInvoiceAction.java", 12, "java-source");
        assertThat(recordFor(trace, "ev-2")).extracting(EvidenceRecord::sourcePath, EvidenceRecord::lineStart)
                .containsExactly("src/InvoiceService.java", 40);
        assertThat(recordFor(trace, "ev-3")).extracting(EvidenceRecord::sourcePath, EvidenceRecord::lineStart,
                        EvidenceRecord::confidence)
                .containsExactly("src/InvoiceMapper.java", 7, "INFERRED");
    }

    @Test
    void mergedMultiEvidenceHopInternsAllEvidencesIntoDistinctRefs() {
        Artifact a = artifact("a:1", "src/A.java");
        Artifact b = artifact("a:2", "src/B.java");
        // Two raw links, same (source,type,target), different evidence → merged into one hop with 2 refs.
        Link l1 = linkAt("l1", a.id(), b.id(), "calls", Confidence.EXACT, "src/A.java", 10);
        Link l2 = linkAt("l2", a.id(), b.id(), "calls", Confidence.EXACT, "src/A.java", 20);
        ExplainRelatedFormatter formatter = new ExplainRelatedFormatter(
                wiredService(List.of(a, b), List.of(l1, l2)), null);
        ProofTrace trace = formatter.formatTargetMode(ExplainRelatedRequest.of(a.id(), b.id()));

        assertThat(trace.paths().get(0).hops().get(0).evidenceRefs()).containsExactly("ev-1", "ev-2");
        assertThat(trace.evidencePacket()).extracting(EvidenceRecord::lineStart).containsExactly(10, 20);
    }

    private static EvidenceRecord recordFor(ProofTrace trace, String ref) {
        return trace.evidencePacket().stream().filter(r -> r.id().equals(ref)).findFirst().orElseThrow();
    }

    @Test
    void aggregateBandIsMinPrecedenceHopNotMultiplicativeWeight() {
        ExplainRelatedFormatter formatter = new ExplainRelatedFormatter(chainService(), null);
        ProofTrace trace = formatter.formatTargetMode(ExplainRelatedRequest.of(ACTION, TABLE));
        ProofPath path = trace.paths().get(0);

        // Bands [EXACT, EXACT, INFERRED] -> weakest (min precedence) = INFERRED (2 < EXACT 3).
        assertThat(path.aggregateBand()).isEqualTo("INFERRED");
        assertThat(path.confidenceMix())
                .containsExactly(Map.entry("EXACT", 2), Map.entry("INFERRED", 1),
                        Map.entry("HEURISTIC", 0), Map.entry("MANUAL", 0));
        // confidenceWeight is the multiplicative product, DISTINCT from the band.
        assertThat(path.confidenceWeight()).isCloseTo(1.0 * 1.0 * 0.8, org.assertj.core.api.Assertions.within(1e-9));
    }

    @Test
    void exactThenManualPathResolvesToExactBandNotManual() {
        // A 2-hop path EXACT then MANUAL: weakest by precedence = EXACT (3 < MANUAL 4).
        Artifact a = artifact("a:1", "src/A.java");
        Artifact b = artifact("a:2", "src/B.java");
        Artifact c = artifact("a:3", "src/C.java");
        Link ab = linkWith("la", a.id(), b.id(), "calls", Confidence.EXACT);
        Link bc = linkWith("lb", b.id(), c.id(), "manual.relates_to", Confidence.MANUAL);
        ExplainRelatedFormatter formatter = new ExplainRelatedFormatter(
                wiredService(List.of(a, b, c), List.of(ab, bc)), null);

        ProofTrace trace = formatter.formatTargetMode(ExplainRelatedRequest.of(a.id(), c.id()));
        assertThat(trace.paths().get(0).aggregateBand()).isEqualTo("EXACT");
    }

    @Test
    void manualPrefixHopIsNotRegistryMissEvenWithoutRegistry() {
        Artifact a = artifact("a:1", "src/A.java");
        Artifact b = artifact("a:2", "src/B.java");
        Link ab = linkWith("la", a.id(), b.id(), "manual.relates_to", Confidence.MANUAL);
        ExplainRelatedFormatter formatter = new ExplainRelatedFormatter(
                wiredService(List.of(a, b), List.of(ab)), null);
        ProofTrace trace = formatter.formatTargetMode(ExplainRelatedRequest.of(a.id(), b.id()));
        assertThat(trace.paths().get(0).hops().get(0).registryMiss()).isFalse();
    }

    @Test
    void unregisteredNonManualHopIsRegistryMissWithRawTypeKept() {
        Artifact a = artifact("a:1", "src/A.java");
        Artifact b = artifact("a:2", "src/B.java");
        Link ab = linkWith("la", a.id(), b.id(), "calls", Confidence.EXACT);
        ExplainRelatedFormatter formatter = new ExplainRelatedFormatter(
                wiredService(List.of(a, b), List.of(ab)), null);
        ProofTrace trace = formatter.formatTargetMode(ExplainRelatedRequest.of(a.id(), b.id()));
        ProofHop hop = trace.paths().get(0).hops().get(0);
        assertThat(hop.registryMiss()).isTrue();
        assertThat(hop.linkType()).isEqualTo("calls");
        assertThat(hop.edgeTypeDescription()).isNull();
    }

    // -------- US2: honest why-not --------

    @Test
    void disconnectedPairReturnsNoPathWithinBoundsWithZeroHops() {
        Artifact a = artifact("a:1", "src/A.java");
        Artifact b = artifact("a:2", "src/B.java");
        // No link between a and b.
        ExplainRelatedFormatter formatter = new ExplainRelatedFormatter(
                wiredService(List.of(a, b), List.of()), null);
        ProofTrace trace = formatter.formatTargetMode(ExplainRelatedRequest.of(a.id(), b.id()));

        assertThat(trace.paths()).isEmpty();
        assertThat(trace.whyNot()).isNotNull();
        assertThat(trace.whyNot().reason()).isEqualTo("no_path_within_bounds");
        assertThat(trace.whyNot().from()).isEqualTo(a.id());
        assertThat(trace.whyNot().to()).isEqualTo(b.id());
        assertThat(trace.whyNot().searchedDepth()).isGreaterThan(0);
    }

    @Test
    void missingToEndpointReturnsMissingEndpointNamingTo() {
        Artifact a = artifact("a:1", "src/A.java");
        ExplainRelatedFormatter formatter = new ExplainRelatedFormatter(
                wiredService(List.of(a), List.of()), null);
        ProofTrace trace = formatter.formatTargetMode(ExplainRelatedRequest.of(a.id(), "a:absent"));
        assertThat(trace.paths()).isEmpty();
        assertThat(trace.whyNot().reason()).isEqualTo("missing_endpoint");
        assertThat(trace.whyNot().message()).contains("a:absent");
    }

    @Test
    void missingFromEndpointReturnsMissingEndpointNamingFrom() {
        Artifact b = artifact("a:2", "src/B.java");
        ExplainRelatedFormatter formatter = new ExplainRelatedFormatter(
                wiredService(List.of(b), List.of()), null);
        ProofTrace trace = formatter.formatTargetMode(ExplainRelatedRequest.of("a:absent", b.id()));
        assertThat(trace.whyNot().reason()).isEqualTo("missing_endpoint");
        assertThat(trace.whyNot().message()).contains("a:absent");
    }

    @Test
    void selfReferenceReturnsZeroLengthPathAndSelfReferenceReason() {
        Artifact a = artifact("a:1", "src/A.java");
        ExplainRelatedFormatter formatter = new ExplainRelatedFormatter(
                wiredService(List.of(a), List.of()), null);
        ProofTrace trace = formatter.formatTargetMode(ExplainRelatedRequest.of(a.id(), a.id()));
        assertThat(trace.paths()).isEmpty();
        assertThat(trace.whyNot().reason()).isEqualTo("self_reference");
    }

    @Test
    void notIndexedReturnsNotIndexedReason() {
        RetrievalService service = new RetrievalService(null, new LuceneArtifactSearch(),
                new GraphTraversalService(), new GraphSnapshotStore(), new IndexingManifestStore(), projectRoot);
        ExplainRelatedFormatter formatter = new ExplainRelatedFormatter(service, null);
        ProofTrace trace = formatter.formatTargetMode(ExplainRelatedRequest.of("a:1", "a:2"));
        assertThat(trace.whyNot().reason()).isEqualTo("not_indexed");
        assertThat(trace.paths()).isEmpty();
    }

    @Test
    void selfReferenceShortCircuitsBeforeTouchingTheService() {
        // FR-014 + R3: from==to is inferred BEFORE the traverse call; the service is never invoked, so no
        // snapshot is loaded and ZERO hops are fabricated.
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        RetrievalService counting = new RetrievalService() {
            @Override
            public TraverseWithSnapshot traverseWithSnapshot(TraverseQuery query) {
                calls.incrementAndGet();
                return super.traverseWithSnapshot(query);
            }
        };
        ProofTrace trace = new ExplainRelatedFormatter(counting, null)
                .formatTargetMode(ExplainRelatedRequest.of("a:1", "a:1"));
        assertThat(trace.whyNot().reason()).isEqualTo("self_reference");
        assertThat(trace.paths()).isEmpty();
        assertThat(calls.get()).as("traverse must NOT be called for a self-reference").isZero();
    }

    @Test
    void reverseDirectionWalksIncomingEdges() {
        Artifact a = artifact("a:1", "src/A.java");
        Artifact b = artifact("a:2", "src/B.java");
        Link ab = linkWith("la", a.id(), b.id(), "calls", Confidence.EXACT);
        ExplainRelatedFormatter formatter = new ExplainRelatedFormatter(
                wiredService(List.of(a, b), List.of(ab)), null);
        // Forward a→b has no reverse path; reverse from b reaches a.
        ProofTrace reverse = formatter.formatTargetMode(new ExplainRelatedRequest(
                b.id(), a.id(), "proof", 0, 0, "reverse"));
        assertThat(reverse.whyNot()).isNull();
        assertThat(reverse.paths().get(0).hops()).extracting(ProofHop::sourceId).containsExactly(b.id());
        assertThat(reverse.paths().get(0).hops()).extracting(ProofHop::targetId).containsExactly(a.id());
    }

    @Test
    void freshServiceInstancesProduceIdenticalTraces() {
        // 173 lesson: a re-parsed snapshot (fresh service instance) yields the same hop + evidence ordering.
        ProofTrace a = new ExplainRelatedFormatter(chainService(), null)
                .formatTargetMode(ExplainRelatedRequest.of(ACTION, TABLE));
        ProofTrace b = new ExplainRelatedFormatter(chainService(), null)
                .formatTargetMode(ExplainRelatedRequest.of(ACTION, TABLE));
        assertThat(a.paths().get(0).hops()).isEqualTo(b.paths().get(0).hops());
        assertThat(a.evidencePacket()).isEqualTo(b.evidencePacket());
    }

    @Test
    void blankFromThrowsInvalidInput() {
        ExplainRelatedFormatter formatter = new ExplainRelatedFormatter(
                wiredService(List.of(artifact("a:1", "src/A.java")), List.of()), null);
        assertThatThrownBy(() -> formatter.formatTargetMode(ExplainRelatedRequest.of("", "a:1")))
                .isInstanceOf(ExplainRelatedFormatter.InvalidInputException.class);
    }

    // -------- fixture helpers --------

    private RetrievalService chainService() {
        Artifact action = artifact(ACTION, "src/CancelInvoiceAction.java");
        Artifact svc = artifact(SERVICE, "src/InvoiceService.java");
        Artifact mapper = artifact(MAPPER, "src/InvoiceMapper.java");
        Artifact table = artifact(TABLE, "src/schema.sql");
        Link h1 = linkAt("h1", ACTION, SERVICE, "calls", Confidence.EXACT,
                "src/CancelInvoiceAction.java", 12);
        Link h2 = linkAt("h2", SERVICE, MAPPER, "calls", Confidence.EXACT,
                "src/InvoiceService.java", 40);
        Link h3 = linkAt("h3", MAPPER, TABLE, "writes", Confidence.INFERRED,
                "src/InvoiceMapper.java", 7);
        return wiredService(List.of(action, svc, mapper, table), List.of(h1, h2, h3));
    }

    private RetrievalService wiredService(List<Artifact> artifacts, List<Link> links) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, "gen-1");
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build("gen-1", "gen-1", artifacts, links));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot), new IndexingManifest("gen-1",
                artifacts.size(), Map.of(), List.of(), List.of(), "2026-05-25T00:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore, manifestStore,
                projectRoot);
    }

    private static Artifact artifact(String id, String sourcePath) {
        return new Artifact(id, id.substring(0, id.indexOf(':')), "module", id, id, "summary " + id,
                "search " + id, sourcePath, Map.of(), "java-source", "gen-1",
                List.of(new Evidence("java-source", sourcePath, 1, 1, "", "fixture", Confidence.EXACT)));
    }

    private static Link linkAt(String id, String from, String to, String type, Confidence conf,
                               String sourcePath, int line) {
        return new Link(id, from, to, type, conf, type + " from " + from, Map.of(), "java-source", "gen-1",
                List.of(new Evidence("java-source", sourcePath, line, line, "", type + " edge", conf)));
    }

    private static Link linkWith(String id, String from, String to, String type, Confidence conf) {
        return linkAt(id, from, to, type, conf, "src/edge.java", 2);
    }
}
