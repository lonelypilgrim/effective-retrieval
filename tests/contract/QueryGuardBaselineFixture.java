package contract;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Feature 384 (T001/T001a): the FIXED fixture the byte-identity controls are captured against and
 * later compared against.
 *
 * <p>The whole point of this class is that it is <em>the same</em> on both sides of the change. The
 * baseline for SC-002 has to be captured from the PRE-feature build — a baseline generated after
 * the guard exists proves only that the build equals itself — so the fixture, the query set and the
 * serialization all have to be pinned before a line of production code moves. That is why this
 * lives in its own class rather than inside the test that consumes it.
 *
 * <p>Every query below is either at or below {@code THRESHOLD} (1,000 code points) or is one the
 * guard must provably not touch. The one over-threshold query is captured with <strong>no mode
 * argument at all</strong>: {@code queryMode} does not exist in the pre-feature build, so the
 * capture cannot send {@code verbatim}. The post-feature test is what compares a {@code verbatim}
 * call against these bytes.
 */
public final class QueryGuardBaselineFixture {

    private QueryGuardBaselineFixture() {
    }

    /** Exactly THRESHOLD code points. The guard's comparison is strictly {@code >}, so this is unguarded. */
    public static final int THRESHOLD = 1000;

    /**
     * A fixture index whose artifact names cover every shape the extractor recognises, so a
     * below-threshold query of each shape has something to rank and the byte-identity control is a
     * non-empty comparison rather than an empty page compared with an empty page.
     */
    public static RetrievalService fixtureService(Path projectRoot) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.index(artifacts(), GENERATION);
        return new RetrievalService(null, lucene, new GraphTraversalService(),
                new GraphSnapshotStore(), new IndexingManifestStore(), projectRoot);
    }

    /** The fixture's ten artifacts, exposed so a test can index them into its own search port. */
    public static List<Artifact> artifacts() {
        List<Artifact> artifacts = new ArrayList<>();
        for (String id : List.of(
                "java.class:com.example.orders.OrderController",
                "java.class:com.example.orders.OrderService",
                "java.class:com.example.orders.OrderServiceImpl",
                "java.class:com.example.orders.MessageConverter",
                "java.method:com.example.orders.OrderService.placeOrder",
                "java.method:com.example.orders.OrderDao.findByCustomerId",
                "java.class:com.example.billing.InvoiceRenderer",
                "java.method:com.example.billing.InvoiceRenderer.renderTotals",
                "db.table:ORDERS",
                "config.property:orders.batch.size")) {
            artifacts.add(artifact(id));
        }
        return artifacts;
    }

    // NOTE: fixtureService wires a REAL Lucene index, not the bare in-memory service. Without it only
    // the name-probe path runs, so a multi-word or prose query returns an empty page — and a
    // byte-identity control comparing an empty page with an empty page asserts nothing. Four of this
    // fixture's shapes, and the over-threshold query SC-002's verbatim clause rests on, are exactly
    // those queries.

    /** Pinned so the captured payloads carry a stable {@code generationId}. */
    public static final String GENERATION = "generation-384-fixture";

    private static Artifact artifact(String id) {
        String simple = id.substring(id.lastIndexOf(':') + 1);
        String name = simple.contains(".") ? simple.substring(simple.lastIndexOf('.') + 1) : simple;
        String path = "src/main/java/" + simple.replace('.', '/') + ".java";
        Evidence evidence = new Evidence("fixture", path, 1, 40, name, "fixture", Confidence.EXACT);
        return new Artifact(id, id.substring(0, id.indexOf(':')), "orders", name, simple,
                "summary of " + name, name + " " + simple, path, Map.of(),
                "fixture", "artifacts-1", List.of(evidence));
    }

    /** Generous byte budget so the count cap, not the byte cap, bounds every captured page. */
    public static RetrievalControls controls() {
        return new RetrievalControls(0.0, 20, 1_000_000, 8, 8, 200, true, Set.of(), Set.of());
    }

    /**
     * The captured query set, keyed by the baseline file name. Ordering is fixed so the captured
     * directory is reviewable as a diff.
     *
     * <p>Each entry states, in its key, what it is evidence for. A fixture whose purpose is not
     * written down is a fixture that gets "simplified" by the next reader.
     */
    public static Map<String, String> queries() {
        Map<String, String> q = new LinkedHashMap<>();
        // Extractor shapes, all BELOW the threshold — SC-002's clause is over these, so if they were
        // over-threshold the clause would be an empty set and the control would assert nothing.
        q.put("shape-typename", "OrderService");
        q.put("shape-fqn", "com.example.orders.OrderService");
        q.put("shape-javafile", "OrderService.java fails to place an order");
        q.put("shape-callreceiver", "the call to .placeOrder( throws");
        q.put("shape-camelcase", "findByCustomerId returns nothing");
        q.put("shape-prose", "the order does not appear on the invoice after checkout");
        // The exact-threshold boundary: 1,000 code points. Guarded starts at 1,001.
        q.put("boundary-exactly-threshold", repeatTo("OrderService placeOrder invoice ", THRESHOLD));
        // SC-008: UTF-16 length > THRESHOLD while code-point length <= THRESHOLD. A String.length()
        // implementation guards this and changes its bytes; a codePointCount one does not.
        q.put("boundary-supplementary-plane", supplementaryUnderThreshold());

        // Blank at 4,000 code points: FR-006a routes it to the empty-query path before the guard.
        q.put("blank-4000-spaces", " ".repeat(4000));
        // FR-006b: a whitespace-free token containing ':'. BELOW threshold here; the OVER-threshold
        // twin lives in the guard's own unit suite, because only that one separates "exempt" from
        // "too short to guard".
        q.put("fastpath-artifact-id", "java.class:com.example.orders.OrderController");
        // The OVER-threshold twin is NOT here. It began as a byte-identity fixture because FR-006b
        // exempted any colon-token at any length; the final review showed that exemption also
        // covered scheme-less URLs, which the index answers with TooComplexToDeterminize, and
        // bounding it made it unreachable. FR-006b was retired, so this input is now deliberately
        // GUARDED and belongs to a must-change control, not a must-not-change one — see
        // QueryGuardOverThresholdBehaviourTest.
        return q;
    }

    /**
     * The over-threshold query, kept OUT of {@link #queries()} on purpose.
     *
     * <p>It belongs to a "must change" control, not a "must not change" one: on the pre-feature build
     * this query does not merely return a large payload, it raises {@code TooComplexToDeterminize} out
     * of {@code LuceneArtifactSearch.probeCandidateQuery} (ROADMAP {@code #278}, reproduced here with a
     * ten-artifact fixture and no benchmark corpus). Under the guard it must return rows; under
     * {@code verbatim} it must still throw. Both are asserted in
     * {@code QueryGuardOverThresholdBehaviourTest}, and neither is a byte comparison.
     */
    public static String overThresholdQuery() {
        return repeatTo("OrderService placeOrder invoice renderTotals ", 4000);
    }

    /**
     * An over-threshold query SHORT enough that the Lucene probe does not throw.
     *
     * <p>Needed because {@link #overThresholdQuery()} raises {@code TooComplexToDeterminize} under
     * {@code verbatim}, and a throw is a blunt instrument for the cursor contract: it proves the
     * caller did not silently get page 2 of a different ranking, but it cannot show the actual
     * {@code search.cursor_parameter_mismatch} path running. This one returns rows on both modes, so
     * the mismatch diagnostic itself can be asserted in both directions.
     */
    public static String overThresholdNonThrowingQuery() {
        return repeatTo("OrderService placeOrder invoice ", THRESHOLD + 1);
    }

    /** A single whitespace-free {@code kind:id} token longer than THRESHOLD (FR-006b, non-vacuous). */
    public static String longArtifactIdToken() {
        StringBuilder b = new StringBuilder("java.class:com.example");
        while (b.codePointCount(0, b.length()) <= THRESHOLD) {
            b.append(".orders");
        }
        return b.toString();
    }

    /**
     * Feature 392: a query of EXACTLY {@code codePoints} code points built from a unit no fixture
     * artifact name contains ({@code Zebra392Qux}), so a refusal payload can be checked for any echo
     * of the query text without a false match on a legitimately present name.
     */
    public static String ceilingQuery(int codePoints) {
        return repeatTo("Zebra392Qux placeOrderCeiling invoiceCeiling ", codePoints);
    }

    /**
     * Feature 392: under the ceiling in code points, over it in UTF-16 units -- every character is a
     * supplementary-plane code point (two units), so a UTF-16 count would refuse what a code-point
     * count serves.
     */
    public static String supplementaryUnderCeiling(int ceiling) {
        int codePoints = ceiling - 100;
        StringBuilder b = new StringBuilder("OrderService ");
        int used = b.codePointCount(0, b.length());
        while (used < codePoints) {
            b.appendCodePoint(0x1D400);
            used++;
        }
        return b.toString();
    }

    private static String repeatTo(String unit, int codePoints) {
        StringBuilder b = new StringBuilder();
        while (b.length() < codePoints) {
            b.append(unit);
        }
        return b.substring(0, codePoints);
    }

    /**
     * A query whose UTF-16 unit count exceeds THRESHOLD while its code-point count does not.
     * Built from a supplementary-plane character (U+1D400, MATHEMATICAL BOLD CAPITAL A), each of
     * which is one code point and two UTF-16 units.
     */
    public static String supplementaryUnderThreshold() {
        int codePoints = THRESHOLD - 100;
        StringBuilder b = new StringBuilder("OrderService ");
        int used = b.codePointCount(0, b.length());
        while (used < codePoints) {
            b.appendCodePoint(0x1D400);
            used++;
        }
        return b.toString();
    }
}
