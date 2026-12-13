package contract;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.explain.ExplainRelatedFormatter;
import io.effective.retrieval.core.runtime.explain.ExplainRelatedRequest;
import io.effective.retrieval.core.runtime.explain.ProofTrace;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.mcp.tools.ExplainRelatedTool;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 182 — cross-module proof-trace contract over the shared formatter + the
 * {@link ExplainRelatedTool#toPayload} wire shape that BOTH the MCP tool and the CLI serialize (the 130/
 * 158 single-service-path byte-parity). Covers golden hops, the two style projections (SC-004), multi-
 * path determinism + truncation (FR-013), and REAL byte-compare determinism (SC-003, the 173 lesson).
 */
class ExplainRelatedProofTraceContractTest {
    @TempDir
    Path projectRoot;

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void goldenActionToTablePathHasExactHopsAndEvidence() {
        ProofTrace trace = formatter(chain()).formatTargetMode(
                ExplainRelatedRequest.of("action:Cancel", "db.table:INVOICE"));

        assertThat(trace.whyNot()).isNull();
        assertThat(trace.paths()).hasSize(1);
        assertThat(trace.paths().get(0).hops()).extracting(h -> h.sourceId() + " -" + h.linkType() + "-> "
                + h.targetId())
                .containsExactly(
                        "action:Cancel -calls-> java.method:Svc#cancel()",
                        "java.method:Svc#cancel() -calls-> java.method:Mapper#del()",
                        "java.method:Mapper#del() -writes-> db.table:INVOICE");
        assertThat(trace.paths().get(0).aggregateBand()).isEqualTo("INFERRED"); // weakest of [E,E,I]
    }

    @Test
    void summaryIsAStrictProjectionOfProofAndMateriallySmaller() {
        RetrievalService service = chain();
        ProofTrace proof = formatter(service).formatTargetMode(
                ExplainRelatedRequest.of("action:Cancel", "db.table:INVOICE"));
        ProofTrace summary = formatter(service).formatTargetMode(new ExplainRelatedRequest(
                "action:Cancel", "db.table:INVOICE", "summary", 0, 0, null));

        Map<String, Object> proofPayload = ExplainRelatedTool.toPayload(proof);
        Map<String, Object> summaryPayload = ExplainRelatedTool.toPayload(summary);

        // Same hops (ids + edge types + aggregate band) under both styles.
        assertThat(pathSig(summaryPayload)).isEqualTo(pathSig(proofPayload));
        // Summary omits the evidence packet and per-hop evidenceRefs.
        assertThat(summaryPayload).doesNotContainKey("evidencePacket");
        assertThat(proofPayload).containsKey("evidencePacket");
        assertThat(serialize(summaryPayload).length).isLessThan(serialize(proofPayload).length);
    }

    @Test
    void multiPathReturnsBoundedDeterministicallyOrderedPathsWithTruncation() {
        // 4 distinct A→B paths via b1..b4; maxPaths=2 ⇒ 2 returned + truncated.
        List<Artifact> arts = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        arts.add(artifact("a:A"));
        arts.add(artifact("a:B"));
        for (String mid : List.of("a:b1", "a:b2", "a:b3", "a:b4")) {
            arts.add(artifact(mid));
            links.add(link("a:A", mid, "calls"));
            links.add(link(mid, "a:B", "calls"));
        }
        RetrievalService service = wired(arts, links);
        ProofTrace trace = formatter(service).formatTargetMode(new ExplainRelatedRequest(
                "a:A", "a:B", "proof", 2, 20, null));

        assertThat(trace.paths()).hasSize(2);
        assertThat(trace.truncated()).isTrue();
        // Deterministic: every path is length 2 and ordered by the canonical target-id tiebreak.
        assertThat(trace.paths()).allSatisfy(p -> assertThat(p.pathLength()).isEqualTo(2));
        List<String> firstMids = trace.paths().stream().map(p -> p.hops().get(0).targetId()).toList();
        assertThat(firstMids).isSorted();
    }

