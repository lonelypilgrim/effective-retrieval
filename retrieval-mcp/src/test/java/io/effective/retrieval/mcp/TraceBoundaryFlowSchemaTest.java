package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.ContinuationMetadata;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.PageInfo;
import io.effective.retrieval.core.runtime.index.CoverageFixtures;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceResult;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceResult.EntrypointCandidate;
import io.effective.retrieval.core.runtime.trace.TableTraceResult;
import io.effective.retrieval.core.runtime.trace.TableTraceResult.Access;
import io.effective.retrieval.core.runtime.trace.TableTraceResult.EntityRepositoryMapper;
import io.effective.retrieval.core.runtime.trace.TableTraceResult.StatementReaderWriter;
import io.effective.retrieval.core.runtime.trace.TraceHop;
import io.effective.retrieval.core.runtime.trace.TraceResponseConfidence;
import io.effective.retrieval.core.runtime.trace.TraceResponseEnvelope;
import io.effective.retrieval.mcp.golden.SchemaValidator;
import io.effective.retrieval.mcp.schema.ServedSchemas;
import io.effective.retrieval.mcp.tools.TraceFromEntrypointTool;
import io.effective.retrieval.mcp.tools.TraceFromTableTool;
import java.lang.reflect.RecordComponent;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * Feature 523 — {@code trace_boundary_flow}'s served {@code outputSchema} describes what the tool serves: five
 * pairwise-disjoint branches (0 forward trace, 1 deferral envelope, 2 reverse trace, 3 no-rows, 4 the gateway's
 * bounded wrapper), closed objects
 * whose properties are the producer's key set (plan D10), closed values equal to the producer enums (D7), and
 * {@code required} sets that follow serving (D4). Served replies come from {@link ServedReplyBoundaryFixture}'s real
 * gateway; only the producer-key check builds producer-input records (TQ-003).
 */
class TraceBoundaryFlowSchemaTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String TOOL = "trace_boundary_flow";

    /** The {@code $defs} the schema declares (plan D3). */
    private static final List<String> DEFS = List.of("hop", "candidate", "statementRow", "entityRow", "continuation",
            "pageInfo", "responseConfidence", "diagnostic");

    /** Objects whose keys are not the tool's to close: a diagnostic's free-form details and its evidence summary. */
    private static final String OPEN = "^/diagnostics/\\d+/(details|evidence)$";

    /**
     * The bounded wrapper's free-form objects: the trace-payload prefix, a gateway diagnostic's details, and a
     * hint's suggested parameters.
     */
    private static final String OPEN_BOUNDED =
            "^(/result|/diagnostics/\\d+/details|/followUpHints/\\d+/suggestedParameters)$";

    /** The byte cap the bounded reply is served under (the guard's {@code trace_boundary_flow/bounded} state). */
    private static final int CAP = 250;

    /**
     * Plan D4 as amended in Clarifications: a shape's {@code required} is the intersection of keys over every served
     * object of that shape, restricted to the keys its producer always emits. The producer facts, per shape:
     * <ul>
     *   <li>branches: {@code subject} is the non-blank request (the gateway rejects a blank entrypoint and
     *       tableName), {@code truncated} is a primitive, {@code freshnessState} defaults to NOT_INDEXED
     *       ({@link TraceResponseEnvelope}). Branch 3 does not require {@code diagnostics}: a no-match reply
     *       carries its WARN/INFO code (D2), but a continued tests-only page carries a diagnostic only when the
     *       trace has one (523 diff gate, Opus);</li>
     *   <li>hop: {@link TraceHop} requires {@code artifactId}, {@code kind}, {@code confidence}; {@code advisory} is
     *       a primitive. {@code producer}/{@code sourcePath}/{@code reason} normalise to "" (stripped);</li>
     *   <li>candidate: built from a validated artifact's id and kind and the non-blank requested entrypoint
     *       ({@code EntrypointTraceReadModel}); {@code specificityRank} is a primitive;</li>
     *   <li>statement row: {@code statement} and {@code access} are always set ({@code TableSectionWalker});
     *       entity row: {@code entity};</li>
     *   <li>continuation: only built with a cursor ({@code TraceSegmentPager}); offset and hasMore are primitives;
     *       pageInfo: every numeric field and {@code hasMore} is a primitive;</li>
     *   <li>responseConfidence: {@link TraceResponseConfidence#from} sets all three or none (then stripped);</li>
     *   <li>diagnostic: {@link Diagnostic} validates code, severity, message, generationId, producer;</li>
     *   <li>branch 4 and its nested shapes: {@code McpResponseTruncator.truncateMap} always passes a map preview
     *       (never null; {@code {}} when nothing fits) and {@code responseWithReturnedSize} always builds the
     *       truncation metadata ({@link McpTruncationMetadata} validates all six), exactly one diagnostic with a
     *       non-empty {@code details} map and exactly one follow-up hint with parameters and a handle.</li>
     * </ul>
     */
    private static final Map<String, Set<String>> ALWAYS_EMITTED = Map.ofEntries(
            Map.entry("branch0", Set.of("subject", "truncated", "freshnessState")),
            Map.entry("branch2", Set.of("subject", "truncated", "freshnessState")),
            Map.entry("branch3", Set.of("subject", "truncated", "freshnessState")),
            Map.entry("hop", Set.of("artifactId", "kind", "confidence", "advisory")),
            Map.entry("candidate", Set.of("artifactId", "kind", "matchedString", "specificityRank")),
            Map.entry("statementRow", Set.of("statement", "access")),
            Map.entry("entityRow", Set.of("entity")),
            Map.entry("continuation", Set.of("cursor", "offset", "hasMore")),
            Map.entry("pageInfo", Set.of("total", "returned", "hasMore", "omittedCount", "byteEstimate",
                    "tokenEstimate")),
            Map.entry("responseConfidence", Set.of("highest", "lowest", "countsByBand")),
            Map.entry("countsByBand", Set.of()),
            Map.entry("diagnostic", Set.of("code", "severity", "message", "generationId", "producer")),
            Map.entry("branch4", Set.of("truncated", "result", "summary", "truncation", "diagnostics",
                    "followUpHints")),
            Map.entry("truncation", Set.of("maxResponseSize", "measuredOriginalSize", "returnedSize", "sizeUnit",
                    "reason", "droppedResults")),
            Map.entry("gatewayDiagnostic", Set.of("code", "severity", "message", "producer", "recommendedAction",
                    "details")),
            Map.entry("followUpHint", Set.of("type", "targetTool", "suggestedParameters", "reason",
                    "followupHandle")));

    private static ServedReplyBoundaryFixture fixture;
    private static Map<String, ServedReplyFixture.Reply> served;

    @AfterAll
    static void close() {
        if (fixture != null) {
            fixture.close();
        }
    }

    // ---- served replies -----------------------------------------------------------------------------------

    /** Every BOUNDARY request plan D6 lists, served once through the real gateway, keyed by name. */
    private static synchronized Map<String, ServedReplyFixture.Reply> served() throws Exception {
        if (served != null) {
            return served;
        }
        fixture = new ServedReplyBoundaryFixture(Files.createTempDirectory("served-reply-523-schema"));
        Map<String, Map<String, Object>> requests = new LinkedHashMap<>();
        Map<String, Object> resolved = Map.of("entrypoint", ServedReplyBoundaryFixture.ROUTE, "method", "GET");
        requests.put("forward-resolved", resolved);
        requests.put("forward-resolvedNoMethod", Map.of("entrypoint", ServedReplyBoundaryFixture.ROUTE));
        requests.put("forward-archive", Map.of("entrypoint", ServedReplyBoundaryFixture.ARCHIVE_ROUTE));
        requests.put("forward-unresolved", Map.of("entrypoint", ServedReplyBoundaryFixture.ORPHAN_ROUTE));
        requests.put("forward-filterRemovedAll", Map.of("entrypoint", ServedReplyBoundaryFixture.ROUTE,
                "method", "DELETE"));
        requests.put("forward-noMatch", Map.of("entrypoint", "/nope"));
        requests.put("reverse-resolved", Map.of("tableName", ServedReplyBoundaryFixture.TABLE));
        requests.put("reverse-noRows", Map.of("tableName", ServedReplyBoundaryFixture.EMPTY_TABLE));
        requests.put("reverse-noMatch", Map.of("tableName", "nope"));
        requests.put("forward-deferral", Map.of("entrypoint", ServedReplyBoundaryFixture.ROUTE, "method", "GET",
                "deliveryPolicy", "defer"));
        requests.put("reverse-deferral", Map.of("tableName", ServedReplyBoundaryFixture.TABLE,
                "deliveryPolicy", "defer"));
        Map<String, ServedReplyFixture.Reply> out = new LinkedHashMap<>();
        for (var e : requests.entrySet()) {
            out.put(e.getKey(), ServedReplyFixture.call(fixture.gateway, TOOL, e.getValue()));
        }
        String cursor = out.get("forward-resolved").restored().path("continuation").path("cursor").asText(null);
        assertThat(cursor).as("the resolved route pages (fixture premise)").isNotNull();
        Map<String, Object> next = new LinkedHashMap<>(resolved);
        next.put("cursor", cursor);
        out.put("forward-lastPage", ServedReplyFixture.call(fixture.gateway, TOOL, next));
        // The audit route's tests segment crosses the page boundary, so its continued page carries tests only.
        Map<String, Object> audit = Map.of("entrypoint", ServedReplyBoundaryFixture.AUDIT_ROUTE);
        out.put("forward-auditPage1", ServedReplyFixture.call(fixture.gateway, TOOL, audit));
        String auditCursor = out.get("forward-auditPage1").restored().path("continuation").path("cursor")
                .asText(null);
        assertThat(auditCursor).as("the audit route pages (fixture premise)").isNotNull();
        Map<String, Object> auditNext = new LinkedHashMap<>(audit);
        auditNext.put("cursor", auditCursor);
        out.put("forward-testsOnly", ServedReplyFixture.call(fixture.gateway, TOOL, auditNext));
        // The guard's bounded state: F1's no-match payload served through a descriptor capped at CAP bytes.
        out.put("bounded", ServedReplyFixture.call(ServedReplyConformanceTest.capped(TOOL, CAP), TOOL,
                Map.of("entrypoint", ServedReplyStates.X)));
        served = out;
        return out;
    }

    private static JsonNode restored(String name) throws Exception {
        return served().get(name).restored();
    }

    // ---- schema helpers -----------------------------------------------------------------------------------

    private static JsonNode schema() {
        return ServedSchemas.served().outputSchema(TOOL);
    }

    private static List<JsonNode> branches() {
        return ServedReplyConformanceTest.branches(schema());
    }

    /** Branch {@code i}, with the root's {@code $defs} attached so its references resolve. */
    private static JsonNode branch(int i) {
        return ServedReplyConformanceTest.withDefs(schema(), branches().get(i));
    }

    private static List<Integer> matchingBranches(JsonNode reply) {
        List<Integer> out = new ArrayList<>();
        for (int i = 0; i < branches().size(); i++) {
            if (SchemaValidator.validate(branch(i), reply).isEmpty()) {
                out.add(i);
            }
        }
        return out;
    }

    private static JsonNode resolve(JsonNode node) {
        JsonNode current = node;
        while (current != null && current.has("$ref")) {
            current = schema().at(current.get("$ref").asText().substring(1));
        }
        return current == null ? JSON.missingNode() : current;
    }

    private static JsonNode def(String name) {
        return schema().path("$defs").path(name);
    }

    private static Set<String> names(JsonNode object) {
        Set<String> out = new TreeSet<>();
        object.fieldNames().forEachRemaining(out::add);
        return out;
    }

    private static Set<String> enumValues(JsonNode property) {
        Set<String> out = new TreeSet<>();
        resolve(property).path("enum").forEach(v -> out.add(v.asText()));
        return out;
    }

    private static Set<String> producerEnum(Class<? extends Enum<?>> type) {
        return Arrays.stream(type.getEnumConstants()).map(Enum::name).collect(Collectors.toCollection(TreeSet::new));
    }

    private static Set<String> required(JsonNode shape) {
        Set<String> out = new TreeSet<>();
        resolve(shape).path("required").forEach(v -> out.add(v.asText()));
        return out;
    }

    // ---- producer-key completeness (D10) ------------------------------------------------------------------

    private static TraceHop hop(String id, Confidence band) {
        return new TraceHop(id, "java.method", "calls", "java-calls", "src/main/java/example/A.java", 3, 5,
                "calls", band);
    }

    private static TraceResponseEnvelope fullEnvelope(String subject, List<TraceHop> hops) {
        Diagnostic diagnostic = new Diagnostic("entrypoint.no_persistence_hop", DiagnosticSeverity.INFO,
                "No persistence hop.", List.of("java.method:example.A#a()"), "src/main/java/example/A.java:3",
                List.of(new Evidence("p", "src/main/java/example/A.java", 3, 5, "a()", "calls", Confidence.EXACT)),
                "Use trace_from_table.", "gen-1", "core-runtime", Map.of("hint", "x"));
        return new TraceResponseEnvelope(subject, 8, 20,
                new ContinuationMetadata("c1", 20, null, List.of(), true, List.of()), true,
                TraceResponseConfidence.from(hops), GenerationFreshnessState.CURRENT, List.of(diagnostic),
                new PageInfo(30, 20, true, 10, "c1", 400, 100));
    }

    /** Every optional producer field populated, every confidence band present. */
    private static List<TraceHop> allBands(String prefix) {
        return Stream.of(Confidence.values()).map(c -> hop("java.method:example." + prefix + c + "#m()", c))
                .toList();
    }

    private static JsonNode wire(Map<String, Object> payload) throws Exception {
        return OutputClosureReplyTest.restore(JSON.readTree(ResponseJson.toJson(payload)));
    }

    private static JsonNode fullForward() throws Exception {
        List<TraceHop> hops = allBands("F");
        EntrypointCandidate candidate = new EntrypointCandidate("spring.endpoint:example.A#GET", "spring.endpoint",
                "/a", 1, "1 literal segment(s)", List.of("GET"), hops.get(0), "a second candidate's reason");
        return wire(TraceFromEntrypointTool.toPayload(new EntrypointTraceResult(fullEnvelope("/a", hops),
                List.of(candidate), List.of(hops.get(1)), List.of(hops.get(2)), List.of(hops.get(3)))));
    }

    private static JsonNode fullReverse() throws Exception {
        List<TraceHop> hops = allBands("R");
        StatementReaderWriter row = new StatementReaderWriter(hops.get(0), Access.WRITE, hops.get(1), 2);
        EntityRepositoryMapper mapper = new EntityRepositoryMapper(hops.get(2), hops.get(3), 2);
        return wire(TraceFromTableTool.toPayload(new TableTraceResult(fullEnvelope("owners", hops), List.of(row),
                List.of(mapper), List.of(hops.get(0)))));
    }

    /** Walks a payload beside its schema and reports every object whose keys differ from the declared properties. */
    private static void keysEqualDeclared(JsonNode payload, JsonNode schemaNode, String path, List<String> out) {
        JsonNode s = resolve(schemaNode);
        if (payload.isArray()) {
            for (int i = 0; i < payload.size(); i++) {
                keysEqualDeclared(payload.get(i), s.path("items"), path + "/" + i, out);
            }
            return;
        }
        if (!payload.isObject() || path.matches(OPEN)) {
            return;
        }
        if (!s.has("properties")) {
            out.add(path + ": the schema declares no properties for " + names(payload));
            return;
        }
        Set<String> declared = names(s.get("properties"));
        if (!declared.equals(names(payload))) {
            out.add(path + ": declared " + declared + " but the producer emits " + names(payload));
        }
        for (Iterator<Map.Entry<String, JsonNode>> it = payload.fields(); it.hasNext(); ) {
            Map.Entry<String, JsonNode> field = it.next();
            keysEqualDeclared(field.getValue(), s.get("properties").path(field.getKey()),
                    path + "/" + field.getKey(), out);
        }
    }

    @Test
    void declaredPropertiesEqualProducerKeys() throws Exception {
        List<String> mismatches = new ArrayList<>();
        JsonNode forward = fullForward();
        JsonNode reverse = fullReverse();
        keysEqualDeclared(forward, branch(0), "", mismatches);
        keysEqualDeclared(reverse, branch(2), "", mismatches);
        assertThat(mismatches).as("every producer key is declared, and nothing else").isEmpty();
        assertThat(SchemaValidator.validate(branch(0), forward)).as("the all-keys forward payload is legal").isEmpty();
        assertThat(SchemaValidator.validate(branch(2), reverse)).as("the all-keys reverse payload is legal").isEmpty();
        assertThat(matchingBranches(forward)).containsExactly(0);
        assertThat(matchingBranches(reverse)).containsExactly(2);
    }

    // ---- closed values and closed objects (D7, D3) ----------------------------------------------------------

    @Test
    void everyClosedValueEqualsItsProducerEnum() {
        Set<String> bands = producerEnum(Confidence.class);
        assertThat(enumValues(def("hop").path("properties").path("confidence"))).as("hop confidence")
                .isEqualTo(bands);
        JsonNode rc = def("responseConfidence").path("properties");
        assertThat(enumValues(rc.path("highest"))).as("responseConfidence.highest").isEqualTo(bands);
        assertThat(enumValues(rc.path("lowest"))).as("responseConfidence.lowest").isEqualTo(bands);
        assertThat(names(resolve(rc.path("countsByBand")).path("properties"))).as("countsByBand properties")
                .isEqualTo(bands);
        assertThat(enumValues(def("statementRow").path("properties").path("access"))).as("statement access")
                .isEqualTo(producerEnum(Access.class));
        assertThat(enumValues(def("diagnostic").path("properties").path("severity"))).as("diagnostic severity")
                .isEqualTo(producerEnum(DiagnosticSeverity.class));
        for (int b : List.of(0, 2, 3)) {
            assertThat(enumValues(branch(b).path("properties").path("freshnessState")))
                    .as("branch %d freshnessState", b).isEqualTo(producerEnum(GenerationFreshnessState.class));
        }
    }

    private static void closure(JsonNode node, String path, List<String> open) {
        if (node == null || !node.isObject()) {
            return;
        }
        if (node.has("properties")) {
            if (!node.path("additionalProperties").isBoolean() || node.get("additionalProperties").asBoolean()) {
                open.add(path);
            }
            node.get("properties").fields().forEachRemaining(f -> {
                if (!(path.endsWith("$defs/diagnostic") && Set.of("details", "evidence").contains(f.getKey()))) {
                    closure(f.getValue(), path + "/properties/" + f.getKey(), open);
                }
            });
        }
        closure(node.get("items"), path + "/items", open);
    }

    @Test
    void closedObjectsStayClosed() {
        assertThat(branches()).as("five branches: forward, deferral, reverse, no-rows, bounded").hasSize(5);
        assertThat(names(schema().path("$defs"))).as("declared shapes").containsAll(DEFS);
        List<String> open = new ArrayList<>();
        for (String name : DEFS) {
            if (!def(name).has("properties")) {
                open.add("$defs/" + name + " (no properties)");
            }
            closure(def(name), "$defs/" + name, open);
        }
        for (int b : List.of(0, 2, 3, 4)) {
            if (!branches().get(b).has("properties")) {
                open.add("oneOf/" + b + " (no properties)");
            }
            closure(branches().get(b), "oneOf/" + b, open);
        }
        assertThat(open).as("every trace object is additionalProperties:false (diagnostic details/evidence aside)")
                .isEmpty();
    }

    // ---- served families (D2, D6) ---------------------------------------------------------------------------

    @Test
    void familiesAreExclusiveOnServedReplies() throws Exception {
        Map<String, Integer> expected = new LinkedHashMap<>();
        for (String forward : List.of("forward-resolved", "forward-resolvedNoMethod", "forward-archive",
                "forward-unresolved", "forward-lastPage")) {
            expected.put(forward, 0);
        }
        expected.put("forward-deferral", 1);
        expected.put("reverse-deferral", 1);
        expected.put("reverse-resolved", 2);
        for (String none : List.of("forward-filterRemovedAll", "forward-noMatch", "reverse-noRows",
                "reverse-noMatch")) {
            expected.put(none, 3);
        }
        expected.put("bounded", 4);
        expected.put("forward-auditPage1", 0);
        expected.put("forward-testsOnly", 3);
        Map<String, List<Integer>> actual = new LinkedHashMap<>();
        Map<String, List<Integer>> want = new LinkedHashMap<>();
        for (var e : expected.entrySet()) {
            actual.put(e.getKey(), matchingBranches(restored(e.getKey())));
            want.put(e.getKey(), List.of(e.getValue()));
        }
        assertThat(actual).as("each served reply matches exactly its own branch").isEqualTo(want);
    }

    private static ServedReplyStates.State state(String id) {
        return ServedReplyStates.all().stream().filter(s -> s.id().equals(id)).findFirst()
                .orElseThrow(() -> new AssertionError("no state " + id));
    }

    @Test
    void noMatchAndFilterRemovedAllProofsDiscriminate() throws Exception {
        Map<String, String> ownReply = new LinkedHashMap<>();
        ownReply.put("trace_boundary_flow/entrypointNoMatch", "forward-noMatch");
        ownReply.put("trace_boundary_flow/methodFilterRemovedAll", "forward-filterRemovedAll");
        ownReply.put("trace_boundary_flow/tableNoMatch", "reverse-noMatch");
        ownReply.put("trace_boundary_flow/tableNoRows", "reverse-noRows");
        Map<String, String> otherReply = Map.of(
                "trace_boundary_flow/entrypointNoMatch", "forward-filterRemovedAll",
                "trace_boundary_flow/methodFilterRemovedAll", "forward-noMatch",
                "trace_boundary_flow/tableNoMatch", "reverse-noRows",
                "trace_boundary_flow/tableNoRows", "reverse-noMatch");
        for (var e : ownReply.entrySet()) {
            var proof = state(e.getKey()).proof();
            assertThat(proof.test(restored(e.getValue()))).as("%s holds on its own reply", e.getKey()).isTrue();
            assertThat(proof.test(restored(otherReply.get(e.getKey()))))
                    .as("%s is false on %s", e.getKey(), otherReply.get(e.getKey())).isFalse();
            for (String resolved : List.of("forward-resolved", "reverse-resolved")) {
                assertThat(proof.test(restored(resolved))).as("%s is false on %s", e.getKey(), resolved).isFalse();
            }
        }
    }

    /**
     * TQ-001/TQ-002: each BOUNDARY proof holds on exactly the served replies listed here, so a proof weakened to a
     * fact every reply carries (plant 7) fails. Only the page-1 proof is shared: the route pages with or without a
     * method filter.
     */
    @Test
    void boundaryProofsHoldExactlyWhereExpected() throws Exception {
        Map<String, Set<String>> expected = new TreeMap<>();
        expected.put("forwardPage1", Set.of("forward-resolved", "forward-resolvedNoMethod"));
        expected.put("forwardLastPage", Set.of("forward-lastPage"));
        expected.put("forwardClean", Set.of("forward-resolvedNoMethod"));
        expected.put("forwardNoPersistence", Set.of("forward-archive"));
        expected.put("forwardUnresolved", Set.of("forward-unresolved"));
        expected.put("reverseResolved", Set.of("reverse-resolved"));
        expected.put("entrypointNoMatch", Set.of("forward-noMatch"));
        expected.put("methodFilterRemovedAll", Set.of("forward-filterRemovedAll"));
        expected.put("tableNoMatch", Set.of("reverse-noMatch"));
        expected.put("tableNoRows", Set.of("reverse-noRows"));
        expected.put("forwardAuditPage1", Set.of("forward-auditPage1"));
        expected.put("forwardTestsOnlyPage", Set.of("forward-testsOnly"));
        Map<String, Set<String>> actual = new TreeMap<>();
        for (String name : expected.keySet()) {
            var proof = state(TOOL + "/" + name).proof();
            Set<String> holds = new TreeSet<>();
            for (var reply : served().entrySet()) {
                if (proof.test(reply.getValue().restored())) {
                    holds.add(reply.getKey());
                }
            }
            actual.put(name, holds);
        }
        assertThat(actual).as("the served replies each BOUNDARY proof holds on").isEqualTo(expected);
    }

    @Test
    void f1BindingsMoveExactly() {
        assertThat(state("trace_boundary_flow/nonEntrypoint").branch()).isEqualTo(3);
        assertThat(state("trace_boundary_flow/notFound").branch()).isEqualTo(3);
        assertThat(state("trace_boundary_flow/deferral").branch()).as("the deferral stays on 1").isEqualTo(1);
        ServedReplyStates.State delivery = state("read_cached_result/delivery-trace_boundary_flow");
        assertThat(delivery.branch()).isEqualTo(2);
        assertThat(delivery.origin()).isEqualTo(TOOL);
        assertThat(delivery.originBranch()).as("F1's delivered payload is a no-match").isEqualTo(3);
        assertThat(state("read_cached_result/delivery-trace_boundary_flow-forward").originBranch()).isEqualTo(0);
        assertThat(state("read_cached_result/delivery-trace_boundary_flow-reverse").originBranch()).isEqualTo(2);
    }

    // ---- required follows serving (D4) ----------------------------------------------------------------------

    /** Every restored object of each shape in the replies bound to branches 0, 2 and 3, found by producer path. */
    private static Map<String, List<JsonNode>> shapes() throws Exception {
        Map<String, List<JsonNode>> out = new TreeMap<>();
        Function<String, List<JsonNode>> bucket = k -> out.computeIfAbsent(k, x -> new ArrayList<>());
        Map<String, String> bound = new LinkedHashMap<>();
        for (String n : List.of("forward-resolved", "forward-resolvedNoMethod", "forward-archive",
                "forward-unresolved", "forward-lastPage", "forward-auditPage1")) {
            bound.put(n, "branch0");
        }
        bound.put("reverse-resolved", "branch2");
        for (String n : List.of("forward-filterRemovedAll", "forward-noMatch", "reverse-noRows", "reverse-noMatch",
                "forward-testsOnly")) {
            bound.put(n, "branch3");
        }
        JsonNode bounded = restored("bounded");
        bucket.apply("branch4").add(bounded);
        addIf(bucket.apply("truncation"), bounded.get("truncation"));
        bounded.path("diagnostics").forEach(bucket.apply("gatewayDiagnostic")::add);
        bounded.path("followUpHints").forEach(bucket.apply("followUpHint")::add);
        for (var e : bound.entrySet()) {
            JsonNode r = restored(e.getKey());
            bucket.apply(e.getValue()).add(r);
            for (JsonNode c : r.path("candidates")) {
                bucket.apply("candidate").add(c);
                addIf(bucket.apply("hop"), c.get("handler"));
            }
            for (String list : List.of("downstreamCalls", "tables", "tests")) {
                r.path(list).forEach(bucket.apply("hop")::add);
            }
            for (JsonNode row : r.path("statementReadersWriters")) {
                bucket.apply("statementRow").add(row);
                addIf(bucket.apply("hop"), row.get("statement"));
                addIf(bucket.apply("hop"), row.get("mapperType"));
            }
            for (JsonNode row : r.path("entityRepositoryMappers")) {
                bucket.apply("entityRow").add(row);
                addIf(bucket.apply("hop"), row.get("entity"));
                addIf(bucket.apply("hop"), row.get("repository"));
            }
            addIf(bucket.apply("continuation"), r.get("continuation"));
            addIf(bucket.apply("pageInfo"), r.get("pageInfo"));
            if (r.has("responseConfidence")) {
                bucket.apply("responseConfidence").add(r.get("responseConfidence"));
                addIf(bucket.apply("countsByBand"), r.get("responseConfidence").get("countsByBand"));
            }
            r.path("diagnostics").forEach(bucket.apply("diagnostic")::add);
        }
        return out;
    }

    private static void addIf(List<JsonNode> list, JsonNode node) {
        if (node != null) {
            list.add(node);
        }
    }

    private static JsonNode declaredShape(String shape) {
        return switch (shape) {
            case "branch0" -> branch(0);
            case "branch2" -> branch(2);
            case "branch3" -> branch(3);
            case "branch4" -> branch(4);
            case "truncation" -> branch(4).path("properties").path("truncation");
            case "gatewayDiagnostic" -> branch(4).path("properties").path("diagnostics").path("items");
            case "followUpHint" -> branch(4).path("properties").path("followUpHints").path("items");
            case "countsByBand" -> resolve(def("responseConfidence").path("properties").path("countsByBand"));
            default -> def(shape);
        };
    }

    @Test
    void requiredEqualsServedIntersection() throws Exception {
        Map<String, List<JsonNode>> shapes = shapes();
        Map<String, Set<String>> expected = new TreeMap<>();
        Map<String, Set<String>> declared = new TreeMap<>();
        for (String shape : ALWAYS_EMITTED.keySet()) {
            List<JsonNode> objects = shapes.getOrDefault(shape, List.of());
            assertThat(objects).as("the BOUNDARY fixture serves at least one %s", shape).isNotEmpty();
            Set<String> intersection = new TreeSet<>(names(objects.get(0)));
            objects.forEach(o -> intersection.retainAll(names(o)));
            intersection.retainAll(ALWAYS_EMITTED.get(shape));
            expected.put(shape, intersection);
            declared.put(shape, required(declaredShape(shape)));
        }
        assertThat(declared).as("required = served intersection of always-emitted keys, at every depth")
                .isEqualTo(expected);
    }

    // ---- the gateway's bounded wrapper (branch 4) -------------------------------------------------------------

    private static Set<String> components(Class<? extends Record> type) {
        return Arrays.stream(type.getRecordComponents()).map(RecordComponent::getName)
                .collect(Collectors.toCollection(TreeSet::new));
    }

    @Test
    void boundedBranchDeclaresTheWrapperRecords() throws Exception {
        JsonNode p = branch(4).path("properties");
        Map<String, Set<String>> declared = new TreeMap<>();
        declared.put("wrapper", names(p));
        declared.put("truncation", names(p.path("truncation").path("properties")));
        declared.put("diagnostic", names(p.path("diagnostics").path("items").path("properties")));
        declared.put("hint", names(p.path("followUpHints").path("items").path("properties")));
        Map<String, Set<String>> producer = new TreeMap<>();
        producer.put("wrapper", components(McpBoundedToolResponse.class));
        producer.put("truncation", components(McpTruncationMetadata.class));
        producer.put("diagnostic", components(McpGatewayDiagnostic.class));
        producer.put("hint", components(McpFollowUpHint.class));
        assertThat(declared).as("branch 4 declares exactly the wrapper records' components").isEqualTo(producer);

        JsonNode bounded = restored("bounded");
        List<String> mismatches = new ArrayList<>();
        boundedKeysEqualDeclared(bounded, branch(4), "", mismatches);
        assertThat(mismatches).as("the served wrapper carries every declared key, and nothing else").isEmpty();
        assertThat(bounded.path("truncation").path("maxResponseSize").asInt()).as("served under the cap")
                .isEqualTo(CAP);
        assertThat(state(TOOL + "/bounded").proof().test(bounded)).as("the guard's bounded proof").isTrue();
        assertThat(bounded.has("subject")).as("the wrapper claims no trace family").isFalse();
    }

    private static void boundedKeysEqualDeclared(JsonNode payload, JsonNode schemaNode, String path,
            List<String> out) {
        JsonNode s = resolve(schemaNode);
        if (payload.isArray()) {
            for (int i = 0; i < payload.size(); i++) {
                boundedKeysEqualDeclared(payload.get(i), s.path("items"), path + "/" + i, out);
            }
            return;
        }
        if (!payload.isObject() || path.matches(OPEN_BOUNDED)) {
            return;
        }
        Set<String> declared = names(s.path("properties"));
        if (!declared.equals(names(payload))) {
            out.add(path + ": declared " + declared + " but the gateway serves " + names(payload));
        }
        payload.fields().forEachRemaining(f -> boundedKeysEqualDeclared(f.getValue(),
                s.path("properties").path(f.getKey()), path + "/" + f.getKey(), out));
    }

    // ---- INVALID is served (the freshness inventory's emission witness) --------------------------------------

    /**
     * A trace on an index whose last rebuild covered nothing reads {@code freshnessState: INVALID} (the trace
     * context maps the impact freshness, and INVALID survives), on the no-rows branch, for both directions. This is
     * the emission witness {@code InvalidFreshnessConsumerInventoryTest} cites for the three trace enums.
     */
    @Test
    void invalidFreshnessIsServedOnTheNoRowsBranch() throws Exception {
        Path root = Files.createTempDirectory("served-reply-523-invalid");
        CoverageFixtures.copyFixture("whole-index-zero", root);
        RetrievalService service = RetrievalRuntimeFactory.withPlugins(List.of(
                CoverageFixtures.readingFrom("coverage-alpha", List.of("*.java"), "src/main/java"))).create(root);
        try {
            McpToolGateway gateway = McpServerMain.gatewayForTier(true, new McpRetrievalFacade(service), null);
            ServedReplyFixture.call(gateway, "manage_project_index",
                    Map.of("action", "reindex", "projectRoot", root.toString()));
            Map<String, List<Object>> actual = new TreeMap<>();
            for (Map<String, Object> request : List.<Map<String, Object>>of(Map.of("entrypoint", "/x"),
                    Map.of("tableName", "x"))) {
                JsonNode reply = ServedReplyFixture.call(gateway, TOOL, request).restored();
                actual.put(request.keySet().iterator().next(),
                        List.of(reply.path("freshnessState").asText(), matchingBranches(reply)));
            }
            assertThat(actual).as("INVALID served on branch 3 in both directions").isEqualTo(Map.of(
                    "entrypoint", List.of("INVALID", List.of(3)), "tableName", List.of("INVALID", List.of(3))));
        } finally {
            service.release();
        }
    }

    // ---- hoisted rows (D11) ---------------------------------------------------------------------------------

    @Test
    void forwardHoistLandsOnADeclaredArray() throws Exception {
        JsonNode raw = served().get("forward-resolved").wire();
        assertThat(raw.has("downstreamCallsDefaults")).as("the step hops share fields, so Rule 3 hoists them")
                .isTrue();
        assertThat(resolve(branch(0).path("properties").path("downstreamCalls")).path("type").asText())
                .as("branch 0 declares the hoisted array").isEqualTo("array");
        Set<String> reverseDefaults = new LinkedHashSet<>();
        served().get("reverse-resolved").wire().fieldNames().forEachRemaining(n -> {
            if (n.endsWith("Defaults")) {
                reverseDefaults.add(n);
            }
        });
        assertThat(reverseDefaults).as("recorded limit: the fixture's reverse rows never hoist").isEmpty();
    }

    // ---- real corpora (D8; gated, not part of clean verify) -------------------------------------------------

    @Test
    @EnabledIfSystemProperty(named = "served523.corpusReplies", matches = ".+")
    void corpusRepliesValidate() throws Exception {
        Path dir = Path.of(System.getProperty("served523.corpusReplies"));
        ObjectNode report = JSON.createObjectNode();
        ArrayNode failures = report.putArray("failures");
        int total = 0;
        int exactlyOne = 0;
        int toolErrors = 0;
        List<Path> files;
        try (Stream<Path> listing = Files.list(dir)) {
            files = listing.filter(p -> p.toString().endsWith(".jsonl")).sorted().toList();
        }
        assertThat(files).as("corpus reply files under %s", dir).isNotEmpty();
        for (Path file : files) {
            ObjectNode perCorpus = report.putObject(file.getFileName().toString());
            Map<String, Integer> byBranch = new TreeMap<>();
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                if (line.isBlank()) {
                    continue;
                }
                JsonNode record = JSON.readTree(line);
                if (record.path("isError").asBoolean()) {
                    // A tool error reply is not an outputSchema payload; it is counted, never validated.
                    toolErrors++;
                    continue;
                }
                List<Integer> matches = matchingBranches(OutputClosureReplyTest.restore(record.get("reply")));
                total++;
                if (matches.size() == 1) {
                    exactlyOne++;
                    byBranch.merge("branch" + matches.get(0), 1, Integer::sum);
                } else {
                    ObjectNode f = failures.addObject();
                    f.put("corpus", file.getFileName().toString());
                    f.set("request", record.get("request"));
                    f.put("matches", matches.toString());
                }
            }
            byBranch.forEach(perCorpus::put);
        }
        report.put("total", total);
        report.put("exactlyOne", exactlyOne);
        report.put("toolErrors", toolErrors);
        Files.writeString(dir.resolveSibling("corpus-validation.json"),
                JSON.writerWithDefaultPrettyPrinter().writeValueAsString(report), StandardCharsets.UTF_8);
        assertThat(exactlyOne).as("every corpus reply matches exactly one branch (%s)", failures).isEqualTo(total);
    }
}
