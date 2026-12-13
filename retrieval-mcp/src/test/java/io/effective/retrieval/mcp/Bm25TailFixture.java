package io.effective.retrieval.mcp;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.structural.Cardinality;
import io.effective.retrieval.core.api.model.structural.MatchStyle;
import io.effective.retrieval.core.api.model.structural.StructuralAttribute;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 508: one synthetic {@code com.acme} corpus on which a two-word query short-circuits at the multi-token
 * probe, served through the real {@code search_artifacts} registration over a real Lucene index, a graph
 * snapshot (one {@code calls} edge, so the default graph appendix has a neighbour) and a manifest.
 *
 * <ul>
 *   <li>{@code submit refund}: the probe answers with {@code SubmitOrderAction} (named after {@code submit}, its
 *       text holds {@code refund}). {@code RefundPolicy}, {@code RefundLedger}, the doc section and
 *       {@code SubmitOrderAction#cancel()} hold the words in their text only, so control-off never shows them.</li>
 *   <li>{@code ledger submit}: the probe finds nothing ({@code RefundLedger}'s text has no {@code submit}), so
 *       BM25 already runs.</li>
 *   <li>{@code ship courier}: the probe answers with {@code ShipNotice}, the only artifact holding either word,
 *       so the BM25 lane adds nothing new.</li>
 * </ul>
 *
 * <p>This class must compile against the merge base {@code 9d27ec3b2}: the byte capture
 * ({@code specs/508-multi-token-bm25-tail/measurement/capture508.sh}) runs it there. It therefore names no
 * feature-508 API; the control travels as a plain request key.
 */
final class Bm25TailFixture {

    static final String GEN = "gen-508-bm25tail";

    private Bm25TailFixture() {
    }

    static MaddSeamTestSupport seam(Path projectRoot) {
        return seam(projectRoot, corpus());
    }

    /**
     * The subject-anchor variant (T013): {@code SubmitOrderAction}'s text also names {@code RefundPolicy}, so
     * {@code submit RefundPolicy} short-circuits at the probe while the named subject's own row is reached only
     * by the BM25 lane. Not part of the captured panel.
     */
    static MaddSeamTestSupport anchorSeam(Path projectRoot) {
        List<Artifact> corpus = new ArrayList<>(corpus());
        corpus.set(0, type("com.acme.order", "SubmitOrderAction",
                "SubmitOrderAction submits an order and asks the RefundPolicy for a refund check", 3, false));
        return seam(projectRoot, corpus);
    }

    /**
     * The role-demotion variant (final diff gate r1, Opus Important 1): a message-bundle {@code config.property}
     * whose key carries {@code submit} and whose text holds {@code refund}, so {@code submit refund} also probes it.
     * Feature 296's role demotion moves it to the end of the whole list, so with the tail on it lands below the
     * tail rows. Not part of the captured panel.
     */
    static MaddSeamTestSupport bundleSeam(Path projectRoot) {
        List<Artifact> corpus = new ArrayList<>(corpus());
        String path = "src/main/resources/messages.properties";
        corpus.add(new Artifact("config.property:" + path + "#submit.refund", "config.property", "acme",
                "submit.refund", "submit.refund", "summary", "submit.refund = Submit a refund request", path,
                Map.of("role", "message-bundle"), "fixture", GEN,
                List.of(new Evidence("fixture", path, 4, 4, "submit.refund", "fixture", Confidence.EXACT))));
        return seam(projectRoot, corpus);
    }

    /** No index, graph snapshot or manifest at all: the served search reports the index unavailable. */
    static MaddSeamTestSupport unindexedSeam(Path projectRoot) {
        RetrievalService service = new RetrievalService(null, new LuceneArtifactSearch(), new GraphTraversalService(),
                new GraphSnapshotStore(), new IndexingManifestStore(), projectRoot);
        MaddSeamTestSupport seam = new MaddSeamTestSupport();
        SearchArtifactsRegistration.register(seam.gateway, new SearchArtifactsTool(new McpRetrievalFacade(service)));
        return seam;
    }

    static final String BUNDLE = "config.property:src/main/resources/messages.properties#submit.refund";

    /** Feature 513: a method that calls {@code RefundPolicy}, so it is the policy's reverse {@code calls} neighbour. */
    static final String AUDIT_JOB = "java.method:com.acme.audit.AuditJob#scan()";
    /** Feature 513: a class that calls {@code RefundPolicy}, its other reverse neighbour. */
    static final String AUDIT_REPORT = "java.class:com.acme.audit.AuditReport";

    /**
     * The seed-search variant (feature 513): two artifacts that call {@code RefundPolicy} and share no word with
     * {@code submit refund}. {@code RefundPolicy} is reached only by the BM25 lane, so the graph appendix can reach
     * them only when a tail row seeds it. A {@code java.method} kind filter makes the filtered probe ineligible
     * while the unfiltered one short-circuits; a {@code java.class} filter lets both short-circuit. Not part of
     * the captured panel.
     */
    static MaddSeamTestSupport seedSeam(Path projectRoot) {
        List<Artifact> corpus = new ArrayList<>(corpus());
        corpus.add(method("com.acme.audit", "AuditJob", "scan", "scan reads the policy table each night", 6));
        corpus.add(type("com.acme.audit", "AuditReport", "AuditReport lists the policy changes of the week", 3,
                false));
        String policy = "java.class:com.acme.refund.RefundPolicy";
        return seam(projectRoot, corpus, List.of(
                call("calls:scan->policy", AUDIT_JOB, policy, "com.acme.audit", "AuditJob", 7),
                call("calls:report->policy", AUDIT_REPORT, policy, "com.acme.audit", "AuditReport", 4)));
    }

    /** Feature 513 (final diff gate r1, Opus Important 1): a method whose text names the courier. */
    static final String COURIER_DESK = "java.method:com.acme.ship.CourierDesk#dispatch()";
    /** Feature 513: a class that calls {@code CourierDesk#dispatch()} and shares no word with the query. */
    static final String DISPATCH_BOARD = "java.class:com.acme.ship.DispatchBoard";

    /**
     * The no-new-row seed variant (feature 513, final diff gate r1, Opus Important 1). With a {@code java.class}
     * filter, {@code ship courier} short-circuits at {@code ShipNotice}, and the filtered tail adds nothing new:
     * {@code ShipNotice} is the only class holding either word. Without the filter, the tail adds
     * {@code CourierDesk#dispatch()}, so the kind-stripped seed search would apply it and reach its caller
     * {@code DispatchBoard}, a class. Not part of the captured panel.
     */
    static MaddSeamTestSupport courierSeam(Path projectRoot) {
        List<Artifact> corpus = new ArrayList<>(corpus());
        corpus.add(method("com.acme.ship", "CourierDesk", "dispatch", "dispatch hands each parcel to the courier",
                5));
        corpus.add(type("com.acme.ship", "DispatchBoard", "DispatchBoard lists the open pickups by area", 3,
                false));
        return seam(projectRoot, corpus, List.of(
                call("calls:board->dispatch", DISPATCH_BOARD, COURIER_DESK, "com.acme.ship", "DispatchBoard", 6)));
    }

    private static MaddSeamTestSupport seam(Path projectRoot, List<Artifact> corpus) {
        return seam(projectRoot, corpus, List.of());
    }

    private static Link call(String id, String source, String target, String pkg, String type, int line) {
        return new Link(id, source, target, "calls", Confidence.EXACT, "fixture call", Map.of(), "fixture", GEN,
                List.of(new Evidence("fixture", javaPath(pkg, type, false), line, line, target,
                        "fixture", Confidence.EXACT)));
    }

    private static MaddSeamTestSupport seam(Path projectRoot, List<Artifact> corpus, List<Link> extraLinks) {
        List<Link> links = new ArrayList<>(List.of(new Link("calls:submit->record",
                "java.method:com.acme.order.SubmitOrderAction#submit()",
                "java.method:com.acme.refund.RefundLedger#record()", "calls", Confidence.EXACT,
                "fixture call", Map.of(), "fixture", GEN, List.of(new Evidence("fixture",
                        "src/main/java/com/acme/order/SubmitOrderAction.java", 9, 9, "record()", "fixture",
                        Confidence.EXACT)))));
        links.addAll(extraLinks);
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        // config.property/role (Opus diff r1) is stored only through the projection; the captured corpus has no
        // config.property row, so it leaves the merge-base bytes unchanged.
        lucene.setStructuralAttributeProjection(Map.of(
                "java.method", List.of(new StructuralAttribute(
                        "java.method", "containingType", Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT)),
                "config.property", List.of(new StructuralAttribute(
                        "config.property", "role", Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT))));
        lucene.index(corpus, GEN);
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot), graphStore.build(GEN, GEN, corpus, links));
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest(GEN, corpus.size(), Map.of(), List.of(), List.of(), "2026-11-27T00:00:00Z"));
        RetrievalService service = new RetrievalService(null, lucene, new GraphTraversalService(), graphStore,
                manifestStore, projectRoot);
        SearchArtifactsTool tool = new SearchArtifactsTool(new McpRetrievalFacade(service));
        MaddSeamTestSupport seam = new MaddSeamTestSupport();
        SearchArtifactsRegistration.register(seam.gateway, tool);
        return seam;
    }

    /**
     * The request panel (spec SC-002). Every request is control-off; the feature's tests add
     * {@code bm25Tail: true} to each. Insertion order is the capture order. Every query is far below the
     * 385 issued-token cap, so the tail can record no query bound.
     */
    static Map<String, Map<String, Object>> panel() {
        Map<String, Map<String, Object>> panel = new LinkedHashMap<>();
        panel.put("single-token", request("refund", Map.of()));
        panel.put("short-circuit", request("submit refund", Map.of()));
        panel.put("probe-ineligible", request("ledger submit", Map.of()));
        panel.put("no-new-row", request("ship courier", Map.of()));
        panel.put("blank", request("", Map.of()));
        panel.put("kind-class", request("submit refund", Map.of("kindFilter", "java.class")));
        panel.put("phase-bm25", request("submit refund", Map.of("phaseFilter", List.of("BM25"))));
        panel.put("min-score", request("submit refund", Map.of("minScore", 0.5)));
        panel.put("no-graph", request("submit refund", Map.of("graphExpand", false)));
        panel.put("doc-sink", request("submit refund", Map.of("docSink", true)));
        panel.put("small-page", request("submit refund", Map.of("maxResults", 2)));
        panel.put("collapse-members", request("submit refund", Map.of("collapseMembers", true)));
        panel.put("group-file", request("submit refund", Map.of("groupBy", "file")));
        return panel;
    }

    static Map<String, Object> request(String query, Map<String, Object> extra) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("query", query);
        request.put("maxResults", 20);
        request.put("detailLevel", "standard");
        request.put("deliveryPolicy", "direct");
        request.putAll(extra);
        return request;
    }

    static List<Artifact> corpus() {
        List<Artifact> corpus = new ArrayList<>();
        corpus.add(type("com.acme.order", "SubmitOrderAction",
                "SubmitOrderAction submits an order and opens a refund check", 3, false));
        corpus.add(method("com.acme.order", "SubmitOrderAction", "submit", "submit sends the order to the queue", 8));
        corpus.add(method("com.acme.order", "SubmitOrderAction", "cancel", "cancel reverses a refund for the order",
                14));
        corpus.add(type("com.acme.order", "SubmitOrderActionTest",
                "SubmitOrderActionTest checks the refund path of the action", 5, true));
        corpus.add(type("com.acme.refund", "RefundPolicy",
                "RefundPolicy decides when a customer may submit a refund claim", 3, false));
        corpus.add(type("com.acme.refund", "RefundLedger", "RefundLedger records each refund in the ledger", 3,
                false));
        corpus.add(method("com.acme.refund", "RefundLedger", "record", "record writes one ledger line", 7));
        corpus.add(type("com.acme.ship", "ShipNotice", "ShipNotice tells the courier to collect the parcel", 3,
                false));
        String doc = "docs/refunds.md";
        corpus.add(artifact("doc.section:" + doc + "#submit-a-refund", "doc.section", "Submit a refund",
                doc + "#submit-a-refund",
                "Submit a refund. A customer can submit a refund once the order is delivered.", doc, 3));
        return corpus;
    }

    private static Artifact type(String pkg, String name, String text, int line, boolean test) {
        return artifact("java.class:" + pkg + "." + name, "java.class", name, pkg + "." + name, text,
                javaPath(pkg, name, test), line);
    }

    private static Artifact method(String pkg, String type, String name, String text, int line) {
        String owner = pkg + "." + type;
        return new Artifact("java.method:" + owner + "#" + name + "()", "java.method", "acme", name,
                owner + "#" + name + "()", "summary", text, javaPath(pkg, type, false),
                Map.of("containingType", owner), "fixture", GEN, List.of(new Evidence("fixture",
                        javaPath(pkg, type, false), line, line + 4, name, "fixture", Confidence.EXACT)));
    }

    private static String javaPath(String pkg, String type, boolean test) {
        return "src/" + (test ? "test" : "main") + "/java/" + pkg.replace('.', '/') + "/" + type + ".java";
    }

    private static Artifact artifact(String id, String kind, String name, String fqn, String text, String path,
            int line) {
        return new Artifact(id, kind, "acme", name, fqn, "summary", text, path, Map.of(), "fixture", GEN,
                List.of(new Evidence("fixture", path, line, line + 3, id, "fixture", Confidence.EXACT)));
    }
}
