package io.effective.retrieval.core.runtime.explain;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 343, FR-008 — {@code explain_related} ECHOES the two calls-facet keys and NEVER filters.
 *
 * <h2>Why "never filters" is the load-bearing half</h2>
 *
 * <p>{@code explain_related} answers "how are these two things related". A hop that PROVES the relation is
 * the answer, so omitting it because it is a {@code may} target or a method reference would not narrow the
 * result — it would make the tool report {@code why-not} for a pair that is demonstrably related. The two
 * flagship walks drop exactly those hops by default; this surface must not, and the fixture below is built
 * so the whole proving path is made of hops the flagship default would have discarded.
 *
 * <h2>Why the assertion is on the SERVED hop and not on the Link</h2>
 *
 * <p>"The Link has the keys" is true of every build in which no echo was implemented at all. The carrier
 * chosen for {@code O-EXPLAIN-ECHO} is a widened {@code ProofHop} — one production construction site, two
 * renderers — so the assertions below read the hop the renderers actually receive.
 */
class ExplainRelatedCallsFacetEchoTest {

    @TempDir
    Path projectRoot;

    private static final String ACTION = "action:CancelInvoice";
    private static final String SERVICE = "java.method:InvoiceService#cancel()";
    private static final String MAPPER = "java.method:InvoiceMapper#deleteByPk()";
    private static final String TABLE = "db.table:INVOICE";

    @Test
    @DisplayName("a `calls` proof hop echoes both keys onto the served ProofHop")
    void callsHopEchoesBothKeys() {
        ProofTrace trace = new ExplainRelatedFormatter(service(), null)
                .formatTargetMode(ExplainRelatedRequest.of(ACTION, TABLE));

        assertThat(trace.whyNot()).isNull();
        List<ProofHop> hops = trace.paths().get(0).hops();

        ProofHop methodRefHop = hop(hops, ACTION);
        assertThat(methodRefHop.linkType()).isEqualTo("calls");
        assertThat(methodRefHop.invocationForm()).isEqualTo("method-ref");
        assertThat(methodRefHop.targetResolution()).isEqualTo("must");

        ProofHop mayHop = hop(hops, SERVICE);
        assertThat(mayHop.linkType()).isEqualTo("calls");
        assertThat(mayHop.invocationForm()).isEqualTo("direct");
        assertThat(mayHop.targetResolution()).isEqualTo("may");
    }

    @Test
    @DisplayName("FR-008: a `may` / `method-ref` proving hop is NOT omitted from the proof")
    void provingHopsAreNeverDropped() {
        // Both `calls` hops on this path carry a label the flagship default drops. If explain_related ever
        // applied FR-005/FR-006, this trace would collapse to a why-not for a pair that is related through
        // a fully-evidenced three-hop path.
        ProofTrace trace = new ExplainRelatedFormatter(service(), null)
                .formatTargetMode(ExplainRelatedRequest.of(ACTION, TABLE));

        assertThat(trace.whyNot())
                .as("dropping either proving hop would turn a real relation into an honest-looking why-not")
                .isNull();
        assertThat(trace.paths()).hasSize(1);
        assertThat(trace.paths().get(0).hops()).extracting(ProofHop::sourceId)
                .containsExactly(ACTION, SERVICE, MAPPER);
    }

    @Test
    @DisplayName("a non-`calls` hop echoes nothing — the keys are not fabricated for other edge types")
    void nonCallsHopsCarryNoFacetKeys() {
        ProofTrace trace = new ExplainRelatedFormatter(service(), null)
                .formatTargetMode(ExplainRelatedRequest.of(ACTION, TABLE));

        ProofHop writesHop = hop(trace.paths().get(0).hops(), MAPPER);
        assertThat(writesHop.linkType()).isEqualTo("writes");
        assertThat(writesHop.invocationForm()).isNull();
        assertThat(writesHop.targetResolution()).isNull();
    }

