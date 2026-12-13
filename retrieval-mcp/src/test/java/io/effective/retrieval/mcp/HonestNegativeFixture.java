package io.effective.retrieval.mcp;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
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
import io.effective.retrieval.mcp.tools.ResolveSymbolTool;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 507 (gap G6): one synthetic {@code com.acme} / {@code ACME_*} corpus holding a class, its methods, a
 * Spring bean, two tables, a Struts action and a simple-name collision, served through the REAL
 * {@code search_artifacts} and {@code resolve_symbol} registrations over a real Lucene index, a graph snapshot
 * and a manifest.
 *
 * <p>This class must compile against the merge base {@code b4e877c47}: the byte capture
 * ({@code specs/507-honest-negative-marker/measurement/capture507.sh}) runs it there. It therefore names no
 * feature-507 API.
 */
final class HonestNegativeFixture {

    static final String GEN = "gen-507-negative";

    private HonestNegativeFixture() {
    }

    static MaddSeamTestSupport seam(Path projectRoot) {
        return seam(projectRoot, corpus());
    }

    /**
     * Amendment A1 (T021): the corpus plus three methods named after common words ({@code order}, {@code export},
     * {@code action}), as every real Java index has, an annotation and a config key (A1.1). 369's token-level grounding is then silent on
     * {@code orderExportV2Action}, so only the name arm can mark it. Not used by the merge-base capture.
     */
    static MaddSeamTestSupport wordSeam(Path projectRoot) {
        List<Artifact> corpus = new ArrayList<>(corpus());
        corpus.add(method("com.acme.order", "OrderRepository", "order", "order loads one order", 6));
        corpus.add(method("com.acme.billing", "InvoiceService", "export", "export writes invoices out", 4));
        corpus.add(method("com.acme.order", "SubmitOrderAction", "action", "action names the submit step", 8));
        // A1.1: a nested type (stored dotted, as the java-source plugin does), an annotation and a config key.
        corpus.add(artifact("java.class:com.acme.order.SubmitOrderAction.Inner", "java.class", "Inner",
                "com.acme.order.SubmitOrderAction.Inner", "Inner holds one submit step",
                javaPath("com.acme.order", "SubmitOrderAction"), 9));
        corpus.add(artifact("java.annotation:com.acme.audit.AcmeAudited", "java.annotation", "AcmeAudited",
                "com.acme.audit.AcmeAudited", "AcmeAudited marks audited actions",
                javaPath("com.acme.audit", "AcmeAudited"), 3));
        corpus.add(artifact("config.property:acme.order.timeout", "config.property", "acme.order.timeout",
                "acme.order.timeout", "acme.order.timeout=30", "src/main/resources/acme.properties", 1));
        return seam(projectRoot, corpus);
    }

