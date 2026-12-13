package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.api.model.SearchPageDefault;
import io.effective.retrieval.mcp.schema.ServedSchemas;
import io.effective.retrieval.mcp.tools.ToolDocsService;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 312 US1 (FR-001..FR-006a, FR-010, FR-018a) — the retrieval controls that
 * {@code search_artifacts} accepted and never advertised are declared, with their OWN defaults, and
 * without a single keyword that narrows what a validating client may send.
 *
 * <p>Feature 312 declared nine; feature 364 adds {@code appendixWindow} as the tenth. The prose no
 * longer names a count, because a count in a comment goes stale silently while the map below cannot.
 *
 * <p>Asserted against the SERVED documentation ({@code ToolDocsService.docs}), not against the
 * resource file, so the test measures what an agent actually reads.
 */
class SearchControlsDeclarationTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String TOOL = "search_artifacts";

    /** Each control, with the exact type it must be declared as (312 spec US1 table, + 364). */
    private static final Map<String, String> EXPECTED_TYPES = Map.ofEntries(
            Map.entry("graphExpand", "boolean"),
            Map.entry("implExpand", "boolean"),
            Map.entry("subjectSeed", "boolean"),
            Map.entry("memberSeed", "boolean"),
            // Feature 402 (ROADMAP #323): subject-anchor promotion, boolean, default false at every layer.
            Map.entry("subjectAnchor", "boolean"),
            // Feature 506 (gap G7): the opt-in doc sink, boolean, default false at every layer.
            Map.entry("docSink", "boolean"),
            // Feature 508 (gap G3): the opt-in BM25 tail, boolean, default false at every layer.
            Map.entry("bm25Tail", "boolean"),
            Map.entry("recallFloor", "boolean"),
            Map.entry("roleDemote", "boolean"),
            Map.entry("appendixPlacement", "string"),
            Map.entry("tieBreak", "string"),
            // Feature 364 (ROADMAP #90): the third registry-backed posture name. `string`, NOT an
            // enum — an enum would reject a typo at the transport, where the contract says it
            // resolves to `reserved` and the response names the window that actually ran.
            Map.entry("appendixWindow", "string"),
            Map.entry("maxDepth", "integer"),
            // Feature 407: an output projection. Unlike the three posture names above it IS a closed
            // enum, because an unknown value is REJECTED (R2), so the transport may validate it.
            Map.entry("groupBy", "string"));

    /**
     * The six booleans and their REAL defaults — not all the same, which is the point.
     *
     * <p>Feature 398 KEPT this map rather than replacing it with the parity observation. Only one of
     * these six is in P-DEFAULT-W (witnessed on a served page); for the rest, deleting their only
     * oracle in the name of de-duplication would have removed coverage instead of removing a
     * duplicate. See {@code evidence/default-witnesses.md}.
     */
    private static final Map<String, Boolean> EXPECTED_BOOLEAN_DEFAULTS = Map.of(
            "graphExpand", true,
            "implExpand", false,
            // Feature 319 (ROADMAP #85): subjectSeed joins the default-ON members. `memberSeed` stays
            // OFF and is the reason this map is worth reading — the two controls are adjacent, one
            // extends the other, and only one of them flipped.
            "subjectSeed", true,
            "memberSeed", false,
            // Feature 483 Stage 2 (482 FR-008): subjectAnchor joins the default-ON members.
            "subjectAnchor", true,
            // Feature 506: the doc sink is opt-in.
            "docSink", false,
            // Feature 508: the BM25 tail is opt-in.
            "bm25Tail", false,
            "recallFloor", false,
            "roleDemote", true);

    /**
     * Nullable registry-backed names: genuinely unset, so they must carry NO `default` at all.
     *
     * <p>Feature 398 (FR-012): DERIVED from {@link ServedSchemas#EXEMPT_FROM_DEFAULT} rather than
     * re-listed here. The set had been written out in two places, so adding a fourth exempt name
     * required remembering both — and {@code UnsetContractTest} now owns the oracle that pins what
     * the set must equal.
     */
    private static final List<String> UNSET_BY_DEFAULT =
            List.copyOf(ServedSchemas.EXEMPT_FROM_DEFAULT);

    private static JsonNode properties() {
        return JSON.valueToTree(ToolDocsService.docs(TOOL, "params")).path("properties");
    }

    // ---- T011 -----------------------------------------------------------------------------------

    @Test
    void declaresEveryRetrievalControl() {
        JsonNode props = properties();
        EXPECTED_TYPES.forEach((name, type) -> {
            assertThat(props.has(name))
                    .as("search_artifacts accepts '%s' and must advertise it (FR-001)", name)
                    .isTrue();
            assertThat(props.path(name).path("type").asText())
                    .as("declared type for '%s' (FR-002)", name)
                    .isEqualTo(type);
        });
    }

    @Test
    void theSubjectAnchorDescriptionSaysBelowTheLeadingRow() throws Exception {
        // Feature 481 (FR-006, SC-007): the served description, the schema resource and both tool-docs
        // parity resources describe the insertion point the build serves, and none keeps the old wording.
        String served = properties().path("subjectAnchor").path("description").asText();
        assertThat(served).contains("directly below the leading row of the lexical block");
        assertThat(served).doesNotContain("head of the lexical block");
        for (String resource : List.of("/mcp/tools/search_artifacts.schema.json",
                "/toolDocsParity/search_artifacts.params.json", "/toolDocsParity/search_artifacts.all.json")) {
            try (java.io.InputStream in = SearchControlsDeclarationTest.class.getResourceAsStream(resource)) {
                assertThat(in).as(resource).isNotNull();
                String text = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
                assertThat(text).as(resource).contains("directly below the leading row of the lexical block");
                assertThat(text).as(resource).doesNotContain("head of the lexical block");
            }
        }
    }

    // ---- T012 -----------------------------------------------------------------------------------

    @Test
    void declaresEachParametersOwnRealDefault() {
        JsonNode props = properties();
        EXPECTED_BOOLEAN_DEFAULTS.forEach((name, expected) -> {
            JsonNode declared = props.path(name).path("default");
            assertThat(declared.isBoolean())
                    .as("'%s' must declare a boolean default (FR-003)", name)
                    .isTrue();
            assertThat(declared.booleanValue())
                    .as("'%s' default must equal its real omission behaviour — this family has exactly "
                            + "FOUR default-ON members (roleDemote since 296, graphExpand since 314 / "
                            + "ROADMAP #105, subjectSeed since 319 / ROADMAP #85, subjectAnchor since 483 / "
                            + "ROADMAP #323) and the rest are OFF, "
                            + "so a uniform default would be a false advertised contract (FR-003)", name)
                    .isEqualTo(expected);
        });
    }

    @Test
    void declaresNoDefaultForTheGenuinelyUnsetNames() {
        JsonNode props = properties();
        for (String name : UNSET_BY_DEFAULT) {
            assertThat(props.path(name).has("default"))
                    .as("'%s' is unset by default and its effective rule is chosen at request time only "
                            + "when expansion is on; declaring a concrete default would state something "
                            + "false about every request that leaves expansion off (FR-003)", name)
                    .isFalse();
        }
    }

    // ---- T013 -----------------------------------------------------------------------------------

    @Test
    void namesShippedValuesWithoutClosingTheSet() {
        JsonNode props = properties();
        assertThat(props.path("appendixPlacement").path("description").asText())
                .as("FR-004: name the shipped placement strategies in prose")
                .contains("reserved-budget")
                .contains("trailing");
        assertThat(props.path("tieBreak").path("description").asText())
                .as("FR-004: name the shipped tie-break rules in prose")
                .contains("subject-coupling")
                .contains("alphabetical");
    }

    @Test
    void groupByDeclaresTheFlatDefaultAndExactlyTwoValues() {
        // Feature 407 (FR-001): the declared default is the flat page every existing caller gets, and
        // the enum is the whole vocabulary GroupBy.parse accepts — a third value here would advertise
        // a request the server rejects.
        JsonNode groupBy = properties().path("groupBy");
        assertThat(groupBy.path("default").textValue()).isEqualTo("none");
        List<String> values = new java.util.ArrayList<>();
        groupBy.path("enum").forEach(v -> values.add(v.textValue()));
        assertThat(values).containsExactly("none", "file");
        for (String value : values) {
            assertThat(io.effective.retrieval.core.api.model.GroupBy.parse(value).wire()).isEqualTo(value);
        }
    }

    @Test
    void theRegistryBackedNamesCarryNoNarrowingKeyword() {
        JsonNode props = properties();
        for (String name : UNSET_BY_DEFAULT) {
            assertThat(narrowingKeywords(props.path(name)))
                    .as("'%s' resolves an unrecognised name to the default and SUCCEEDS (310 FR-018 / "
                            + "311 FR-011); any value constraint would let a validating client reject a "
                            + "request the server accepts (FR-004/FR-010)", name)
                    .isEmpty();
        }
    }

    @Test
    void theNoNarrowingCheckCanActuallyFail() {
        // FR-017 / TQ-006 — run the SAME predicate the live assertion uses over the SAME served
        // declaration, mutated. Asserting `has("enum")` on a hand-built node would prove Jackson works,
        // not that this check fires; the diff gate caught exactly that in the sibling test.
        ObjectNode served = ((ObjectNode) properties().path("tieBreak")).deepCopy();
        assertThat(narrowingKeywords(served)).as("precondition: the served declaration is clean").isEmpty();
        served.set("enum", JSON.createArrayNode().add("subject-coupling").add("alphabetical"));
        assertThat(narrowingKeywords(served))
                .as("a restored enum must be flagged by the live predicate")
                .containsExactly("enum");
    }

    /** Shared by the live assertions and their breakage proofs so the two cannot diverge. */
    private static List<String> narrowingKeywords(JsonNode declaration) {
        return List.of("enum", "const", "minLength", "maxLength", "pattern", "minimum", "maximum")
                .stream()
                .filter(declaration::has)
                .toList();
    }

    // ---- T014 -----------------------------------------------------------------------------------

    @Test
    void noNewlyDeclaredParameterIsRequired() {
        JsonNode schema = JSON.valueToTree(ToolDocsService.docs(TOOL, "params"));
        List<String> required = requiredNames(schema);
        assertThat(required)
                .as("omitting any newly declared control must stay valid for a strictly-validating "
                        + "client (FR-006a/SC-008)")
                .doesNotContainAnyElementsOf(EXPECTED_TYPES.keySet());
    }

    @Test
    void theNotRequiredCheckCanActuallyFail() {
        // FR-017 / TQ-006. An earlier version built a fabricated Jackson node, which proves Jackson
        // works rather than that this check fires. Mutate the ACTUALLY SERVED schema instead, and run
        // it through the SAME extractor the live assertion calls.
        ObjectNode served = ((ObjectNode) JSON.valueToTree(ToolDocsService.docs(TOOL, "params")))
                .deepCopy();
        assertThat(requiredNames(served))
                .as("precondition: nothing is required on search_artifacts today")
                .doesNotContainAnyElementsOf(EXPECTED_TYPES.keySet());

        served.set("required", JSON.createArrayNode().add("query").add("graphExpand"));
        List<String> required = requiredNames(served);
        assertThat(required)
                .as("the extractor must SEE a required entry when one exists in the served schema")
                .contains("graphExpand");
        assertThat(required.stream().anyMatch(EXPECTED_TYPES::containsKey))
                .as("and the live assertion's predicate must reject that mutated schema")
                .isTrue();
    }

    private static List<String> requiredNames(JsonNode schema) {
        JsonNode required = schema.path("required");
        if (!required.isArray()) {
            return List.of();
        }
        return java.util.stream.StreamSupport.stream(required.spliterator(), false)
                .map(JsonNode::asText)
                .toList();
    }

    // ---- T015 -----------------------------------------------------------------------------------

    @Test
    void roleDemoteDescriptionDisclosesTheInvertedCliFlag() {
        String description = properties().path("roleDemote").path("description").asText();
        assertThat(description)
                .as("roleDemote is an MCP boolean defaulting true and a NEGATED CLI flag; read side by "
                        + "side without explanation the two surfaces look contradictory (FR-006/US1 AS2)")
                .contains("--no-role-demote");
    }

    // ---- every declaration says what it does ----------------------------------------------------

    @Test
    void everyNewlyDeclaredControlCarriesANonEmptyDescription() {
        JsonNode props = properties();
        EXPECTED_TYPES.keySet().forEach(name ->
                assertThat(props.path(name).path("description").asText())
                        .as("'%s' must state what the control does (FR-002)", name)
                        .isNotBlank()
                        .hasSizeGreaterThan(40));
    }

    // ---- Feature 389: maxResults declares its served default and the continuation path ----------

    @Test
    void maxResultsDeclaresAnIntegerDefaultAndTheContinuationPath() {
        JsonNode maxResults = properties().path("maxResults");
        assertThat(maxResults.path("default").isInt())
                .as("maxResults must declare its served default (389 FR-001); an advertised knob with no "
                        + "value is the #125 defect, and the served page pin in SearchPageDefaultServedTest "
                        + "is what proves the number is TRUE")
                .isTrue();
        int declared = maxResults.path("default").asInt();
        assertThat(declared).isGreaterThanOrEqualTo(1);
        assertThat(maxResults.path("description").asText())
                .as("the description names the SAME number as the default key, the non-appendix cap, the "
                        + "appendix allowance and the continuation path (389 FR-003) — a prose default that "
                        + "disagrees with the key is the #125 failure mode for the prose half")
                .contains("default " + declared)
                .contains("non-appendix")
                .contains("pageInfo.hasMore")
                .contains("pageInfo.cursor")
                .contains("appendix");
    }

    @Test
    void maxResultsDeclaredDefaultEqualsTheConstant() {
        // The compile-time link between the declaration and the two served fallbacks (C1); the
        // observed link (declared == served page) is SearchPageDefaultServedTest.
        assertThat(properties().path("maxResults").path("default").asInt()).isEqualTo(SearchPageDefault.ROWS);
    }

    @Test
    void theSlimToolListingKeepsTheDeclaredDefaultWhileStrippingTheDescription() {
        // Feature 177's projection strips `description` strings and nothing else, so the number an
        // agent needs reaches tools/list without opening get_tool_docs (389 US1 AS1). Pinned through
        // the projection function itself, not through a re-implementation of it.
        JsonNode slim = JSON.valueToTree(McpServerMain.stripSchemaDescriptions(ToolDocsService.docs(TOOL, "params")))
                .path("properties").path("maxResults");
        assertThat(slim.path("default").isInt()).isTrue();
        assertThat(slim.path("default").asInt()).isEqualTo(properties().path("maxResults").path("default").asInt());
        assertThat(slim.has("description")).isFalse();
    }
}