    @Test
    @DisplayName("an UNLABELLED `calls` hop echoes null rather than a fabricated `direct`/`must`")
    void unlabelledCallsHopEchoesNull() {
        // A pre-343 index: the link exists and is a `calls` edge, but carries no facet keys. Echoing
        // "direct"/"must" here would invent a fact about a link written before the mint existed.
        RetrievalService service = wired(
                List.of(artifact(ACTION), artifact(SERVICE)),
                List.of(callsLink("u1", ACTION, SERVICE, Map.of())));

        ProofTrace trace = new ExplainRelatedFormatter(service, null)
                .formatTargetMode(ExplainRelatedRequest.of(ACTION, SERVICE));

        ProofHop hop = trace.paths().get(0).hops().get(0);
        assertThat(hop.linkType()).isEqualTo("calls");
        assertThat(hop.invocationForm()).isNull();
        assertThat(hop.targetResolution()).isNull();
    }

    @Test
    @DisplayName("a ONE-KEY-ONLY `calls` hop echoes that key and null for the other")
    void oneKeyOnlyCallsHopEchoesPerAxis() {
        RetrievalService service = wired(
                List.of(artifact(ACTION), artifact(SERVICE)),
                List.of(callsLink("o1", ACTION, SERVICE, Map.of("targetResolution", "may"))));

        ProofHop hop = new ExplainRelatedFormatter(service, null)
                .formatTargetMode(ExplainRelatedRequest.of(ACTION, SERVICE))
                .paths().get(0).hops().get(0);

        assertThat(hop.invocationForm()).isNull();
        assertThat(hop.targetResolution()).isEqualTo("may");
    }

    // ---- fixture ---------------------------------------------------------------------------------

    private static ProofHop hop(List<ProofHop> hops, String sourceId) {
        return hops.stream().filter(h -> h.sourceId().equals(sourceId)).findFirst()
                .orElseThrow(() -> new AssertionError("no hop from " + sourceId));
    }

    /**
     * A three-hop chain whose two {@code calls} edges are BOTH shapes the flagship defaults drop — one
     * {@code method-ref}, one {@code may} — plus a non-{@code calls} terminal edge.
     */
    private RetrievalService service() {
        Map<String, Object> methodRef = new LinkedHashMap<>();
        methodRef.put("callKind", "method");
        methodRef.put("invocationForm", "method-ref");
        methodRef.put("targetResolution", "must");
        Map<String, Object> may = new LinkedHashMap<>();
        may.put("callKind", "method");
        may.put("invocationForm", "direct");
        may.put("targetResolution", "may");

        return wired(
                List.of(artifact(ACTION), artifact(SERVICE), artifact(MAPPER), artifact(TABLE)),
                List.of(callsLink("h1", ACTION, SERVICE, methodRef),
                        callsLink("h2", SERVICE, MAPPER, may),
                        link("h3", MAPPER, TABLE, "writes", Confidence.INFERRED, Map.of())));
    }

    private RetrievalService wired(List<Artifact> artifacts, List<Link> links) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, "gen-343");
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build("gen-343", "gen-343", artifacts, links));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot), new IndexingManifest("gen-343",
                artifacts.size(), Map.of(), List.of(), List.of(), "2026-08-15T00:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore, manifestStore,
                projectRoot);
    }

    private static Artifact artifact(String id) {
        String sourcePath = "src/" + id.substring(id.indexOf(':') + 1) + ".java";
        return new Artifact(id, id.substring(0, id.indexOf(':')), "module", id, id, "summary " + id,
                "search " + id, sourcePath, Map.of(), "java-source", "gen-343",
                List.of(new Evidence("java-source", sourcePath, 1, 1, "", "fixture", Confidence.EXACT)));
    }

    private static Link callsLink(String id, String from, String to, Map<String, Object> fields) {
        return link(id, from, to, "calls", Confidence.EXACT, fields);
    }

    private static Link link(String id, String from, String to, String type, Confidence confidence,
            Map<String, Object> fields) {
        return new Link(id, from, to, type, confidence, type + " from " + from, Map.copyOf(fields),
                "java-source", "gen-343",
                List.of(new Evidence("java-source", "src/edge.java", 7, 7, "", type + " edge", confidence)));
    }
}