    private static MaddSeamTestSupport seam(Path projectRoot, List<Artifact> corpus) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.setStructuralAttributeProjection(Map.of("java.method", List.of(new StructuralAttribute(
                "java.method", "containingType", Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT))));
        lucene.index(corpus, GEN);
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build(GEN, GEN, corpus, List.of()));
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest(GEN, corpus.size(), Map.of(), List.of(), List.of(), "2026-11-27T00:00:00Z"));
        RetrievalService service = new RetrievalService(null, lucene, new GraphTraversalService(), graphStore,
                manifestStore, projectRoot);
        return register(service);
    }

    /** The same registrations over a project with NO index bound (spec edge case 1). */
    static MaddSeamTestSupport unboundSeam(Path projectRoot) {
        RetrievalService service = new RetrievalService(null, new LuceneArtifactSearch(), new GraphTraversalService(),
                new GraphSnapshotStore(), new IndexingManifestStore(), projectRoot);
        return register(service);
    }

    private static MaddSeamTestSupport register(RetrievalService service) {
        McpRetrievalFacade facade = new McpRetrievalFacade(service);
        MaddSeamTestSupport seam = new MaddSeamTestSupport();
        SearchArtifactsRegistration.register(seam.gateway, new SearchArtifactsTool(facade));
        ResolveSymbolTool resolve = new ResolveSymbolTool(facade);
        seam.gateway.register(resolve.descriptor(), resolve::handle);
        return seam;
    }

    /**
     * The search panel (spec SC-002). Insertion order is the capture order. The {@code neg-} cases are names
     * the corpus does not hold; the {@code pos-} cases are names it does; the {@code quiet-} cases are the
     * silences the spec lists as edge cases.
     */
    static Map<String, Map<String, Object>> searchPanel() {
        Map<String, Map<String, Object>> panel = new LinkedHashMap<>();
        panel.put("neg-class", search("orderExportV2Action", Map.of()));
        panel.put("neg-method", search("cancelOrderV2", Map.of()));
        panel.put("neg-bean", search("acmeOrderServiceV2", Map.of()));
        panel.put("neg-table", search("ACME_ORDERS_V2", Map.of()));
        panel.put("neg-table-kind", search("ACME_ORDERS_V2", Map.of("kindFilter", "db.table")));
        panel.put("neg-action", search("/acme/order/exportV2", Map.of()));
        panel.put("neg-typo", search("SubmitOrderActoin", Map.of()));
        panel.put("neg-multi", search("orderExportV2Action ledgerV9q", Map.of()));
        panel.put("neg-group", search("orderExportV2Action", Map.of("groupBy", "file")));
        panel.put("pos-class", search("SubmitOrderAction", Map.of()));
        panel.put("pos-table", search("ACME_ORDERS", Map.of()));
        panel.put("pos-bean", search("acmeOrderService", Map.of()));
        panel.put("quiet-subject", search("SubmitOrderAction cancel", Map.of()));
        panel.put("quiet-kind", search("ACME_ORDERS", Map.of("kindFilter", "java.class")));
        panel.put("quiet-blank", search("", Map.of()));
        return panel;
    }

    /** The resolve panel (spec SC-002/SC-003), captured as {@code resolve-<case>.json}. */
    static Map<String, Map<String, Object>> resolvePanel() {
        Map<String, Map<String, Object>> panel = new LinkedHashMap<>();
        panel.put("neg-class", resolve("orderExportV2Action", Map.of()));
        panel.put("neg-method", resolve("SubmitOrderAction#cancelV2", Map.of()));
        panel.put("neg-bean", resolve("acmeOrderServiceV2", Map.of()));
        panel.put("neg-table", resolve("ACME_ORDERS_V2", Map.of()));
        panel.put("neg-action", resolve("/acme/order/exportV2", Map.of()));
        panel.put("neg-typo", resolve("SubmitOrderActoin", Map.of()));
        panel.put("neg-kind", resolve("SubmitOrderAction", Map.of("kind", "db.table")));
        panel.put("pos-class", resolve("SubmitOrderAction", Map.of()));
        panel.put("pos-table", resolve("ACME_ORDERS", Map.of()));
        panel.put("pos-bean", resolve("acmeOrderService", Map.of()));
        panel.put("pos-method", resolve("SubmitOrderAction#execute", Map.of()));
        panel.put("quiet-candidates", resolve("OrderStatus", Map.of()));
        return panel;
    }

    static Map<String, Object> search(String query, Map<String, Object> extra) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("query", query);
        request.put("maxResults", 10);
        request.put("detailLevel", "standard");
        request.put("deliveryPolicy", "direct");
        request.putAll(extra);
        return request;
    }

    static Map<String, Object> resolve(String name, Map<String, Object> extra) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("name", name);
        request.put("deliveryPolicy", "direct");
        request.putAll(extra);
        return request;
    }

    static List<Artifact> corpus() {
        List<Artifact> corpus = new ArrayList<>();
        corpus.add(type("com.acme.order", "SubmitOrderAction", "SubmitOrderAction submits a customer order", 3));
        corpus.add(method("com.acme.order", "SubmitOrderAction", "execute", "execute submits the order", 5));
        corpus.add(type("com.acme.order", "OrderRepository", "OrderRepository saves an order", 2));
        corpus.add(method("com.acme.order", "OrderRepository", "save", "save stores the order", 3));
        corpus.add(type("com.acme.billing", "InvoiceService", "InvoiceService bills a customer", 2));
        corpus.add(type("com.acme.order", "OrderStatus", "OrderStatus of an order", 2));
        corpus.add(type("com.acme.billing", "OrderStatus", "OrderStatus of a billed order", 2));
        corpus.add(artifact("spring.bean:acmeOrderService", "spring.bean", "acmeOrderService", "acmeOrderService",
                "acmeOrderService bean for com.acme.order.SubmitOrderAction",
                "src/main/resources/applicationContext.xml", 4));
        corpus.add(artifact("db.table:catalog=@missing;schema=@missing;table=u:ACME_ORDERS", "db.table",
                "ACME_ORDERS", "ACME_ORDERS", "ACME_ORDERS table: ID CUSTOMER_ID STATUS", "db/schema.sql", 1));
        corpus.add(artifact("db.table:catalog=@missing;schema=@missing;table=u:ACME_INVOICES", "db.table",
                "ACME_INVOICES", "ACME_INVOICES", "ACME_INVOICES table: ID ORDER_ID", "db/schema.sql", 2));
        corpus.add(artifact("struts.action:/acme/order/submit", "struts.action", "/acme/order/submit",
                "/acme/order/submit", "/acme/order/submit action handled by com.acme.order.SubmitOrderAction",
                "src/main/webapp/WEB-INF/struts-config.xml", 7));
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
                "fixture", GEN, List.of(new Evidence("fixture", javaPath(pkg, type), line, line + 2, name,
                        "fixture", Confidence.EXACT)));
    }

    private static String javaPath(String pkg, String type) {
        return "src/main/java/" + pkg.replace('.', '/') + "/" + type + ".java";
    }

    private static Artifact artifact(String id, String kind, String name, String fqn, String text, String path,
            int line) {
        return new Artifact(id, kind, "acme", name, fqn, "summary", text, path, Map.of(), "fixture", GEN,
                List.of(new Evidence("fixture", path, line, line + 2, id, "fixture", Confidence.EXACT)));
    }
}
