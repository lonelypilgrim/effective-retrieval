package io.effective.retrieval.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.mcp.madd.MaddDeliveryDecision;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Feature 518 (FR-003, plan D3) — the reply states every served tool is observed in. Each state is bound to ONE
 * branch of the tool's served output schema, is tagged with the FR-003 {@link Kind}s it is, and carries a fact
 * proving the page is that state.
 *
 * <p>Kind tags are checked by construction in {@link ServedReplyConformanceTest} against {@link #ROW_KEY} and
 * {@link #CURSOR}, not only through the proving text. {@link ServedReplyMatrixTest} derives from each served
 * schema the kinds, branches and projections that tool is obliged to show and fails on any that is neither served
 * here nor listed in {@link #NA} with a reason. An N/A never covers a declared branch.
 *
 * <p>States run in table order. A state that consumes a value an earlier state produced (a cursor, a handle)
 * reads it from the {@link Context}; a missing value fails the guard rather than skipping the state.
 */
final class ServedReplyStates {

    /** FR-003 kinds. A projection is a separate tag ({@link State#projections()}). */
    enum Kind { ROWS, ZERO, CLEAN, DIAG, NOT_FOUND, PAGE, LAST }

    /** Which gateway a state is served on (plan D12: only F1 is shared, and F1 states are read-only). */
    enum Fixture {
        /** The shared indexed Java project (398/399's fixture) behind the real serve loop. */
        F1,
        /** A gateway with no project bound. */
        F0,
        /** {@link ClusterRecoveryFixture} in split mode: clustering enabled, TWO real clusters (pageable). */
        F2,
        /** {@link ClusterRecoveryFixture} with clustering enabled and no links: zero clusters. */
        F2_EMPTY,
        /**
         * A private copy of the F1 project plus {@link #PRIVATE_EXTRAS} (a second {@code greet()} owner), with its
         * own gateway. Read states that need those run first; the states
         * that mutate the index run last in the table.
         */
        PRIVATE,
        /**
         * An unbound gateway served while the thread's context class loader adds a stale
         * {@code META-INF/services} provider line, so plugin discovery records a failure (the production failure
         * mode 372 FR-007 reports).
         */
        STALE_PLUGIN,
        /** {@link ServedReplyIndexingFixture}: a gateway held inside a forced reindex. */
        INDEXING,
        /** {@link ServedReplyCoverageFixture}: JUnit test methods calling one production method. */
        COVERAGE,
        /**
         * {@link ServedReplyCoverageFixture} with a one-node trace budget, so a path search exhausts it: the only
         * diagnostic explain_related's path mode can carry on a healthy index ({@code trace.search_budget_exhausted}).
         */
        BUDGET,
        /** A gateway holding one descriptor copy of the tool with a small byte cap, delegating to F1 (plan D11). */
        CAPPED,
        /**
         * Feature 523: {@link ServedReplyBoundaryFixture}, a Spring + MyBatis + JPA project on which
         * trace_boundary_flow serves every family its schema describes (forward, reverse, no-rows, paged).
         */
        BOUNDARY
    }

    /** Values produced by earlier states (cursors, handles, paths), keyed by name. */
    static final class Context {
        final Map<String, String> values = new LinkedHashMap<>();

        String need(String key) {
            String v = values.get(key);
            if (v == null) {
                throw new IllegalStateException("no value '" + key + "' was produced by an earlier state");
            }
            return v;
        }
    }

    record State(String tool, String name, Fixture fixture, Function<Context, Map<String, Object>> request,
                 int branch, Set<Kind> kinds, Set<String> projections, String proofText, Predicate<JsonNode> proof,
                 Map<String, String> produces, int cap, String origin, int originBranch) {

        String id() {
            return tool + "/" + name;
        }
    }

    static final String C = "java.class:example.Greeter";
    static final String M = "java.method:example.Greeter#greet()";
    static final String Z = "java.class:example.GreeterTest";
    static final String X = "java.class:example.NoSuchThing";
    static final String R = "java.method:example.GreeterUser#run()";
    /** What {@code GreeterUser#run()} resolves a call to: the constructor (the chained greet() stays unresolved). */
    static final String CTOR = "java.constructor:example.Greeter#<init>(String)";

    /** Extra sources of the PRIVATE project (written before it is indexed). */
    static final Map<String, String> PRIVATE_EXTRAS = Map.of(
            "src/main/java/example/Welcomer.java", """
                    package example;

                    public class Welcomer {
                        public String greet() {
                            return "welcome";
                        }
                    }
                    """);

    /** MADD origins delivered through read_cached_result besides impact's three delivery levels. */
    static final List<String> DELIVERY_ORIGINS = List.of("assemble_fix_context", "assemble_related_context",
            "describe_artifact_structure", "explain_stack_trace", "get_test_coverage", "recommend_tests", "search_artifacts",
            "search_source", "trace_boundary_flow", "traverse");

    /** The primary row array of each tool whose success branch declares top-level arrays (FR-003 rows/zero). */
    static final Map<String, String> ROW_KEY = Map.ofEntries(
            Map.entry("assemble_related_context", "/rankedResources"),
            Map.entry("check_facts", "/results"),
            Map.entry("describe_artifact_structure", "/sections"),
            Map.entry("detect_smells", "/findings"),
            Map.entry("explain_related", "/paths"),
            Map.entry("explain_stack_trace", "/frames"),
            Map.entry("find_unreferenced", "/results"),
            Map.entry("get_cluster_info", "/clusters"),
            Map.entry("get_plugin_info", "/plugins"),
            Map.entry("get_test_coverage", "/entries"),
            Map.entry("impact", "/impacted"),
            Map.entry("query_graph", "/nodes"),
            Map.entry("quality_report", "/modules"),
            Map.entry("recommend_tests", "/directEvidenceTests"),
            Map.entry("search_artifacts", "/data"),
            Map.entry("search_source", "/hits"),
            Map.entry("structural_search", "/data"),
            Map.entry("trace_boundary_flow", "/candidates"),
            Map.entry("traverse", "/data"));

    /**
     * The pointer a paginated reply carries its cursor at (FR-003 page/last page). A boolean pointer
     * ({@code hasMore}) means PAGE when true and LAST when false or absent.
     */
    static final Map<String, String> CURSOR = Map.of(
            "detect_smells", "/nextCursor",
            "find_unreferenced", "/nextCursor",
            "get_cluster_info", "/nextCursor",
            "get_test_coverage", "/pageInfo/hasMore",
            "impact", "/continuation/cursor",
            "search_artifacts", "/pageInfo/cursor",
            "search_source", "/hasMore",
            "structural_search", "/pageInfo/cursor",
            "trace_boundary_flow", "/continuation/cursor");

    /**
     * Obligations a tool cannot meet at all, with the reason (FR-003 "N/A"). Keyed {@code tool/KIND} or
     * {@code tool/projection}. Never a branch: a declared branch can be produced, so not serving it is uncovered.
     */
    static final Map<String, String> NA = Map.ofEntries(
            Map.entry("assemble_fix_context/ROWS", "its arrays (omitted, nextSteps, tierMembership) are "
                    + "packing metadata, not result rows; callers/callees are objects"),
            Map.entry("assemble_fix_context/ZERO", "as ROWS"),
            Map.entry("get_tool_docs/ROWS", "documentation, not a result list: its arrays are schema "
                    + "fragments and examples"),
            Map.entry("get_tool_docs/ZERO", "as ROWS"),
            Map.entry("manage_snapshot/ROWS", "a file-operation result: its only arrays are diagnostics and "
                    + "diagnosticCodes, the codes of those same diagnostics"),
            Map.entry("manage_snapshot/ZERO", "as ROWS"),
            Map.entry("detect_smells/CLEAN", "every successful scan carries detect_smells.dangling.no_opt_in or "
                    + ".dropped_set_unavailable: the link.dangling pass runs on every scan, and no shipped plugin "
                    + "declares a reportWhenDropped link type (GraphSmellService#danglingFindings)"));

    private final List<State> states = new ArrayList<>();

    private ServedReplyStates() {
    }

    static List<State> all() {
        return new ServedReplyStates().build();
    }

    // ---- builder --------------------------------------------------------------------------------------------

    private final class B {
        final String tool;
        final String name;
        Fixture fixture = Fixture.F1;
        Function<Context, Map<String, Object>> request = ctx -> Map.of();
        int branch;
        final Set<Kind> kinds = EnumSet.noneOf(Kind.class);
        final Set<String> projections = new TreeSet<>();
        String proofText = "";
        Predicate<JsonNode> proof = r -> true;
        final Map<String, String> produces = new LinkedHashMap<>();
        int cap = 256;
        String origin;
        int originBranch;

        B(String tool, String name) {
            this.tool = tool;
            this.name = name;
        }

        B req(Map<String, Object> r) {
            request = ctx -> r;
            return this;
        }

        B req(Function<Context, Map<String, Object>> r) {
            request = r;
            return this;
        }

        B on(Fixture f) {
            fixture = f;
            return this;
        }

        B branch(int b) {
            branch = b;
            return this;
        }

        B kinds(Kind... k) {
            kinds.addAll(List.of(k));
            return this;
        }

        B projection(String p) {
            projections.add(p);
            return this;
        }

        B proof(String text, Predicate<JsonNode> p) {
            proofText = text;
            proof = p;
            return this;
        }

        /** The byte cap of a CAPPED state: below the direct reply, above the tool's own refusal envelope. */
        B cap(int bytes) {
            cap = bytes;
            return this;
        }

        /**
         * The tool that minted the cached payload this state reads back: read_cached_result's pass-through branch
         * defers to that tool's schema, so the guard validates the payload against it too (its branch 0).
         */
        B origin(String originTool) {
            return origin(originTool, 0);
        }

        /** As {@link #origin(String)}, held to the origin's branch {@code b} (a delivered not-found reply). */
        B origin(String originTool, int b) {
            origin = originTool;
            originBranch = b;
            return this;
        }

        B produce(String key, String pointer) {
            produces.put(key, pointer);
            return this;
        }

        void add() {
            states.add(new State(tool, name, fixture, request, branch, Set.copyOf(kinds), Set.copyOf(projections),
                    proofText, proof, Map.copyOf(produces), cap, origin, originBranch));
        }
    }

    /** The origin's not-found state on the shared fixture: the one named notFound, else the first NOT_FOUND. */
    State originNotFound(String origin) {
        List<State> nf = states.stream().filter(s -> s.tool().equals(origin) && s.fixture() == Fixture.F1
                && s.kinds().contains(Kind.NOT_FOUND)).toList();
        return nf.stream().filter(s -> s.name().equals("notFound")).findFirst()
                .orElse(nf.isEmpty() ? null : nf.get(0));
    }

    /**
     * Feature 524 (D6 B1, measured at T002): the BOUNDARY forward page 1 serves 20 rows in 3,320 bytes at default,
     * 4 rows in 2,415 bytes at 2,500, and 1 row at 1,500, so 2,500 proves a multi-row budget cut.
     */
    static final int BUDGET_PAGE_BYTES = 2_500;

    private B st(String tool, String name) {
        return new B(tool, name);
    }

    // ---- proofs ---------------------------------------------------------------------------------------------

    static Predicate<JsonNode> has(String pointer) {
        return r -> !r.at(pointer).isMissingNode();
    }

    static Predicate<JsonNode> absent(String pointer) {
        return r -> r.at(pointer).isMissingNode();
    }

    static Predicate<JsonNode> code(String code) {
        return r -> {
            for (JsonNode d : r.path("diagnostics")) {
                if (code.equals(d.path("code").asText())) {
                    return true;
                }
            }
            return false;
        };
    }

    /** A review packet's diagnostics live under {@code meta}. */
    static boolean metaCode(JsonNode r, String code) {
        for (JsonNode d : r.path("meta").path("diagnostics")) {
            if (code.equals(d.path("code").asText())) {
                return true;
            }
        }
        return false;
    }

    /** Feature 524: the page's served row count lies in {@code [min, max]}. */
    static Predicate<JsonNode> returned(int min, int max) {
        return r -> {
            int returned = r.path("pageInfo").path("returned").asInt(-1);
            return returned >= min && returned <= max;
        };
    }

    /** Feature 524 (FR-006): the WARN {@code code} with details exactly {@code {maxResponseSize, offset}}. */
    static Predicate<JsonNode> budgetWarn(String code, int budget, int offset) {
        return r -> {
            for (JsonNode d : r.path("diagnostics")) {
                JsonNode details = d.path("details");
                if (code.equals(d.path("code").asText()) && "WARN".equals(d.path("severity").asText())
                        && details.size() == 2 && details.path("maxResponseSize").asInt(-1) == budget
                        && details.path("offset").asInt(-1) == offset) {
                    return true;
                }
            }
            return false;
        };
    }

    static Predicate<JsonNode> deferred() {
        return r -> "deferred".equals(r.path("status").asText()) && r.hasNonNull("resultHandle");
    }

    static Predicate<JsonNode> text(String pointer, String value) {
        return r -> value.equals(r.at(pointer).asText(null));
    }

    private static Map<String, Object> with(Map<String, Object> a, Object... kv) {
        Map<String, Object> out = new LinkedHashMap<>(a);
        for (int i = 0; i < kv.length; i += 2) {
            out.put((String) kv[i], kv[i + 1]);
        }
        return out;
    }

    private static void shrink(Path file) {
        try {
            java.nio.file.Files.writeString(file, "package example;\n");
        } catch (java.io.IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }

    private static String rootOfF1() {
        try {
            return SchemaConformanceFixture.shared().root().toString();
        } catch (Exception ex) {
            throw new IllegalStateException("shared fixture unavailable", ex);
        }
    }

    private void detailLevels(String tool, Map<String, Object> base) {
        for (String level : List.of("summary", "standard", "full")) {
            st(tool, "detail-" + level).req(with(base, "detailLevel", level)).branch(0)
                    .projection("detailLevel=" + level).proof("not deferred", absent("/resultHandle")).add();
        }
    }

    // ---- the table ------------------------------------------------------------------------------------------

    private void each(String tool, String input, List<String> values, Map<String, Object> base, Predicate<JsonNode> p,
            String proofText) {
        for (String v : values) {
            st(tool, input + "-" + v).req(with(base, input, v)).branch(0).projection(input + "=" + v)
                    .proof(proofText, p).add();
        }
    }

    private List<State> build() {
        String root = rootOfF1();
        Predicate<JsonNode> direct = absent("/resultHandle");

        // assemble_fix_context
        st("assemble_fix_context", "method").req(Map.of("artifactId", M)).kinds(Kind.CLEAN)
                .proof("callers present", has("/callers")).add();
        st("assemble_fix_context", "notFound").req(Map.of("artifactId", X)).kinds(Kind.NOT_FOUND)
                .proof("fix_context.subject_not_found", text("/status", "fix_context.subject_not_found")).add();
        detailLevels("assemble_fix_context", Map.of("artifactId", M));
        each("assemble_fix_context", "intent", List.of("modify-behavior", "rename", "add-test", "assess-risk"),
                Map.of("artifactId", M), has("/subject"), "subject present");
        st("assemble_fix_context", "deferral").req(Map.of("artifactId", M, "deliveryPolicy", "defer")).branch(1)
                .produce("assemble_fix_context.handle", "/resultHandle")
                .proof("deferred", deferred()).add();
        // The tool's own validation reply (final gate r3): status + recoveryHint only, its own branch 2.
        st("assemble_fix_context", "invalidBudget").req(Map.of("artifactId", M, "tokenBudget", 0)).branch(2)
                .proof("validation.invalid_token_budget", text("/status", "validation.invalid_token_budget")).add();
        st("assemble_fix_context", "deferral-invalidBudget").req(Map.of("artifactId", M, "tokenBudget", 0,
                "deliveryPolicy", "defer")).branch(1).produce("assemble_fix_context.vbHandle", "/resultHandle")
                .proof("deferred", deferred()).add();

        // assemble_related_context
        st("assemble_related_context", "prompt").req(Map.of("prompt", "how does Greeter work"))
                .kinds(Kind.ROWS, Kind.CLEAN).proof("not deferred", direct).add();
        st("assemble_related_context", "nonsense").req(Map.of("prompt", "zzzz qqqq wwww"))
                .kinds(Kind.ZERO, Kind.DIAG).proof("related.low_signal", code("related.low_signal")).add();
        detailLevels("assemble_related_context", Map.of("prompt", "how does Greeter work"));
        each("assemble_related_context", "intent", List.of("understand", "modify"),
                Map.of("prompt", "how does Greeter work"), direct, "not deferred");
        st("assemble_related_context", "deferral").req(Map.of("prompt", "how does Greeter work", "deliveryPolicy",
                "defer")).branch(1).produce("assemble_related_context.handle", "/resultHandle")
                .proof("deferred", deferred()).add();

        // assemble_review_context
        // Targets are {ref, kind} objects; a bare string is dropped and the reply is the targets.empty error.
        each("assemble_review_context", "role", List.of("code-reviewer", "test-reviewer", "architecture-reviewer"),
                Map.of("targets", List.of(Map.of("ref", C, "kind", "artifactId"))),
                r -> r.has("deterministic") && !metaCode(r, "targets.empty") && !metaCode(r, "target.unresolved"),
                "deterministic, target resolved");
        st("assemble_review_context", "unknown").req(Map.of("role", "code-reviewer", "targets",
                List.of(Map.of("ref", X, "kind", "artifactId")))).kinds(Kind.NOT_FOUND)
                .proof("target.unresolved", r -> metaCode(r, "target.unresolved")).add();

        // check_facts
        Map<String, Object> trueClaim = Map.of("predicate", "has-kind", "subject", Map.of("ref", C),
                "kind", "java.class");
        st("check_facts", "true").req(Map.of("claims", List.of(trueClaim))).kinds(Kind.ROWS, Kind.CLEAN)
                .proof("one confirmed", r -> r.at("/rollup/confirmed").asInt() == 1).add();
        st("check_facts", "unknownSubject").req(Map.of("claims", List.of(Map.of("predicate", "has-kind",
                "subject", Map.of("ref", X), "kind", "java.class")))).kinds(Kind.NOT_FOUND)
                .proof("subject-not-found", r -> r.at("/rollup/subject-not-found").asInt() == 1).add();
        st("check_facts", "empty").req(Map.of("claims", List.of())).kinds(Kind.ZERO)
                .proof("rollup present", has("/rollup")).add();
        st("check_facts", "notIndexed").on(Fixture.F0).req(Map.of("claims", List.of(trueClaim))).branch(1)
                .proof("check_facts.not_indexed", r -> r.toString().contains("check_facts.not_indexed")).add();
        // Distinct subjects, so rows do not collapse into resultsDefaults and a prefix can fit where all cannot.
        List<Object> eight = new java.util.ArrayList<>();
        for (String ref : List.of(C, M, Z, R, CTOR, "java.class:example.GreeterUser",
                "java.method:example.Greeter#shout()", "java.method:example.GreeterUser#run()")) {
            eight.add(Map.of("predicate", "has-kind", "subject", Map.of("ref", ref), "kind", "java.class"));
        }
        st("check_facts", "partial").on(Fixture.CAPPED).cap(2000).req(Map.of("claims", eight))
                .kinds(Kind.ROWS, Kind.DIAG).proof("check_facts.delivery_truncated",
                        code("check_facts.delivery_truncated")).add();
        st("check_facts", "refusal").on(Fixture.CAPPED).req(Map.of("claims", List.of(trueClaim))).branch(2)
                .proof("check_facts.delivery_refused", code("check_facts.delivery_refused")).add();

        // describe_artifact_structure
        st("describe_artifact_structure", "type").req(Map.of("artifactId", C)).kinds(Kind.ROWS, Kind.DIAG)
                .proof("clustering.not_indexed", code("clustering.not_indexed")).add();
        st("describe_artifact_structure", "clustered").on(Fixture.F2)
                .req(Map.of("artifactId", ClusterRecoveryFixture.FIRST)).kinds(Kind.CLEAN, Kind.ZERO)
                .proof("artifact present", has("/artifact")).add();
        st("describe_artifact_structure", "unbound").on(Fixture.F0).req(Map.of("artifactId", X)).branch(2)
                .kinds(Kind.NOT_FOUND, Kind.DIAG)
                .proof("artifact_structure.not_found", code("artifact_structure.not_found")).add();
        st("describe_artifact_structure", "notFound").req(Map.of("artifactId", X)).branch(2)
                .kinds(Kind.NOT_FOUND, Kind.DIAG).proof("artifact_structure.not_found",
                        code("artifact_structure.not_found")).add();
        detailLevels("describe_artifact_structure", Map.of("artifactId", M));
        st("describe_artifact_structure", "deferral").req(Map.of("artifactId", C, "deliveryPolicy", "defer"))
                .branch(1).produce("describe_artifact_structure.handle", "/resultHandle")
                .proof("deferred", deferred()).add();

        // detect_smells (not MADD-supported: no deferral state; see the dispositions)
        st("detect_smells", "scan").req(Map.of()).kinds(Kind.ROWS, Kind.DIAG)
                .proof("detect_smells.dangling.no_opt_in", code("detect_smells.dangling.no_opt_in")).add();
        st("detect_smells", "cycleOnly").req(Map.of("smellKinds", List.of("dependency.cycle"))).kinds(Kind.ZERO).proof("findingsCount 0", r -> r.path("findingsCount").asInt(-1) == 0).add();
        each("detect_smells", "minConfidence", List.of("EXACT", "MANUAL", "INFERRED", "HEURISTIC"), Map.of(),
                has("/findingsCount"), "findingsCount present");
        st("detect_smells", "page1").req(Map.of("maxFindings", 1)).kinds(Kind.PAGE)
                .produce("detect_smells.cursor", "/nextCursor").proof("findingsCount", has("/findingsCount")).add();
        st("detect_smells", "lastPage").req(ctx -> Map.of("maxFindings", 1000, "cursor",
                ctx.need("detect_smells.cursor"))).kinds(Kind.LAST).proof("findingsCount", has("/findingsCount"))
                .add();
        st("detect_smells", "refusal").on(Fixture.CAPPED).req(Map.of()).branch(1)
                .proof("detect_smells.delivery_refused", code("detect_smells.delivery_refused")).add();

        // explain_related: with `to` it answers paths (branch 0); without, it answers a downstream flow (branch 1,
        // added by plan D5 for that family)
        // 539: Even the self-reference explanation echoes both endpoint IDs. The byte
        // bound must distinguish an undeliverable explanation from a negative answer.
        String oversizedSelf = "java.class:" + "界".repeat(12_000);
        st("explain_related", "oversizeSelf").req(Map.of("from", oversizedSelf, "to", oversizedSelf))
                .branch(2).proof("no whyNot survives an oversized explanation",
                        r -> "explanation_too_large".equals(r.path("reason").asText())
                                && r.path("truncated").asBoolean() && !r.has("whyNot") && !r.has("paths")
                                && r.path("returnedPaths").asInt(-1) == 0 && r.path("omittedPaths").asInt(-1) == 0)
                .add();
        st("explain_related", "path").req(Map.of("from", R, "to", CTOR)).kinds(Kind.ROWS, Kind.CLEAN)
                .proof("paths present", has("/paths")).add();
        st("explain_related", "noPath").req(Map.of("from", M, "to", R)).kinds(Kind.ZERO)
                .proof("no paths", r -> r.has("generationId") && !r.has("paths")).add();
        st("explain_related", "selfPath").req(Map.of("from", R, "to", R)).kinds(Kind.ZERO)
                .proof("whyNot self_reference", text("/whyNot/reason", "self_reference")).add();
        st("explain_related", "pathNotFound").req(Map.of("from", X, "to", M)).kinds(Kind.NOT_FOUND)
                .proof("whyNot missing_endpoint", text("/whyNot/reason", "missing_endpoint")).add();
        each("explain_related", "style", List.of("proof", "summary"), Map.of("from", R, "to", CTOR),
                has("/generationId"), "generationId");
        st("explain_related", "budget").on(Fixture.BUDGET).req(Map.of("from",
                ServedReplyCoverageFixture.testId(0), "to", ServedReplyCoverageFixture.UNTESTED, "direction", "both"))
                .kinds(Kind.DIAG).proof("trace.search_budget_exhausted",
                        r -> r.path("diagnostics").toString().contains("trace.search_budget_exhausted")).add();
        each("explain_related", "direction", List.of("forward", "reverse", "both"), Map.of("from", R, "to", CTOR),
                has("/generationId"), "generationId");
        st("explain_related", "flow").req(Map.of("from", R)).branch(1)
                .proof("steps present", has("/steps")).add();
        st("explain_related", "noFlow").req(Map.of("from", M)).branch(1)
                .proof("flow.no_downstream_flow", code("flow.no_downstream_flow")).add();
        st("explain_related", "flowNotFound").req(Map.of("from", X)).branch(1)
                .proof("flow.entry_not_found", code("flow.entry_not_found")).add();

        // explain_stack_trace
        st("explain_stack_trace", "mapped").req(Map.of("stackTrace",
                "java.lang.RuntimeException\n\tat example.Greeter.greet(Greeter.java:12)"))
                .kinds(Kind.ROWS, Kind.CLEAN).proof("frames present", has("/frames")).add();
        st("explain_stack_trace", "unmapped").req(Map.of("stackTrace",
                "java.lang.IllegalStateException\n\tat a.B.c(B.java:1)")).kinds(Kind.NOT_FOUND)
                .proof("frame unmapped", text("/frames/0/status", "unmapped")).add();
        st("explain_stack_trace", "noFrames").req(Map.of("stackTrace", "not a stack trace"))
                .kinds(Kind.ZERO).proof("no frames", absent("/frames")).add();
        st("explain_stack_trace", "unbound").on(Fixture.F0).req(Map.of("stackTrace",
                "java.lang.RuntimeException\n\tat example.Greeter.greet(Greeter.java:12)")).kinds(Kind.DIAG)
                .proof("not deferred", direct).add();
        st("explain_stack_trace", "deferral").req(Map.of("stackTrace",
                "java.lang.RuntimeException\n\tat example.Greeter.greet(Greeter.java:12)", "deliveryPolicy",
                "defer")).branch(1).produce("explain_stack_trace.handle", "/resultHandle")
                .proof("deferred", deferred()).add();

        // find_unreferenced
        st("find_unreferenced", "mode-no_incoming").req(Map.of("mode", "no_incoming")).projection("mode=no_incoming")
                .kinds(Kind.ROWS, Kind.CLEAN).proof("mode no_incoming", text("/mode", "no_incoming")).add();
        st("find_unreferenced", "mode-orphan").req(Map.of("mode", "orphan")).projection("mode=orphan")
                .kinds(Kind.ZERO).proof("mode orphan", text("/mode", "orphan")).add();
        st("find_unreferenced", "mode-no_test").req(Map.of("mode", "no_test")).projection("mode=no_test")
                .kinds(Kind.DIAG).proof("find_unreferenced.no_evidence_producers",
                        code("find_unreferenced.no_evidence_producers")).add();
        st("find_unreferenced", "page1").req(Map.of("mode", "no_test", "limit", 1)).kinds(Kind.PAGE)
                .produce("find_unreferenced.cursor", "/nextCursor").proof("mode no_test", text("/mode", "no_test"))
                .add();
        st("find_unreferenced", "lastPage").req(ctx -> Map.of("mode", "no_test", "limit", 1000, "cursor",
                ctx.need("find_unreferenced.cursor"))).kinds(Kind.LAST).proof("mode no_test", text("/mode", "no_test"))
                .add();
        st("find_unreferenced", "deferral").req(Map.of("mode", "no_test", "deliveryPolicy", "defer")).branch(1)
                .produce("find_unreferenced.handle", "/resultHandle").proof("deferred", deferred()).add();

        // get_architecture
        st("get_architecture", "default").req(Map.of()).proof("totals present", has("/totals")).add();

        // get_artifact
        st("get_artifact", "type").req(Map.of("artifactId", C)).kinds(Kind.CLEAN)
                .proof("result present", has("/result")).add();
        st("get_artifact", "indexing").on(Fixture.INDEXING).req(Map.of("artifactId",
                ServedReplyIndexingFixture.ARTIFACT)).kinds(Kind.DIAG).proof("index.indexing_in_progress",
                code("index.indexing_in_progress")).add();
        st("get_artifact", "notFound").req(Map.of("artifactId", X)).branch(1).kinds(Kind.NOT_FOUND)
                .proof("error.code artifact.not_found", text("/error/code", "artifact.not_found")).add();
        st("get_artifact", "unbound").on(Fixture.F0).req(Map.of("artifactId", X)).branch(1)
                .kinds(Kind.NOT_FOUND)
                .proof("an error, no result", r -> r.has("error") && !r.has("result")).add();

        // get_cluster_info
        st("get_cluster_info", "notConfigured").req(Map.of()).branch(1)
                .proof("clustering.not_indexed", code("clustering.not_indexed")).add();
        st("get_cluster_info", "list").on(Fixture.F2).req(Map.of()).kinds(Kind.ROWS, Kind.CLEAN)
                .proof("two clusters", r -> r.path("totalClusterCount").asInt() == 2).add();
        st("get_cluster_info", "empty").on(Fixture.F2_EMPTY).req(Map.of()).branch(1).kinds(Kind.ZERO)
                .proof("no clusters", r -> r.path("totalClusterCount").asInt(-1) == 0).add();
        st("get_cluster_info", "byArtifact").on(Fixture.F2).req(Map.of("artifactId", ClusterRecoveryFixture.FIRST))
                .branch(2).proof("cluster present", has("/cluster")).add();
        st("get_cluster_info", "page1").on(Fixture.F2).req(Map.of("maxResults", 1)).kinds(Kind.PAGE)
                .produce("get_cluster_info.cursor", "/nextCursor").proof("clusters", has("/clusters")).add();
        st("get_cluster_info", "lastPage").on(Fixture.F2).req(ctx -> Map.of("maxResults", 100, "cursor",
                ctx.need("get_cluster_info.cursor"))).kinds(Kind.LAST).proof("clusters", has("/clusters")).add();
        st("get_cluster_info", "unknownArtifact").on(Fixture.F2).req(Map.of("artifactId", X)).branch(1)
                .kinds(Kind.NOT_FOUND, Kind.DIAG).proof("clustering.artifact_not_found",
                        code("clustering.artifact_not_found")).add();

        // get_code_fragment
        st("get_code_fragment", "method").req(Map.of("artifactId", M)).kinds(Kind.CLEAN)
                .proof("content present", has("/content")).add();
        st("get_code_fragment", "badEvidence").req(Map.of("artifactId", M, "evidenceIndex", 99)).branch(1)
                .proof("fragment.evidence_index_out_of_range", code("fragment.evidence_index_out_of_range")).add();
        st("get_code_fragment", "notFound").req(Map.of("artifactId", X)).branch(1).kinds(Kind.NOT_FOUND)
                .proof("fragment.artifact_not_found", code("fragment.artifact_not_found")).add();
        st("get_code_fragment", "unbound").on(Fixture.F0).req(Map.of("artifactId", X)).branch(1)
                .kinds(Kind.NOT_FOUND)
                .proof("fragment.artifact_not_found", code("fragment.artifact_not_found")).add();

        // get_plugin_info
        st("get_plugin_info", "roster").req(Map.of()).kinds(Kind.ROWS, Kind.CLEAN)
                .proof("plugins present", has("/plugins")).add();
        st("get_plugin_info", "tools").req(Map.of("pluginId", "java-source", "includeTools", true))
                .kinds(Kind.ZERO).proof("no plugins key", absent("/plugins")).add();
        st("get_plugin_info", "docs").req(Map.of("pluginId", "java-source", "sectionId", "overview"))
                .proof("sectionId echoed", text("/sectionId", "overview")).add();
        st("get_plugin_info", "unknownPlugin").req(Map.of("pluginId", "no-such-plugin", "sectionId", "overview"))
                .kinds(Kind.NOT_FOUND).proof("found false", r -> r.has("pluginId") && !r.path("found").asBoolean())
                .add();
        st("get_plugin_info", "discoveryFailure").on(Fixture.STALE_PLUGIN).req(Map.of()).kinds(Kind.DIAG)
                .proof("plugin.discovery_failed", r -> r.path("diagnostics").toString()
                        .contains("plugin.discovery_failed")).add();

        // get_test_coverage (rows and the page boundary need JUnit test methods: COVERAGE)
        st("get_test_coverage", "covered").on(Fixture.COVERAGE).req(Map.of("artifactId",
                ServedReplyCoverageFixture.SUBJECT)).kinds(Kind.ROWS, Kind.PAGE).proof("status ok", text("/status", "ok"))
                .add();
        st("get_test_coverage", "uncovered").req(Map.of("artifactId", Z)).kinds(Kind.ZERO, Kind.DIAG, Kind.LAST)
                .proof("test_coverage.no_entries", code("test_coverage.no_entries")).add();
        st("get_test_coverage", "notFound").req(Map.of("artifactId", X)).kinds(Kind.NOT_FOUND, Kind.CLEAN)
                .proof("unknown coverage subject", text("/status", "test_coverage.not_indexed")).add();
        st("get_test_coverage", "deferral").req(Map.of("artifactId", C, "deliveryPolicy", "defer"))
                .branch(1).produce("get_test_coverage.handle", "/resultHandle").proof("deferred", deferred()).add();
        st("get_test_coverage", "directFailure").req(Map.of("artifactId", X, "deliveryPolicy", "defer"))
                .kinds(Kind.NOT_FOUND).proof("no handle on failure", r -> !r.has("resultHandle")
                        && "test_coverage.not_indexed".equals(r.path("status").asText())).add();
        detailLevels("get_test_coverage", Map.of("artifactId", C));

        // get_tool_docs (projection per section; plan D5 branch per section family)
        st("get_tool_docs", "all").req(Map.of("toolName", "impact")).branch(0).projection("section=all")
                .proof("toolName present", has("/toolName")).add();
        st("get_tool_docs", "params").req(Map.of("toolName", "impact", "section", "params")).branch(1)
                .projection("section=params").proof("schema object", r -> r.isObject() && r.has("type")).add();
        st("get_tool_docs", "output").req(Map.of("toolName", "impact", "section", "output")).branch(1)
                .projection("section=output").proof("schema object", r -> r.isObject() && r.has("oneOf")).add();
        st("get_tool_docs", "manual").req(Map.of("toolName", "impact", "section", "manual")).branch(2)
                .projection("section=manual").proof("a string", JsonNode::isTextual).add();
        st("get_tool_docs", "examples").req(Map.of("toolName", "impact", "section", "examples")).branch(3)
                .projection("section=examples").proof("an array", JsonNode::isArray).add();
        for (String section : List.of("catalog", "workflows", "routing")) {
            st("get_tool_docs", section).req(Map.of("toolName", "impact", "section", section))
                    .branch("routing".equals(section) ? 0 : 4)
                    .projection("section=" + section).proof("an object", JsonNode::isObject).add();
        }
        st("get_tool_docs", "unknownTool").req(Map.of("toolName", "no_such_tool")).branch(5)
                .proof("invalid_parameters", text("/error", "invalid_parameters")).add();

        // impact
        st("impact", "rows").req(Map.of("artifactId", C)).kinds(Kind.ROWS, Kind.DIAG)
                .proof("impact.member_rollup", code("impact.member_rollup")).add();
        st("impact", "clean").req(Map.of("artifactId", M)).kinds(Kind.ROWS, Kind.CLEAN)
                .proof("method origin", text("/originArtifactId", M)).add();
        st("impact", "honestZero").req(Map.of("artifactId", Z)).kinds(Kind.ZERO, Kind.DIAG)
                .proof("impact.no_dependents", code("impact.no_dependents")).add();
        st("impact", "notFound").req(Map.of("artifactId", X)).kinds(Kind.NOT_FOUND, Kind.DIAG)
                .proof("impact.artifact_not_found", code("impact.artifact_not_found")).add();
        st("impact", "page1").req(Map.of("artifactId", C, "maxResults", 1)).kinds(Kind.PAGE)
                .produce("impact.cursor", "/continuation/cursor").proof("origin", has("/originArtifactId")).add();
        st("impact", "lastPage").req(ctx -> Map.of("artifactId", C, "maxResults", 1000, "cursor",
                ctx.need("impact.cursor"))).kinds(Kind.LAST).proof("origin", has("/originArtifactId")).add();
        detailLevels("impact", Map.of("artifactId", C));
        st("impact", "deferral").req(Map.of("artifactId", C, "deliveryPolicy", "defer")).branch(1)
                .produce("impact.handle", "/resultHandle").proof("deferred", deferred()).add();
        st("impact", "refusal").on(Fixture.CAPPED).req(Map.of("artifactId", C, "deliveryPolicy", "direct"))
                .branch(2).proof("envelope_too_large", text("/truncation/reason", "envelope_too_large")).add();

        // manage_project_index (read-only on F1 here; bind/reindex on PRIVATE at the end of the table)
        st("manage_project_index", "inspect").req(Map.of("action", "inspect")).projection("action=inspect")
                .kinds(Kind.CLEAN).proof("state SUCCEEDED", text("/state", "SUCCEEDED")).add();
        st("manage_project_index", "inspectVerbose").req(Map.of("action", "inspect", "verbose", true))
                .kinds(Kind.DIAG).proof("state SUCCEEDED", text("/state", "SUCCEEDED")).add();
        st("manage_project_index", "diagnose").req(Map.of("action", "diagnose")).branch(1)
                .projection("action=diagnose").proof("recoveryHintTypes", has("/recoveryHintTypes")).add();

        // manage_snapshot (export reads F1; import writes PRIVATE at the end of the table)
        st("manage_snapshot", "export").req(ctx -> Map.of("action", "export", "snapshotPath",
                ctx.need("snapshot.path"))).kinds(Kind.CLEAN).projection("action=export")
                .proof("ok true", r -> r.path("ok").asBoolean(false)).add();

        // query_graph (its not-found reply is the declared error envelope, branch 1; plan D13)
        st("query_graph", "rows").req(Map.of("from", M, "direction", "both")).kinds(Kind.ROWS, Kind.CLEAN)
                .proof("expansionCount", has("/expansionCount")).add();
        st("query_graph", "zero").req(Map.of("from", Z, "direction", "incoming")).kinds(Kind.ZERO)
                .proof("no nodes", r -> r.has("expansionCount") && !r.has("nodes") && !r.has("buckets")).add();
        each("query_graph", "direction", List.of("outgoing", "incoming", "both"), Map.of("from", M),
                has("/expansionCount"), "expansionCount");
        each("query_graph", "groupBy", List.of("kind", "edge-type"), Map.of("from", M, "direction", "both"),
                has("/buckets"), "buckets");
        st("query_graph", "clamped").req(Map.of("from", M, "maxDepth", 1000)).kinds(Kind.DIAG)
                .proof("graph_query.clamped", code("graph_query.clamped")).add();
        st("query_graph", "notFound").req(Map.of("from", X)).branch(1).kinds(Kind.NOT_FOUND)
                .proof("graph_query.artifact_not_found", text("/code", "graph_query.artifact_not_found")).add();
        st("query_graph", "refusal").on(Fixture.CAPPED).req(Map.of("from", M, "direction", "both")).branch(2)
                .proof("query_graph.delivery_refused", code("query_graph.delivery_refused")).add();

        // quality_report
        // linkResolution is a nested oneOf (available / unavailable): default serves the first, noJava the second.
        st("quality_report", "default").req(Map.of()).kinds(Kind.ROWS).proof("linkResolution available",
                r -> r.has("passed") && r.path("linkResolution").path("available").asBoolean(false)).add();
        st("quality_report", "noJava").req(ctx -> Map.of("projectRoot", ctx.need("empty.root"))).kinds(Kind.ZERO)
                .proof("zero production LOC, linkResolution unavailable", r -> r.path("productionJavaLoc").asInt(-1) == 0
                        && r.path("linkResolution").path("available").isBoolean()
                        && !r.path("linkResolution").path("available").asBoolean()).add();

        // read_cached_result (handle minted by impact/deferral above; the payload is impact's)
        for (String delivery : List.of("summary", "standard", "full")) {
            st("read_cached_result", "delivery-" + delivery).req(ctx -> Map.of("resultHandle",
                    ctx.need("impact.handle"), "delivery", delivery)).branch(2).origin("impact")
                    .projection("delivery=" + delivery)
                    .proof("impact payload", text("/originArtifactId", C)).add();
        }
        // A negative-search payload carries status + caveat: read_cached_result's branch 1 (its own families).
        st("read_cached_result", "negativeSearch").req(ctx -> Map.of("resultHandle",
                ctx.need("find_unreferenced.handle"))).branch(1).origin("find_unreferenced")
                .proof("find_unreferenced payload", r -> r.has("caveat") && "no_test".equals(r.path("mode").asText()))
                .add();
        st("read_cached_result", "notFound").req(Map.of("resultHandle", "no-such-handle")).branch(0)
                .kinds(Kind.NOT_FOUND).proof("status not_found", text("/status", "not_found")).add();

        // recommend_tests (rows need JUnit test methods: COVERAGE)
        st("recommend_tests", "tested").on(Fixture.COVERAGE).req(Map.of("artifactIds",
                List.of(ServedReplyCoverageFixture.SUBJECT))).kinds(Kind.ROWS)
                .proof("status ok", text("/status", "ok")).add();
        st("recommend_tests", "untested").req(Map.of("artifactIds", List.of(Z))).kinds(Kind.ZERO)
                .proof("status ok", text("/status", "ok")).add();
        st("recommend_tests", "notFound").req(Map.of("artifactIds", List.of(X))).kinds(Kind.NOT_FOUND)
                .proof("gap not-indexed", text("/coverageGaps/0/reason", "not-indexed")).add();
        st("recommend_tests", "deferral").req(Map.of("artifactIds", List.of(C), "deliveryPolicy", "defer"))
                .branch(1).produce("recommend_tests.handle", "/resultHandle")
                .proof("deferred", deferred()).add();

        // resolve_symbol (ambiguity needs the second greet() owner: PRIVATE)
        st("resolve_symbol", "unique").req(Map.of("name", "Greeter")).branch(0).kinds(Kind.CLEAN)
                .proof("unique present", has("/unique")).add();
        st("resolve_symbol", "ambiguous").on(Fixture.PRIVATE).req(Map.of("name", "greet")).branch(1)
                .proof("candidates present", has("/candidates")).add();
        st("resolve_symbol", "none").req(Map.of("name", "NoSuchThingAtAll")).branch(2)
                .kinds(Kind.NOT_FOUND, Kind.DIAG).proof("noExactMatch", has("/noExactMatch")).add();
        st("resolve_symbol", "unbound").on(Fixture.F0).req(Map.of("name", "Greeter")).branch(3)
                .proof("resolve.index_unavailable", code("resolve.index_unavailable")).add();

        // search_artifacts
        st("search_artifacts", "rows").req(Map.of("query", "Greeter")).kinds(Kind.ROWS, Kind.DIAG)
                .proof("subject_seed.applied", r -> r.path("diagnostics").toString().contains("subject_seed")).add();
        st("search_artifacts", "plain").req(Map.of("query", "Greeter", "subjectSeed", false, "subjectAnchor", false,
                "graphExpand", false)).kinds(Kind.CLEAN).proof("generationId", has("/generationId")).add();
        st("search_artifacts", "zero").req(Map.of("query", "zzzzNoSuchSymbolZzzz")).kinds(Kind.ZERO)
                .proof("retrieval.no_results", r -> r.path("diagnostics").toString().contains("retrieval.no_results"))
                .add();
        each("search_artifacts", "groupBy", List.of("file", "none"), Map.of("query", "Greeter"),
                r -> r.has("files") || r.has("data"), "files or data");
        each("search_artifacts", "minConfidence", List.of("EXACT", "MANUAL", "INFERRED", "HEURISTIC"),
                Map.of("query", "Greeter"), has("/generationId"), "generationId");
        each("search_artifacts", "testScope", List.of("PROD", "TEST", "ANY"), Map.of("query", "Greeter"),
                has("/generationId"), "generationId");
        st("search_artifacts", "page1").req(Map.of("query", "Greeter", "maxResults", 1)).kinds(Kind.PAGE)
                .produce("search_artifacts.cursor", "/pageInfo/cursor").proof("generationId", has("/generationId"))
                .add();
        st("search_artifacts", "lastPage").req(ctx -> Map.of("query", "Greeter", "maxResults", 100, "cursor",
                ctx.need("search_artifacts.cursor"))).kinds(Kind.LAST).proof("generationId", has("/generationId"))
                .add();
        detailLevels("search_artifacts", Map.of("query", "Greeter"));
        st("search_artifacts", "deferral").req(Map.of("query", "Greeter", "deliveryPolicy", "defer")).branch(1)
                .produce("search_artifacts.handle", "/resultHandle")
                .proof("deferred", deferred()).add();

        // search_source (pages by hasMore + maxResults; it takes no cursor)
        st("search_source", "hits").req(Map.of("query", "greet", "projectRoot", root)).kinds(Kind.ROWS, Kind.CLEAN)
                .proof("total", r -> r.path("total").asInt() > 0).add();
        st("search_source", "zero").req(Map.of("query", "zzzzNoSuchTextZzzz", "projectRoot", root))
                .kinds(Kind.ZERO, Kind.DIAG).proof("total 0", r -> r.path("total").asInt(-1) == 0).add();
        st("search_source", "page1").req(Map.of("query", "greet", "projectRoot", root, "maxResults", 1))
                .kinds(Kind.PAGE).proof("returned 1", r -> r.path("returned").asInt() == 1).add();
        st("search_source", "lastPage").req(Map.of("query", "greet", "projectRoot", root, "maxResults", 100))
                .kinds(Kind.LAST).proof("total", r -> r.path("total").asInt() > 0).add();
        detailLevels("search_source", Map.of("query", "greet", "projectRoot", root));
        st("search_source", "deferral").req(Map.of("query", "greet", "projectRoot", root, "deliveryPolicy",
                "defer")).branch(1).produce("search_source.handle", "/resultHandle")
                .proof("deferred", deferred()).add();

        // structural_search
        st("structural_search", "rows").req(Map.of("match", Map.of("kind", "java.class"))).kinds(Kind.ROWS,
                Kind.CLEAN).proof("generationId", has("/generationId")).add();
        st("structural_search", "zero").req(Map.of("match", Map.of("kind", "java.nosuchkind"))).kinds(Kind.ZERO)
                .proof("generationId", has("/generationId")).add();
        st("structural_search", "leadingWildcard").req(Map.of("match", Map.of("name", "*eeter"))).kinds(Kind.DIAG)
                .proof("structural_search.leading_wildcard_scan", r -> r.path("diagnostics").toString()
                        .contains("structural_search.leading_wildcard_scan")).add();
        st("structural_search", "page1").req(Map.of("match", Map.of("kind", "java.class"), "maxResults", 1))
                .kinds(Kind.PAGE).produce("structural_search.cursor", "/pageInfo/cursor")
                .proof("generationId", has("/generationId")).add();
        st("structural_search", "lastPage").req(ctx -> Map.of("match", Map.of("kind", "java.class"), "maxResults",
                100, "cursor", ctx.need("structural_search.cursor"))).kinds(Kind.LAST)
                .proof("generationId", has("/generationId")).add();
        detailLevels("structural_search", Map.of("match", Map.of("kind", "java.class")));

        // trace_boundary_flow (523): branch 0 forward trace, 1 deferral envelope, 2 reverse trace, 3 no-rows (a reply
        // carrying no family row key), 4 the gateway's bounded wrapper (a payload over the tool's byte cap that was not
        // deferred). F1 has no boundary entrypoint, so its replies are no-match payloads on branch 3; the BOUNDARY
        // fixture serves every other trace family.
        st("trace_boundary_flow", "nonEntrypoint").req(Map.of("entrypoint", C)).branch(3).kinds(Kind.NOT_FOUND)
                .proof("entrypoint.no_match", code("entrypoint.no_match")).add();
        st("trace_boundary_flow", "notFound").req(Map.of("entrypoint", X)).branch(3).kinds(Kind.NOT_FOUND)
                .proof("entrypoint.no_match", code("entrypoint.no_match")).add();
        st("trace_boundary_flow", "bounded").on(Fixture.CAPPED).cap(250).req(Map.of("entrypoint", X)).branch(4)
                .proof("retrieval.response_truncated: not even the first key fits under 250 bytes",
                        code("retrieval.response_truncated")
                                .and(text("/truncation/reason", "first_item_too_large"))).add();
        st("trace_boundary_flow", "deferral").req(Map.of("entrypoint", C, "deliveryPolicy", "defer")).branch(1)
                .produce("trace_boundary_flow.handle", "/resultHandle")
                .proof("deferred", deferred()).add();
        Map<String, Object> resolved = Map.of("entrypoint", ServedReplyBoundaryFixture.ROUTE, "method", "GET");
        st("trace_boundary_flow", "forwardPage1").on(Fixture.BOUNDARY).req(resolved)
                .kinds(Kind.ROWS, Kind.DIAG, Kind.PAGE).produce("trace_boundary_flow.cursor", "/continuation/cursor")
                .proof("the route resolves to OwnerController#find(long) and pages",
                        text("/candidates/0/handler/artifactId", ServedReplyBoundaryFixture.HANDLER_ID)
                                .and(has("/continuation/cursor"))).add();
        st("trace_boundary_flow", "forwardLastPage").on(Fixture.BOUNDARY).req(ctx -> with(resolved, "cursor",
                ctx.need("trace_boundary_flow.cursor"))).kinds(Kind.LAST)
                .proof("the continued page ends the trace with its table hop and covering test",
                        absent("/continuation").and(text("/pageInfo/hasMore", "false"))
                                .and(text("/tables/0/kind", "db.table"))
                                .and(text("/tests/0/artifactId", ServedReplyBoundaryFixture.TEST_ID))).add();
        st("trace_boundary_flow", "forwardClean").on(Fixture.BOUNDARY)
                .req(Map.of("entrypoint", ServedReplyBoundaryFixture.ROUTE)).kinds(Kind.CLEAN)
                .proof("resolved with no method filter: no diagnostic",
                        text("/candidates/0/handler/artifactId", ServedReplyBoundaryFixture.HANDLER_ID)
                                .and(absent("/diagnostics"))).add();
        st("trace_boundary_flow", "forwardNoPersistence").on(Fixture.BOUNDARY)
                .req(Map.of("entrypoint", ServedReplyBoundaryFixture.ARCHIVE_ROUTE)).kinds(Kind.DIAG)
                .proof("entrypoint.no_persistence_hop", code("entrypoint.no_persistence_hop")).add();
        st("trace_boundary_flow", "forwardAuditPage1").on(Fixture.BOUNDARY)
                .req(Map.of("entrypoint", ServedReplyBoundaryFixture.AUDIT_ROUTE))
                .produce("trace_boundary_flow.auditCursor", "/continuation/cursor")
                .proof("the audit route resolves to OwnerController#audit(long) and pages",
                        text("/candidates/0/handler/artifactId", ServedReplyBoundaryFixture.AUDIT_HANDLER_ID)
                                .and(has("/continuation/cursor"))).add();
        st("trace_boundary_flow", "forwardTestsOnlyPage").on(Fixture.BOUNDARY).req(ctx -> Map.of("entrypoint",
                ServedReplyBoundaryFixture.AUDIT_ROUTE, "cursor", ctx.need("trace_boundary_flow.auditCursor")))
                .branch(3).proof("a continued page of covering tests only, with no family row and no diagnostic",
                        has("/tests/0/artifactId").and(absent("/candidates")).and(absent("/downstreamCalls"))
                                .and(absent("/tables")).and(absent("/diagnostics"))).add();
        st("trace_boundary_flow", "forwardUnresolved").on(Fixture.BOUNDARY)
                .req(Map.of("entrypoint", ServedReplyBoundaryFixture.ORPHAN_ROUTE))
                .proof("an unresolved candidate: unresolvedReason, no handler",
                        has("/candidates/0/unresolvedReason").and(absent("/candidates/0/handler"))).add();
        st("trace_boundary_flow", "reverseResolved").on(Fixture.BOUNDARY)
                .req(Map.of("tableName", ServedReplyBoundaryFixture.TABLE)).branch(2)
                .proof("owners: the JPA entity and a READ and a WRITE statement",
                        text("/entityRepositoryMappers/0/entity/artifactId", ServedReplyBoundaryFixture.ENTITY_ID)
                                .and(text("/statementReadersWriters/0/access", "READ"))
                                .and(text("/statementReadersWriters/1/access", "WRITE"))).add();
        // 524 (D6): a caller's maxResponseSize budget shortens each page; one row over the budget is served with a WARN.
        st("trace_boundary_flow", "forwardBudgetPage1").on(Fixture.BOUNDARY)
                .req(with(resolved, "maxResponseSize", BUDGET_PAGE_BYTES))
                .proof("a 2500-byte budget serves more than one and fewer than 20 rows, then a cursor",
                        returned(2, 19).and(has("/continuation/cursor"))
                                .and(code("entrypoint.page_budget_exceeded").negate())).add();
        st("trace_boundary_flow", "forwardBudgetOneRow").on(Fixture.BOUNDARY)
                .req(with(resolved, "maxResponseSize", 200))
                .proof("entrypoint.page_budget_exceeded {maxResponseSize: 200, offset: 0} on a one-row page",
                        returned(1, 1).and(budgetWarn("entrypoint.page_budget_exceeded", 200, 0))).add();
        st("trace_boundary_flow", "reverseBudgetOneRow").on(Fixture.BOUNDARY)
                .req(Map.of("tableName", ServedReplyBoundaryFixture.TABLE, "maxResponseSize", 200)).branch(2)
                .proof("table.page_budget_exceeded {maxResponseSize: 200, offset: 0} on a one-row page",
                        returned(1, 1).and(budgetWarn("table.page_budget_exceeded", 200, 0))).add();
        st("trace_boundary_flow", "entrypointNoMatch").on(Fixture.BOUNDARY).req(Map.of("entrypoint", "/nope"))
                .branch(3).kinds(Kind.NOT_FOUND, Kind.ZERO)
                .proof("entrypoint.no_match", code("entrypoint.no_match")).add();
        st("trace_boundary_flow", "methodFilterRemovedAll").on(Fixture.BOUNDARY)
                .req(Map.of("entrypoint", ServedReplyBoundaryFixture.ROUTE, "method", "DELETE")).branch(3)
                .kinds(Kind.ZERO).proof("entrypoint.method_filter_removed_all",
                        code("entrypoint.method_filter_removed_all")).add();
        st("trace_boundary_flow", "tableNoMatch").on(Fixture.BOUNDARY).req(Map.of("tableName", "nope")).branch(3)
                .kinds(Kind.NOT_FOUND).proof("table.no_match", code("table.no_match")).add();
        st("trace_boundary_flow", "tableNoRows").on(Fixture.BOUNDARY)
                .req(Map.of("tableName", ServedReplyBoundaryFixture.EMPTY_TABLE)).branch(3).kinds(Kind.ZERO)
                .proof("table.no_readers_writers", code("table.no_readers_writers")).add();
        st("trace_boundary_flow", "forwardDeferral").on(Fixture.BOUNDARY).req(with(resolved, "deliveryPolicy",
                "defer")).branch(1).produce("trace_boundary_flow.forwardHandle", "/resultHandle")
                .proof("deferred", deferred()).add();
        st("trace_boundary_flow", "reverseDeferral").on(Fixture.BOUNDARY).req(Map.of("tableName",
                ServedReplyBoundaryFixture.TABLE, "deliveryPolicy", "defer")).branch(1)
                .produce("trace_boundary_flow.reverseHandle", "/resultHandle").proof("deferred", deferred()).add();
        st("read_cached_result", "delivery-trace_boundary_flow-forward").on(Fixture.BOUNDARY)
                .req(ctx -> Map.of("resultHandle", ctx.need("trace_boundary_flow.forwardHandle"))).branch(2)
                .origin("trace_boundary_flow", 0).proof("the forward trace of OwnerController#find(long)",
                        text("/candidates/0/handler/artifactId", ServedReplyBoundaryFixture.HANDLER_ID)).add();
        st("read_cached_result", "delivery-trace_boundary_flow-reverse").on(Fixture.BOUNDARY)
                .req(ctx -> Map.of("resultHandle", ctx.need("trace_boundary_flow.reverseHandle"))).branch(2)
                .origin("trace_boundary_flow", 2).proof("the reverse trace of owners",
                        text("/entityRepositoryMappers/0/entity/artifactId", ServedReplyBoundaryFixture.ENTITY_ID))
                .add();

        // traverse
        st("traverse", "rows").req(Map.of("fromArtifactId", R, "toArtifactId", CTOR)).kinds(Kind.ROWS, Kind.CLEAN)
                .proof("generationId", has("/generationId")).add();
        st("traverse", "zero").req(Map.of("fromArtifactId", M, "linkTypeFilter", List.of("no_such_link")))
                .kinds(Kind.ZERO).proof("whyNot present", has("/whyNot")).add();
        st("traverse", "notFound").req(Map.of("fromArtifactId", X)).kinds(Kind.NOT_FOUND)
                .proof("whyNot missing_endpoint", text("/whyNot/code", "missing_endpoint")).add();
        each("traverse", "direction", List.of("forward", "reverse", "both"), Map.of("fromArtifactId", M),
                has("/generationId"), "generationId");
        st("traverse", "indexing").on(Fixture.INDEXING).req(Map.of("fromArtifactId",
                ServedReplyIndexingFixture.ARTIFACT)).kinds(Kind.DIAG).proof("index.indexing_in_progress",
                r -> r.path("diagnostics").toString().contains("index.indexing_in_progress")).add();
        st("traverse", "deferral").req(Map.of("fromArtifactId", M, "deliveryPolicy", "defer")).branch(1)
                .produce("traverse.handle", "/resultHandle")
                .proof("deferred", deferred()).add();

        // validate_refactoring
        for (String change : List.of("rename", "delete", "move")) {
            st("validate_refactoring", "changeType-" + change).req(Map.of("artifactId", C, "changeType", change))
                    .projection("changeType=" + change).proof("overall present", has("/overall")).add();
        }
        st("validate_refactoring", "changeType-signature-change").req(Map.of("artifactId", M, "changeType",
                "signature-change")).projection("changeType=signature-change").proof("overall present", has("/overall"))
                .add();
        st("validate_refactoring", "zero").req(Map.of("artifactId", Z, "changeType", "rename"))
                .proof("overall present", has("/overall")).add();
        st("validate_refactoring", "recovery").req(Map.of("artifactId", X, "changeType", "rename")).branch(1)
                .kinds(Kind.NOT_FOUND).proof("recoveryHint only", r -> r.has("recoveryHint") && !r.has("knownSummary"))
                .add();
        // The refusal is the core packer's at its fixed 262144-byte ceiling (not the MCP cap): one finding too large.
        st("validate_refactoring", "refusal").on(Fixture.COVERAGE).req(Map.of("artifactId",
                ServedReplyCoverageFixture.OVERSIZED_TARGET, "changeType", "rename")).branch(2)
                .proof("validate_refactoring.delivery_refused", r -> r.toString()
                        .contains("validate_refactoring.delivery_refused")).add();

        // read_cached_result delivers every MADD origin's payload (handles minted by the deferral states above).
        // Each is held to its own read_cached_result branch AND to the originating tool's schema (origin).
        // recommend_tests' payload carries caveat/changeSet: branch 1's own families. The rest: branch 2.
        // F1 has no boundary entrypoint, so trace_boundary_flow's deferred payload is its no-match family: that
        // delivery is tagged NOT_FOUND with the origin's own proof, and meets the not-found delivery obligation.
        for (String origin : DELIVERY_ORIGINS) {
            B delivery = st("read_cached_result", "delivery-" + origin).req(ctx -> Map.of("resultHandle",
                    ctx.need(origin + ".handle"))).branch(origin.equals("recommend_tests") ? 1 : 2).origin(origin);
            if (origin.equals("trace_boundary_flow")) {
                // 523: F1's no-match payload is served on the no-rows branch (3).
                delivery.origin(origin, 3).kinds(Kind.NOT_FOUND).proof("entrypoint.no_match",
                        code("entrypoint.no_match"));
            } else {
                delivery.proof("an origin payload, not a control envelope",
                        r -> r.isObject() && !r.has("resultHandle") && !r.has("meta"));
            }
            delivery.add();
        }
        // Except for coverage, explicit deferral includes not-found replies. Coverage fails directly.
        // Each origin's own not-found request is deferred and read back, held to the origin branch that reply is
        // served on, with the origin state's own proof; ServedReplyMatrixTest derives this obligation.
        for (String origin : new TreeSet<>(MaddDeliveryDecision.SUPPORTED_TOOLS)) {
            State nf = originNotFound(origin);
            boolean delivered = states.stream().anyMatch(s -> s.tool().equals("read_cached_result")
                    && origin.equals(s.origin()) && s.kinds().contains(Kind.NOT_FOUND));
            if (nf == null || delivered || origin.equals("get_test_coverage")) {
                continue;
            }
            State deferral = states.stream().filter(s -> s.id().equals(origin + "/deferral")).findFirst()
                    .orElseThrow(() -> new IllegalStateException(origin + " has no deferral state"));
            st(origin, "deferral-notFound").req(ctx -> {
                Map<String, Object> r = new LinkedHashMap<>(nf.request().apply(ctx));
                r.put("deliveryPolicy", "defer");
                return r;
            }).branch(deferral.branch()).produce(origin + ".nfHandle", "/resultHandle")
                    .proof("deferred", deferred()).add();
            st("read_cached_result", "delivery-" + origin + "-notFound").req(ctx -> Map.of("resultHandle",
                    ctx.need(origin + ".nfHandle"))).branch(origin.equals("recommend_tests") ? 1 : 2)
                    .origin(origin, nf.branch()).kinds(Kind.NOT_FOUND).proof(nf.proofText(), nf.proof()).add();
        }

        st("read_cached_result", "delivery-assemble_fix_context-invalidBudget").req(ctx -> Map.of("resultHandle",
                ctx.need("assemble_fix_context.vbHandle"))).branch(2).origin("assemble_fix_context", 2)
                .proof("validation.invalid_token_budget", text("/status", "validation.invalid_token_budget")).add();

        // Feature 533: manage_project_index action=receipts, read-only on PRIVATE (indexed by this build, so it has a
        // receipt set): a listing, a lookup, every reason filter (branch 2) and a refusal (branch 3).
        st("manage_project_index", "receiptsListing").on(Fixture.PRIVATE).req(ctx -> Map.of("action", "receipts",
                "projectRoot", ctx.need("private.root"))).branch(2).projection("action=receipts")
                .proof("status OK", text("/status", "OK")).add();
        st("manage_project_index", "receiptsLookup").on(Fixture.PRIVATE).req(ctx -> Map.of("action", "receipts",
                "projectRoot", ctx.need("private.root"), "path", "src/main/java/example/Greeter.java")).branch(2)
                .proof("status IN_SCOPE", text("/status", "IN_SCOPE")).add();
        for (String reason : List.of("too_large", "parse_failed", "unreadable", "other")) {
            st("manage_project_index", "receipts-" + reason).on(Fixture.PRIVATE).req(ctx -> Map.of("action",
                    "receipts", "projectRoot", ctx.need("private.root"), "reason", reason)).branch(2)
                    .projection("reason=" + reason).proof("status OK", text("/status", "OK")).add();
        }
        st("manage_project_index", "receiptsRefusal").on(Fixture.PRIVATE).req(ctx -> Map.of("action", "receipts",
                "projectRoot", ctx.need("private.root"), "path", "../outside.java")).branch(3)
                .proof("index.receipt_path_outside_root",
                        text("/error", "index.receipt_path_outside_root")).add();

        // ---- states that mutate PRIVATE: last, so every PRIVATE read above saw the indexed project ----
        // The source shrinks under the index: the fragment's range now runs past EOF (a WARN on success).
        st("get_code_fragment", "pastEof").on(Fixture.PRIVATE).req(ctx -> {
            shrink(Path.of(ctx.need("private.root")).resolve("src/main/java/example/Greeter.java"));
            return Map.of("artifactId", M);
        }).kinds(Kind.DIAG).proof("fragment.range_out_of_bounds", code("fragment.range_out_of_bounds")).add();
        st("manage_project_index", "bind").on(Fixture.PRIVATE).req(ctx -> Map.of("action", "bind", "projectRoot",
                ctx.need("private.root"))).projection("action=bind").proof("state present", has("/state")).add();
        st("manage_snapshot", "import").on(Fixture.PRIVATE).req(ctx -> Map.of("action", "import", "snapshotPath",
                ctx.need("snapshot.path"), "overwrite", true)).projection("action=import").kinds(Kind.DIAG)
                .proof("snapshot.imported", code("snapshot.imported")).add();
        st("manage_project_index", "reindex").on(Fixture.PRIVATE).req(ctx -> Map.of("action", "reindex",
                "projectRoot", ctx.need("private.root"))).projection("action=reindex")
                .proof("state present", has("/state")).add();
        return List.copyOf(states);
    }
}