    @Test
    void disconnectedPairServesHonestWhyNotWithZeroHops() {
        // SC-002: honest absence — a why-not reason, endpoints echoed, ZERO fabricated hops.
        RetrievalService service = wired(List.of(artifact("a:X"), artifact("a:Y")), List.of());
        ProofTrace trace = formatter(service).formatTargetMode(ExplainRelatedRequest.of("a:X", "a:Y"));
        assertThat(trace.paths()).isEmpty();
        assertThat(trace.whyNot()).isNotNull();
        assertThat(trace.whyNot().reason()).isEqualTo("no_path_within_bounds");
        assertThat(trace.whyNot().from()).isEqualTo("a:X");
        assertThat(trace.whyNot().to()).isEqualTo("a:Y");

        Map<String, Object> payload = ExplainRelatedTool.toPayload(trace);
        assertThat((List<?>) payload.get("paths")).isEmpty();
        @SuppressWarnings("unchecked")
        Map<String, Object> whyNot = (Map<String, Object>) payload.get("whyNot");
        assertThat(whyNot).containsEntry("reason", "no_path_within_bounds");
    }

    @Test
    void missingEndpointServesMissingEndpointNamingTheOffendingId() {
        RetrievalService service = wired(List.of(artifact("a:X")), List.of());
        ProofTrace trace = formatter(service).formatTargetMode(ExplainRelatedRequest.of("a:X", "a:GONE"));
        assertThat(trace.whyNot().reason()).isEqualTo("missing_endpoint");
        assertThat(trace.whyNot().message()).contains("a:GONE");
        assertThat(trace.paths()).isEmpty();
    }

    @Test
    void sameQueryProducesByteIdenticalPayloadAcrossRuns() {
        RetrievalService service = chain();
        ProofTrace a = formatter(service).formatTargetMode(
                ExplainRelatedRequest.of("action:Cancel", "db.table:INVOICE"));
        ProofTrace b = formatter(service).formatTargetMode(
                ExplainRelatedRequest.of("action:Cancel", "db.table:INVOICE"));

        byte[] first = serialize(ExplainRelatedTool.toPayload(a));
        byte[] second = serialize(ExplainRelatedTool.toPayload(b));
        assertThat(java.util.Arrays.equals(first, second))
                .as("serialized proof-trace bytes must be identical across runs (173 lesson)").isTrue();
    }

    // -------- helpers --------

    private ExplainRelatedFormatter formatter(RetrievalService service) {
        return new ExplainRelatedFormatter(service, null);
    }

    @SuppressWarnings("unchecked")
    private static List<String> pathSig(Map<String, Object> payload) {
        List<String> sig = new ArrayList<>();
        for (Map<String, Object> path : (List<Map<String, Object>>) payload.get("paths")) {
            sig.add(String.valueOf(path.get("aggregateBand")));
            for (Map<String, Object> hop : (List<Map<String, Object>>) path.get("hops")) {
                sig.add(hop.get("sourceId") + "|" + hop.get("linkType") + "|" + hop.get("targetId"));
            }
        }
        return sig;
    }

    private static byte[] serialize(Map<String, Object> payload) {
        try {
            return JSON.writeValueAsString(payload).getBytes(StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private RetrievalService chain() {
        Artifact a = artifact("action:Cancel");
        Artifact s = artifact("java.method:Svc#cancel()");
        Artifact m = artifact("java.method:Mapper#del()");
        Artifact t = artifact("db.table:INVOICE");
        return wired(List.of(a, s, m, t), List.of(
                linkAt("action:Cancel", "java.method:Svc#cancel()", "calls", Confidence.EXACT, 12),
                linkAt("java.method:Svc#cancel()", "java.method:Mapper#del()", "calls", Confidence.EXACT, 40),
                linkAt("java.method:Mapper#del()", "db.table:INVOICE", "writes", Confidence.INFERRED, 7)));
    }

    private RetrievalService wired(List<Artifact> artifacts, List<Link> links) {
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

    private static Artifact artifact(String id) {
        return new Artifact(id, id.substring(0, id.indexOf(':')), "module", id, id, "summary " + id,
                "search " + id, "src/" + id.replaceAll("[^A-Za-z0-9]", "_") + ".java", Map.of(), "java-source",
                "gen-1", List.of(new Evidence("java-source", "src/x.java", 1, 1, "", "fixture", Confidence.EXACT)));
    }

    private static Link link(String from, String to, String type) {
        return linkAt(from, to, type, Confidence.EXACT, 3);
    }

    private static Link linkAt(String from, String to, String type, Confidence conf, int line) {
        return new Link(from + ":" + type + ":" + to, from, to, type, conf, type + " from " + from, Map.of(),
                "java-source", "gen-1",
                List.of(new Evidence("java-source", "src/edge.java", line, line, "", type + " edge", conf)));
    }
}
