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
 * Feature 506: one synthetic {@code com.acme} corpus where prose documentation sections outrank code for a
 * prose query, served through the real {@code search_artifacts} registration over a real Lucene index, a
 * graph snapshot (one {@code calls} edge, so the default graph appendix has a neighbour) and a manifest.
 *
 * <p>This class must compile against the merge base {@code a1bac2585}: the byte capture
 * ({@code specs/506-doc-sink-below-code/measurement/capture506.sh}) runs it there. It therefore names no
 * feature-506 API; the control travels as a plain request key.
 */
final class DocSinkFixture {

    static final String GEN = "gen-506-docsink";

    private DocSinkFixture() {
    }

    static MaddSeamTestSupport seam(Path projectRoot) {
        return seam(projectRoot, corpus());
    }

    /**
     * The subject-anchor variant (T011): dense documentation outranks code for a prose query that also names
     * a type whose own text barely matches, so control-off leads with a doc row and subject-anchor
     * promotion moves the named type's row up to rank 2.
     */
    static MaddSeamTestSupport anchorSeam(Path projectRoot) {
        return seam(projectRoot, anchorCorpus());
    }

    private static MaddSeamTestSupport seam(Path projectRoot, List<Artifact> corpus) {
        List<Link> links = List.of(new Link("calls:submit->retryPayment",
                "java.method:com.acme.order.OrderController#submit()",
                "java.method:com.acme.order.OrderRetryService#retryPayment()", "calls", Confidence.EXACT,
                "fixture call", Map.of(), "fixture", GEN, List.of(new Evidence("fixture",
                        "src/main/java/com/acme/order/OrderController.java", 7, 7, "retryPayment()", "fixture",
                        Confidence.EXACT))));
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.setStructuralAttributeProjection(Map.of("java.method", List.of(new StructuralAttribute(
                "java.method", "containingType", Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT))));
        lucene.index(corpus, GEN);
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot), graphStore.build(GEN, GEN, corpus, links));
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest(GEN, corpus.size(), Map.of(), List.of(), List.of(), "2026-11-26T00:00:00Z"));
        RetrievalService service = new RetrievalService(null, lucene, new GraphTraversalService(), graphStore,
                manifestStore, projectRoot);
        SearchArtifactsTool tool = new SearchArtifactsTool(new McpRetrievalFacade(service));
        MaddSeamTestSupport seam = new MaddSeamTestSupport();
        SearchArtifactsRegistration.register(seam.gateway, tool);
        return seam;
    }

    /**
     * The request panel (spec SC-002). Every request is control-off; the feature's tests add
     * {@code docSink: true} to each. Insertion order is the capture order.
     */
    static Map<String, Map<String, Object>> panel() {
        Map<String, Map<String, Object>> panel = new LinkedHashMap<>();
        // A one-token query: the PROBE phase serves a doc section first, then code and docs interleave, and
        // the caller of retryPayment arrives as the GRAPH appendix.
        panel.put("mixed", request("backoff", Map.of()));
        // A prose query: every row is BM25 and a doc section leads.
        panel.put("prose", request("retries order payment backoff delay", Map.of()));
        panel.put("code-only", request("PaymentGateway charge card", Map.of()));
        panel.put("doc-only", request("backoff", Map.of("kindFilter", "doc.section")));
        // Code rows, then the only doc row: nothing to move.
        panel.put("already-below", request("order payment", Map.of()));
        // An identifier query: code leads, but a config row follows the docs, so the sink applies.
        panel.put("identifier", request("OrderRetryService", Map.of()));
        // The same query with every BM25 row removed: the docs that made "identifier" applied are filtered
        // out, so a filtered-out row cannot make the sink apply.
        panel.put("identifier-phase", request("OrderRetryService", Map.of("phaseFilter", List.of("BM25"))));
        panel.put("blank", request("", Map.of()));
        panel.put("kind-java", request("backoff", Map.of("kindFilter", "java.method")));
        panel.put("min-confidence", request("backoff", Map.of("minConfidence", "EXACT")));
        panel.put("no-graph", request("backoff", Map.of("graphExpand", false)));
        panel.put("trailing", request("backoff", Map.of("appendixPlacement", "trailing")));
        panel.put("anchor", request("retries order payment backoff delay PaymentGateway", Map.of()));
        panel.put("group-file", request("backoff", Map.of("groupBy", "file")));
        // A page smaller than the lexical block, so reserved-budget placement puts the GRAPH row on page 1.
        panel.put("small-page", request("backoff", Map.of("maxResults", 3)));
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

    /** The anchor variant's panel, served by {@link #anchorSeam}; captured as {@code anchor-<case>.json}. */
    static Map<String, Map<String, Object>> anchorPanel() {
        Map<String, Map<String, Object>> panel = new LinkedHashMap<>();
        panel.put("ledger", request("ledger backoff tuning busy queue RetryLedger", Map.of()));
        panel.put("ledger-short", request("backoff tuning queue RetryLedger", Map.of()));
        panel.put("ledger-long", request("ledger backoff tuning busy queue drain retry window RetryLedger", Map.of()));
        return panel;
    }

    static List<Artifact> anchorCorpus() {
        List<Artifact> corpus = new ArrayList<>(corpus());
        String doc = "docs/queue-tuning.md";
        corpus.add(artifact("doc.section:" + doc + "#busy-queue", "doc.section", "Busy queue backoff tuning",
                doc + "#busy-queue",
                "Busy queue backoff tuning. When the queue is busy, backoff tuning keeps the busy queue drained: "
                        + "tune the backoff for a busy queue, and the ledger of each busy queue retry.",
                doc, 3));
        corpus.add(artifact("doc.section:" + doc + "#queue-drain", "doc.section", "Queue drain window",
                doc + "#queue-drain",
                "Queue drain window. Backoff tuning for the drain window of a busy queue; the retry window "
                        + "and the ledger follow backoff tuning.",
                doc, 14));
        corpus.add(method("com.acme.order", "QueueTuner", "tuneBackoff", "tuneBackoff tunes the backoff for a busy queue", 7));
        corpus.add(type("com.acme.order", "RetryLedger", "RetryLedger records attempts", 3));
        return corpus;
    }

    static List<Artifact> corpus() {
        List<Artifact> corpus = new ArrayList<>();
        String doc = "docs/order-retry.md";
        corpus.add(artifact("doc.section:" + doc + "#order-retry-policy", "doc.section", "Order retry policy",
                doc + "#order-retry-policy",
                "Order retry policy. The order service retries a failed order payment with retry backoff. "
                        + "Each order retry waits for the backoff delay, and the retry backoff doubles.",
                doc, 3));
        corpus.add(artifact("doc.section:" + doc + "#backoff-tuning", "doc.section", "Backoff tuning",
                doc + "#backoff-tuning",
                "Backoff tuning for order retry. Lower the retry backoff for a busy order queue; retry backoff "
                        + "applies to every order.",
                doc, 12));
        corpus.add(artifact("doc.file:" + doc, "doc.file", "order-retry.md", doc,
                "Order retry design notes: order retry, backoff, retry limits.", doc, 1));
        corpus.add(type("com.acme.order", "OrderRetryService", "OrderRetryService retries an order payment", 4));
        corpus.add(method("com.acme.order", "OrderRetryService", "retryPayment",
                "retryPayment retries the order payment after a backoff", 11));
        corpus.add(method("com.acme.order", "BackoffPolicy", "nextDelay", "nextDelay computes the backoff delay", 9));
        corpus.add(type("com.acme.order", "BackoffPolicy", "BackoffPolicy holds the delay rule", 3));
        corpus.add(method("com.acme.order", "OrderController", "submit", "submit accepts a request", 6));
        corpus.add(type("com.acme.pay", "PaymentGateway", "PaymentGateway charges a card", 3));
        corpus.add(method("com.acme.pay", "PaymentGateway", "charge", "charge the card for a payment", 8));
        corpus.add(artifact("config.property:src/main/resources/application.properties#acme.order.retry.max",
                "config.property", "acme.order.retry.max", "acme.order.retry.max",
                "acme.order.retry.max sets the order retry attempts", "src/main/resources/application.properties", 2));
        return corpus;
    }

    private static Artifact type(String pkg, String name, String text, int line) {
        return artifact("java.class:" + pkg + "." + name, "java.class", name, pkg + "." + name, text,
                javaPath(pkg, name), line);
    }

    private static Artifact method(String pkg, String type, String name, String text, int line) {
        String owner = pkg + "." + type;
        return new Artifact("java.method:" + owner + "#" + name + "()", "java.method", "acme", name,
                owner + "#" + name + "()", "summary", text, javaPath(pkg, type), Map.of("containingType", owner),
                "fixture", GEN, List.of(new Evidence("fixture", javaPath(pkg, type), line, line + 4, name,
                        "fixture", Confidence.EXACT)));
    }

    private static String javaPath(String pkg, String type) {
        return "src/main/java/" + pkg.replace('.', '/') + "/" + type + ".java";
    }

    private static Artifact artifact(String id, String kind, String name, String fqn, String text, String path,
            int line) {
        return new Artifact(id, kind, "acme", name, fqn, "summary", text, path, Map.of(), "fixture", GEN,
                List.of(new Evidence("fixture", path, line, line + 3, id, "fixture", Confidence.EXACT)));
    }
}
