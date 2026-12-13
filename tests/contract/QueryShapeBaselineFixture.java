package contract;

import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Feature 385 (T001/T002): the FIXED fixture the byte-identity control is captured against and later
 * compared against.
 *
 * <p>The golden is captured on the PRE-feature tree, before a line of query construction moves. A
 * baseline recorded after the bounds land compares the new code with itself and cannot go red if a
 * ranking moved — the exact defect the pre-impl gate caught in this feature's first task list. The
 * fixture, the query set and the serialization are therefore pinned here rather than inside the
 * test that consumes them.
 *
 * <p><b>Every query is issued with {@code queryMode=verbatim}.</b> Feature 384's guard reduces any
 * query over 1,000 code points on this path, and the long members of this corpus exist precisely to
 * reach the query-construction code 385 bounds. Captured without {@code verbatim}, the two longest
 * entries would be measuring 384's extractor instead.
 *
 * <p>The artifact set is reused from {@link QueryGuardBaselineFixture} on purpose: it is already
 * proven to answer every shape below with a non-empty page, and a byte-identity control comparing an
 * empty page with an empty page asserts nothing.
 */
public final class QueryShapeBaselineFixture {

    private QueryShapeBaselineFixture() {
    }

    /**
     * The prose unit whose repetition determines the measured contains-tier pole. First throwing
     * length for this text is 6,167 characters; 6,166 succeeds. Changing one word moves that number,
     * so this constant and {@link #CHEAP_PROSE_LENGTH} travel together.
     */
    public static final String PROSE =
            "NullPointerException thrown when the OrderService listAll method resolves a customer "
            + "record whose billing address is absent. The stack trace shows AbstractOrderRepository "
            + "findByCustomerId at line 214 delegating into JdbcTemplate queryForObject, and the "
            + "mapper then dereferences getBillingAddress without a null check. Steps to reproduce: "
            + "create a customer with no address, call GET /orders?customerId=42, observe the 500. "
            + "Expected a 200 with an empty billing block. Environment: Spring Boot 3.2, Postgres 15. ";

    /** One character below the measured first-throwing length for {@link #PROSE}. */
    public static final int CHEAP_PROSE_LENGTH = 6166;

    public static RetrievalService fixtureService(Path projectRoot) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.index(QueryGuardBaselineFixture.artifacts(), GENERATION);
        return new RetrievalService(null, lucene, new GraphTraversalService(),
                new GraphSnapshotStore(), new IndexingManifestStore(), projectRoot);
    }

    /** Pinned so the captured payloads carry a stable {@code generationId}. */
    public static final String GENERATION = "generation-385-fixture";

    /** Generous byte budget so the count cap, not the byte cap, bounds every captured page. */
    public static RetrievalControls controls() {
        return QueryGuardBaselineFixture.controls().withQueryMode("verbatim");
    }

    /**
     * The captured corpus, keyed by baseline file name. Each entry names the phase or property it is
     * evidence for; a fixture whose purpose is not written down is one the next reader simplifies.
     */
    public static Map<String, String> queries() {
        Map<String, String> q = new LinkedHashMap<>();
        // Phase coverage: every tier the bounded code paths feed.
        q.put("phase-exact-name", "OrderService");
        q.put("phase-exact-qualified", "com.example.orders.OrderService");
        q.put("phase-probe-contains", "rderServic");
        q.put("phase-probe-affix-domain-core", "order");
        q.put("phase-multi-token", "OrderService placeOrder");
        q.put("phase-camelcase", "findByCustomerId returns nothing");
        q.put("phase-bm25-prose", "the order does not appear on the invoice after checkout");
        q.put("phase-content-db-table", "ORDERS");
        q.put("phase-config-property", "orders.batch.size");
        // A hundred distinct tokens: comfortably under the text-scoring fan-out's 341-issued-token
        // ceiling, so no cap may fire on it. Measured unbounded at HEAD.
        // Prefixed with two fixture identifiers so the page is NON-EMPTY: a hundred nonsense tokens
        // alone return zero rows, and a byte-identity control comparing an empty page with an empty
        // page asserts nothing.
        q.put("under-cap-100-tokens", "OrderService placeOrder " + distinctTokens(100));
        // The contains-tier pole that any character-length rule would wrongly bound: long, cheap to
        // compile, and successful at HEAD. If a future bound fires here, it is a length proxy.
        q.put("cheap-prose-6166", repeatTo(PROSE, CHEAP_PROSE_LENGTH));
        return q;
    }

    /** {@code n} distinct whitespace-separated tokens, deterministic. */
    public static String distinctTokens(int n) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < n; i++) {
            if (i > 0) {
                b.append(' ');
            }
            b.append("alphaTok").append(i);
        }
        return b.toString();
    }

    /** The shortest measured determinization failure: 315 identical characters. */
    public static String pathological315() {
        return "a".repeat(315);
    }

    /** One character below it — the same shape, and it must stay unbounded. */
    public static String pathological314() {
        return "a".repeat(314);
    }

    private static String repeatTo(String unit, int characters) {
        StringBuilder b = new StringBuilder();
        while (b.length() < characters) {
            b.append(unit);
        }
        return b.substring(0, characters);
    }
}
