package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.mcp.schema.ServedSchemas;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Feature 398 US3 (FR-010, FR-010a, SC-003) — a declared {@code default} must be the value the
 * server actually applies when the key is omitted.
 *
 * <p><b>The observation is black-box and reads no literal.</b> For each property it serves the tool
 * twice — key omitted, then key set explicitly to the declared default — and compares the wire
 * responses. It never consults {@code RetrievalControls.defaults()} and never keeps a Java-side map
 * of expected values, because ROADMAP {@code #270}'s existing guard does exactly that and cannot
 * see a drift between the schema and the code.
 *
 * <p><b>Finding 4 is why that matters.</b> There is no single "the default" for these controls:
 * {@code graphExpand} is {@code false} in {@code RetrievalControls.defaults()}, {@code true} in the
 * schema, and {@code true} in {@code SearchArtifactsTool}'s parse — a divergence deliberate since
 * feature 314 and documented in {@code RetrievalControls:960-965}. A parity check written against
 * the record would red on a feature. {@code graphExpand} is kept here as a NEGATIVE CONTROL: it must
 * come out green.
 *
 * <p><b>Vacuity is handled by partition, not by hope (FR-010a).</b> If a property never reaches the
 * wire on this fixture, omit-and-explicit are trivially equal and the property would pass without
 * being tested. So each property must first produce a WITNESS — a schema-valid value yielding a
 * SUCCESS response that differs from the omitted call. Witnessed properties are gated; the rest are
 * published by name with a reason and counted as unmeasured, never as passing.
 */
class DeclaredDefaultParityTest {

    static final ServedSchemas SEAM = ServedSchemas.served();

    /**
     * P-DEFAULT-W, FROZEN from the T009 run in {@code evidence/default-witnesses.md}.
     *
     * <p>This exists because of a hole the fresh-Opus final review found in sabotage S1. The witness
     * partition is recomputed on every run, and {@code alternateValue} derives the witness from the
     * DECLARED default — so for a BOOLEAN, flipping the parse fallback makes the alternate call
     * serve the same value as the omitted call, the difference vanishes, and the property drops
     * silently out of the gated population instead of failing parity. Roughly ten of the twenty-four
     * witnessed rows are booleans, and only {@code graphExpand} was protected, by name.
     *
     * <p>Freezing membership closes it: a property that stops being witnessed reddens here, whatever
     * the reason. The population can only be changed deliberately, by editing this list.
     */
    static final java.util.Set<String> FROZEN_WITNESSED = java.util.Set.of(
            "assemble_related_context.includeRankExplanation",
            "assemble_related_context.includeSourceSnippets",
            "describe_artifact_structure.includeRelationships",
            "describe_artifact_structure.responseFormat",
            "explain_related.responseFormat",
            "find_unreferenced.limit",
            "find_unreferenced.productionOnly",
            "get_artifact.responseFormat",
            "get_cluster_info.responseFormat",
            "get_code_fragment.contextLines",
            "get_code_fragment.evidenceIndex",
            "get_tool_docs.section",
            "impact.responseFormat",
            "manage_project_index.verbose",
            "query_graph.direction",
            "search_artifacts.collapseMembers",
            "search_artifacts.graphExpand",
            // Feature 407: witnessed once the grouped projection exists ("file" serves files[]).
            "search_artifacts.groupBy",
            "search_artifacts.includeRankExplanation",
            "search_artifacts.memberSeed",
            "search_artifacts.responseFormat",
            // Feature 402: frozen once observed witnessed, so a schema default flipped to `true` cannot
            // silently drop the row from the gated population (the pre-impl gate's Important 4).
            "search_artifacts.subjectAnchor",
            "search_artifacts.subjectSeed",
            "search_source.maxContextLines",
            "trace_boundary_flow.responseFormat",
            "traverse.responseFormat");
    private static final ObjectMapper JSON = new ObjectMapper();



    /**
     * Lazy so these helpers work when another test class drives them — sabotage S4's standing form
     * calls into this guard, and a @BeforeAll here would never have run for it.
     */
    static SchemaConformanceFixture fixture() {
        try {
            return SchemaConformanceFixture.shared();
        } catch (Exception ex) {
            throw new IllegalStateException("shared conformance fixture unavailable", ex);
        }
    }

    static String artifactId() {
        try {
            return SchemaConformanceFixture.sharedArtifactId();
        } catch (Exception ex) {
            throw new IllegalStateException("shared conformance fixture unavailable", ex);
        }
    }

    /** T004a — the serving matrix, extended to every tool that declares a default. */
    static Optional<Map<String, Object>> baseRequest(String tool) {
        return switch (tool) {
            case "assemble_fix_context", "describe_artifact_structure", "get_artifact",
                 "get_code_fragment", "get_test_coverage", "impact" ->
                    Optional.of(Map.of("artifactId", artifactId()));
            case "assemble_related_context" -> Optional.of(Map.of("prompt", "how does Greeter work"));
            case "check_facts" -> Optional.of(Map.of("claims",
                    List.of(Map.of("predicate", "has-kind", "subject", artifactId(), "object", "java.class"))));
            // A base request must be MEANINGFUL, not merely minimal. search_artifacts declares no
            // required key, but a query-less call is degenerate: every control is inert on it, so the
            // whole tool would land in P-DEFAULT-U for a reason that is an artefact of the request
            // rather than a fact about the tool. (This is how graphExpand — SC-003's negative control
            // — first came out unwitnessed.)
            // The witness instability this comment describes was a RACE, not a ranking effect:
            // these guards share one gateway and JUnit runs their classes concurrently. Serving is
            // now serialized in SchemaConformanceFixture.invoke, so the nine-row query stays — a
            // one-row query would have made the observation deterministic by removing
            // `collapseMembers`'s witness, trading one blind spot for another. `includeRankExplanation` witnesses on
            // /data/0/rankExplanation, and with nine rows the row that lands at index 0 is decided
            // by ranking; under the full reactor — where feature 399 added a second heavy consumer
            // of this shared fixture — that row moved and the property silently left P-DEFAULT-W.
            // The FROZEN_WITNESSED assertion caught it, which is what it is for; the fix is to make
            // the observation deterministic rather than to relax the guard. NOTE: the base request
            // must not SET any property that is itself in P-DEFAULT — `maxResults: 1` was tried
            // first and broke `search_artifacts.maxResults`'s own omit-vs-explicit comparison,
            // because "omitted" then meant "1" rather than "absent".
            case "search_artifacts" -> Optional.of(Map.of("query", "Greeter"));
            case "query_graph" -> Optional.of(Map.of("from", artifactId()));
            case "trace_boundary_flow" -> Optional.of(Map.of("entrypoint", artifactId()));
            case "detect_smells", "get_cluster_info" -> Optional.of(Map.of());
            case "explain_related" -> Optional.of(Map.of("from", artifactId()));
            case "find_unreferenced" -> Optional.of(Map.of("mode", "no_test"));
            case "get_tool_docs" -> Optional.of(Map.of("toolName", "search_artifacts"));
            case "manage_project_index" -> Optional.of(Map.of("action", "inspect"));
            case "recommend_tests" -> Optional.of(Map.of("artifactIds", List.of(artifactId())));
            case "resolve_symbol" -> Optional.of(Map.of("name", "Greeter"));
            case "search_source" -> Optional.of(Map.of(
                    "query", "greet", "projectRoot", fixture().root().toString()));
            case "structural_search" -> Optional.of(Map.of("match", Map.of("kind", "java.class")));
            case "traverse" -> Optional.of(Map.of("fromArtifactId", artifactId()));
            case "validate_refactoring" -> Optional.of(Map.of(
                    "artifactId", artifactId(), "changeType", "rename"));
            // manage_snapshot writes a snapshot file and read_cached_result needs a live handle
            // minted by another call; both are recorded as unservable HERE rather than served in a
            // way that would make the comparison mean something different from every other row.
            case "manage_snapshot", "read_cached_result" -> Optional.empty();
            default -> Optional.empty();
        };
    }

    /** A schema-valid value DIFFERENT from the declared default, or empty when no rule applies. */
    static Optional<Object> alternateValue(String tool, String property, JsonNode declared) {
        JsonNode spec = SEAM.inputProperties(tool).get(property);
        JsonNode enumNode = spec == null ? null : spec.get("enum");
        if (enumNode != null && enumNode.isArray()) {
            for (JsonNode option : enumNode) {
                if (!option.equals(declared)) {
                    return Optional.of(JSON.convertValue(option, Object.class));
                }
            }
            return Optional.empty();
        }
        if (declared.isBoolean()) {
            return Optional.of(!declared.booleanValue());
        }
        if (declared.isInt() || declared.isLong()) {
            long value = declared.asLong();
            long alternate = value > 1 ? value - 1 : value + 1;
            JsonNode min = spec == null ? null : spec.get("minimum");
            JsonNode max = spec == null ? null : spec.get("maximum");
            if (min != null && alternate < min.asLong()) {
                alternate = min.asLong() + 1;
            }
            if (max != null && alternate > max.asLong()) {
                alternate = max.asLong() - 1;
            }
            return alternate == value ? Optional.empty() : Optional.of(alternate);
        }
        // Free-form strings, arrays and objects have no safe "different but valid" rule here.
        return Optional.empty();
    }

    /** The served wire tree, with contract-nondeterministic fields normalised away. */
    static Optional<JsonNode> serve(String tool, Map<String, Object> request) {
        Object page;
        try {
            page = fixture().invoke(tool, request);
        } catch (RuntimeException ex) {
            return Optional.empty();
        }
        if (page instanceof Map<?, ?> map && map.containsKey("error")) {
            return Optional.empty();
        }
        try {
            return Optional.of(normalise(JSON.readTree(ResponseJson.toJson(page))));
        } catch (Exception ex) {
            return Optional.empty();
        }
    }

    /** Blanks generation ids, cursors and timings — nondeterministic by contract, not by defect. */
    static JsonNode normalise(JsonNode node) {
        if (node instanceof ObjectNode object) {
            List<String> names = new ArrayList<>();
            object.fieldNames().forEachRemaining(names::add);
            for (String name : names) {
                String lower = name.toLowerCase(Locale.ROOT);
                if (lower.contains("generationid") || lower.endsWith("timems") || lower.endsWith("durationms")
                        || lower.endsWith("elapsedms") || lower.contains("cursor")
                        || lower.contains("elapsed") || lower.contains("timestamp")) {
                    object.put(name, "<normalised>");
                } else {
                    normalise(object.get(name));
                }
            }
        } else if (node != null && node.isArray()) {
            node.forEach(DeclaredDefaultParityTest::normalise);
        }
        return node;
    }

    private static Map<String, Object> plus(Map<String, Object> base, String key, Object value) {
        Map<String, Object> out = new LinkedHashMap<>(base);
        out.put(key, value);
        return out;
    }

    /** One P-DEFAULT row after the witness pass. */
    record Row(String tool, String property, boolean witnessed, String reason, boolean parity,
               String witnessField) {
        String id() {
            return tool + "." + property;
        }
    }

    /**
     * FR-010a requires a NAMED differing field, not merely two unequal trees. Returns the JSON
     * pointer of the first field where the two responses differ, or empty when they are equal.
     */
    static String firstDifferingField(JsonNode a, JsonNode b, String path) {
        if (a == null || b == null || !a.getNodeType().equals(b.getNodeType())) {
            return path;
        }
        if (a.isObject()) {
            java.util.LinkedHashSet<String> names = new java.util.LinkedHashSet<>();
            a.fieldNames().forEachRemaining(names::add);
            b.fieldNames().forEachRemaining(names::add);
            for (String name : names) {
                if (!a.has(name) || !b.has(name)) {
                    // A key present on one side and absent on the other is a SHAPE difference. It is
                    // marked so it can be told apart from a value difference: for a field this test
                    // normalises, a value difference is impossible (both sides carry the same
                    // constant), so an unmarked normalised name would mean the normaliser failed.
                    return path + "/" + name + "[absent]";
                }
                String deeper = firstDifferingField(a.get(name), b.get(name), path + "/" + name);
                if (!deeper.isEmpty()) {
                    return deeper;
                }
            }
            return "";
        }
        if (a.isArray()) {
            if (a.size() != b.size()) {
                return path + "[size]";
            }
            for (int i = 0; i < a.size(); i++) {
                String deeper = firstDifferingField(a.get(i), b.get(i), path + "/" + i);
                if (!deeper.isEmpty()) {
                    return deeper;
                }
            }
            return "";
        }
        return a.equals(b) ? "" : path;
    }

    static List<Row> partition() {
        return partition(SEAM);
    }

    /** The partition over an arbitrary served view, so sabotage S4 can plant one. */
    static List<Row> partition(ServedSchemas seam) {
        List<Row> rows = new ArrayList<>();
        for (String tool : seam.names()) {
            Optional<Map<String, Object>> base = baseRequest(tool);
            for (Map.Entry<String, JsonNode> e : seam.inputProperties(tool).entrySet()) {
                Optional<JsonNode> declared = seam.declaredDefault(tool, e.getKey());
                if (declared.isEmpty()) {
                    continue;
                }
                if (base.isEmpty()) {
                    rows.add(new Row(tool, e.getKey(), false, "tool not servable in this fixture", false, ""));
                    continue;
                }
                Optional<JsonNode> omitted = serve(tool, base.get());
                if (omitted.isEmpty()) {
                    rows.add(new Row(tool, e.getKey(), false, "base request did not serve", false, ""));
                    continue;
                }
                Optional<Object> alternate = alternateValue(tool, e.getKey(), declared.get());
                if (alternate.isEmpty()) {
                    rows.add(new Row(tool, e.getKey(), false,
                            "no schema-valid alternate value rule for this type", false, ""));
                    continue;
                }
                Optional<JsonNode> witness = serve(tool, plus(base.get(), e.getKey(), alternate.get()));
                if (witness.isEmpty()) {
                    rows.add(new Row(tool, e.getKey(), false,
                            "alternate value " + alternate.get() + " did not serve a success page",
                            false, ""));
                    continue;
                }
                String witnessField = firstDifferingField(omitted.get(), witness.get(), "");
                if (witnessField.isEmpty()) {
                    rows.add(new Row(tool, e.getKey(), false,
                            "inert on this fixture: " + alternate.get() + " changes nothing on the wire",
                            false, ""));
                    continue;
                }
                Optional<JsonNode> explicit = serve(tool,
                        plus(base.get(), e.getKey(), JSON.convertValue(declared.get(), Object.class)));
                boolean parity = explicit.isPresent() && explicit.get().equals(omitted.get());
                rows.add(new Row(tool, e.getKey(), true,
                        parity ? "" : "omitting differs from passing the declared default", parity,
                        witnessField));
            }
        }
        return rows;
    }

    // ---- FR-010a: the partition, published ------------------------------------------------------

    @Test
    void publishesTheWitnessPartition() {
        List<Row> rows = partition();
        List<Row> witnessed = rows.stream().filter(Row::witnessed).toList();

        StringBuilder report = new StringBuilder(
                "| property | witnessed | reason | witness field |\n|---|:--:|---|---|\n");
        rows.forEach(r -> report.append("| `%s` | %s | %s | %s |%n"
                .formatted(r.id(), r.witnessed() ? "W" : "U", r.reason(), r.witnessField())));
        System.out.println("=== FR-010a P-DEFAULT partition === total=" + rows.size()
                + " witnessed=" + witnessed.size() + " unwitnessed=" + (rows.size() - witnessed.size())
                + "\n" + report);

        // A transcribed literal, deliberately: it is a RATCHET, not a derived figure. The plan's
        // "no guard carries a transcribed count" applies to the FR-008 report, which is emitted; a
        // population that silently shrank would otherwise make every assertion below weaker.
        // Feature 402: 83 -> 84, the one declared default `search_artifacts.subjectAnchor` (witnessed on
        // the fixture through the diagnostics count, hence also frozen above).
        // Feature 407: 84 -> 85, search_artifacts.groupBy with declared default "none".
        // Feature 490: 85 -> 86, impact.includeImportOnly with declared default false (agrees with the record).
        // Feature 506: 86 -> 87, search_artifacts.docSink with declared default false (agrees with the record).
        // Feature 508: 87 -> 88, search_artifacts.bm25Tail with declared default false (agrees with the record).
        // Feature 531: 88 -> 89, impact.seedsFromDiff with declared default false (agrees with the record).
        // Feature 544: coverage delivery defaults to direct even with auto enabled globally.
        assertThat(rows).as("P-DEFAULT is the 90 declared defaults (ratchet)").hasSize(90);
        assertThat(witnessed)
                .as("FR-010a floor: an empty witnessed set makes FR-010 vacuous and S1 unrunnable")
                .isNotEmpty();
        assertThat(witnessed)
                .as("FR-010a: a witness must name the field it changed. A row admitted on whole-tree "
                        + "inequality alone could rest on an unrelated jitter.")
                .allSatisfy(r -> assertThat(r.witnessField()).isNotEmpty());
        // A witness naming a normalised field is legitimate ONLY as a shape change (the key is
        // present on one side and absent on the other) — search_artifacts.responseFormat is exactly
        // that: a markdown payload is a different object, not the same one with a different id.
        // A normalised name WITHOUT the [absent] marker would be a VALUE difference, which cannot
        // happen once both sides carry the same constant, and would mean the normaliser had failed.
        assertThat(witnessed)
                .as("a witness on a normalised field must be a shape difference, never a value one")
                .allSatisfy(r -> {
                    String field = r.witnessField().toLowerCase(Locale.ROOT);
                    boolean normalisedName = field.contains("generationid") || field.contains("cursor")
                            || field.contains("elapsed") || field.contains("timestamp");
                    if (normalisedName) {
                        assertThat(r.witnessField())
                                .as("%s witnesses on a normalised field", r.id())
                                .endsWith("[absent]");
                    }
                });
        assertThat(witnessed.stream().map(Row::id))
                .as("SC-003 negative control: graphExpand must be WITNESSED, or its greenness proves "
                        + "nothing about which default layer this test measures")
                .contains("search_artifacts.graphExpand");
        assertThat(witnessed.stream().map(Row::id).toList())
                .as("P-DEFAULT-W membership is FROZEN. A property that silently stops being "
                        + "witnessed leaves the gated population instead of failing it — which is "
                        + "exactly what a flipped boolean parse fallback does (see FROZEN_WITNESSED). "
                        + "Losing a row here is a defect, not a smaller measurement.")
                .containsAll(FROZEN_WITNESSED);
    }

    // ---- FR-010: parity over the witnessed population --------------------------------------------

    @Test
    void omittingAKeyMatchesPassingItsDeclaredDefault() {
        List<String> mismatches = partition().stream()
                .filter(Row::witnessed)
                .filter(r -> !r.parity())
                .map(Row::id)
                .toList();

        assertThat(mismatches)
                .as("FR-010: for a witnessed property, omitting the key must produce the same served "
                        + "response as passing the declared default. A mismatch means the schema "
                        + "advertises a default the server does not apply.")
                .isEmpty();
    }

    /** SC-003's negative control, asserted explicitly rather than left implicit in the sweep. */
    @Test
    void graphExpandIsGreenDespiteTheRecordDefaultSayingOtherwise() {
        Row row = partition().stream()
                .filter(r -> "search_artifacts.graphExpand".equals(r.id()))
                .findFirst()
                .orElseThrow();

        assertThat(row.witnessed()).isTrue();
        assertThat(row.parity())
                .as("RetrievalControls.defaults() says graphExpand=false while the schema and the "
                        + "parse both say true — deliberate since feature 314. This test observes "
                        + "the SERVED behaviour, so it must be green here; a red would mean it is "
                        + "measuring the record layer (Finding 4).")
                .isTrue();
    }
}
