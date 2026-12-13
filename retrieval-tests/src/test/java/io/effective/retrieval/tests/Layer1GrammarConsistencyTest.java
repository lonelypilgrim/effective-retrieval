package io.effective.retrieval.tests;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.mcp.RegisteredToolRoster;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 176 (US5, FR-018..021): the frozen Layer-1 operation grammar fixture
 * ({@code contracts/layer1-op-map.json}, copied to test resources) must stay consistent with the
 * committed grammar note and the registered MCP surface, so feature 184 can compile a parser against
 * a routing target that is provably complete. Asserts: exactly 8 operations; ≤20 keys; the backtick
 * delimiter + bare-atom rule are pinned in the note; every tool's mapped keys are a subset of the frozen ≤20-key
 * vocabulary; and (feature 441, SURF-01) the fixture's tools and {@link #UNMAPPED} partition the REGISTERED
 * full-tier roster, so a newly registered tool must be either mapped or excluded by name with a reason.
 */
class Layer1GrammarConsistencyTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    /**
     * Feature 441 (FR-003): registered tools the frozen grammar deliberately does not map, each with its reason.
     * The fixture is FROZEN (FR-026), so mapping any of these is a separate grammar decision, not a silent edit.
     */
    static final Map<String, String> UNMAPPED = Map.of(
            "get_tool_docs", "always-present meta tool: serves tool documentation, not a retrieval operation",
            "read_cached_result", "always-present meta tool: reads a cached result page, not a retrieval operation",
            "check_facts", "registered after the grammar froze (feature 321); mapping it is a grammar decision",
            "resolve_symbol", "registered after the grammar froze; mapping it is a grammar decision",
            "query_graph", "registered after the grammar froze; mapping it is a grammar decision",
            "assemble_review_context", "registered after the grammar froze (feature 212); mapping it is a grammar decision");

    private static final Set<String> EXPECTED_OPS = new TreeSet<>(Set.of(
            "find", "related", "change-packet", "trace", "validate", "tests-for", "risk", "explain"));

    @Test
    void fixtureEnumeratesExactlyEightOpsAndAtMostTwentyKeys() throws Exception {
        JsonNode fixture = loadFixture();

        Set<String> ops = new TreeSet<>();
        fixture.path("operations").forEach(n -> ops.add(n.asText()));
        assertThat(ops).isEqualTo(EXPECTED_OPS);

        Set<String> keys = new HashSet<>();
        fixture.path("keys").forEach(n -> keys.add(n.asText()));
        assertThat(keys).hasSize(20);
        assertThat(fixture.path("delimiter").asText()).isEqualTo("backtick");
        assertThat(fixture.path("targetSyntax").asText()).isEqualTo("bare-atom");
    }

    @Test
    void everyToolMapsToAFrozenOpUsingOnlyFrozenKeys() throws Exception {
        JsonNode fixture = loadFixture();
        Set<String> frozenKeys = new HashSet<>();
        fixture.path("keys").forEach(n -> frozenKeys.add(n.asText()));

        JsonNode tools = fixture.path("tools");
        List<String> offenders = new ArrayList<>();
        tools.fieldNames().forEachRemaining(tool -> {
            JsonNode entry = tools.path(tool);
            if (!EXPECTED_OPS.contains(entry.path("op").asText())) {
                offenders.add(tool + " has non-frozen op " + entry.path("op").asText());
            }
            entry.path("keys").forEach(k -> {
                if (!frozenKeys.contains(k.asText())) {
                    offenders.add(tool + " uses non-frozen key " + k.asText());
                }
            });
        });
        assertThat(offenders).isEmpty();
    }

    @Test
    void fixtureToolsAndNamedExclusionsPartitionTheRegisteredRoster() throws Exception {
        Set<String> fixtureTools = fixtureTools();

        assertThat(partitionOffences(fixtureTools, UNMAPPED, RegisteredToolRoster.full()))
                .as("every registered tool must be mapped by the fixture or excluded by name, never both")
                .isEmpty();
        assertThat(fixtureTools).hasSize(24); // 191: + find_unreferenced; 193: + explain_stack_trace;
        // 236: + detect_smells; 267: one tool retired; 272: + structural_search
        // (coverage entries only; the 8-op grammar itself is FROZEN — FR-026).
    }

    @Test
    void thePartitionNamesAnUnmappedToolADroppedExclusionAndAStaleOne() throws Exception {
        Set<String> mapped = fixtureTools();
        Set<String> registered = RegisteredToolRoster.full();

        Set<String> planted = new TreeSet<>(registered);
        planted.add("planted_tool");
        assertThat(planted).as("sabotage applied").hasSize(registered.size() + 1);
        assertThat(partitionOffences(mapped, UNMAPPED, planted))
                .containsExactly("registered but neither mapped nor excluded: planted_tool");

        Map<String, String> dropped = new java.util.HashMap<>(UNMAPPED);
        dropped.remove("check_facts");
        assertThat(dropped).as("sabotage applied").doesNotContainKey("check_facts");
        assertThat(partitionOffences(mapped, dropped, registered))
                .containsExactly("registered but neither mapped nor excluded: check_facts");

        Map<String, String> stale = new java.util.HashMap<>(UNMAPPED);
        stale.put("retired_tool", "no longer registered");
        stale.put("search_artifacts", "also mapped");
        assertThat(partitionOffences(mapped, stale, registered))
                .containsExactlyInAnyOrder("excluded but not registered: retired_tool",
                        "excluded and mapped: search_artifacts");

        Map<String, String> unexplained = new java.util.HashMap<>(UNMAPPED);
        unexplained.put("check_facts", " ");
        assertThat(unexplained.get("check_facts")).as("sabotage applied").isBlank();
        assertThat(partitionOffences(mapped, unexplained, registered))
                .containsExactly("excluded without a reason: check_facts");

        Set<String> mappedStale = new TreeSet<>(mapped);
        mappedStale.add("retired_tool");
        assertThat(partitionOffences(mappedStale, UNMAPPED, registered))
                .containsExactly("mapped but not registered: retired_tool");
    }

    @Test
    void grammarNoteStatesBacktickDelimiterAndBareAtomRule() throws Exception {
        String note = Files.readString(grammarNotePath());
        assertThat(note).contains("FROZEN");
        assertThat(note).contains("backtick");
        assertThat(note).contains("bare atom");
        // FR-018: every operation must have at least one WORKED EXAMPLE in the frozen `(op …)`
        // S-expression form — not merely a bare mention of the op name (which is near-tautological
        // since e.g. "trace"/"find" appear throughout the prose). Require the literal `(op ` token.
        for (String op : EXPECTED_OPS) {
            assertThat(note)
                    .as("note must contain a worked `(" + op + " …)` example for op " + op)
                    .contains("(" + op + " ");
        }
    }

    /**
     * Feature 441 (FR-003): the named ways {@code mapped} and {@code unmapped} fail to partition {@code registered}.
     * Empty means every registered tool is mapped or excluded, none is both, and neither side names a tool that
     * is not registered.
     */
    static List<String> partitionOffences(Set<String> mapped, Map<String, String> unmapped, Set<String> registered) {
        List<String> offences = new ArrayList<>();
        for (String tool : new TreeSet<>(registered)) {
            if (!mapped.contains(tool) && !unmapped.containsKey(tool)) {
                offences.add("registered but neither mapped nor excluded: " + tool);
            }
        }
        for (String tool : new TreeSet<>(unmapped.keySet())) {
            if (mapped.contains(tool)) {
                offences.add("excluded and mapped: " + tool);
            }
            if (!registered.contains(tool)) {
                offences.add("excluded but not registered: " + tool);
            }
            String reason = unmapped.get(tool);
            if (reason == null || reason.isBlank()) {
                offences.add("excluded without a reason: " + tool);
            }
        }
        for (String tool : new TreeSet<>(mapped)) {
            if (!registered.contains(tool)) {
                offences.add("mapped but not registered: " + tool);
            }
        }
        return offences;
    }

    private static Set<String> fixtureTools() throws Exception {
        Set<String> tools = new TreeSet<>();
        loadFixture().path("tools").fieldNames().forEachRemaining(tools::add);
        return tools;
    }

    private static JsonNode loadFixture() throws Exception {
        return JSON.readTree(Layer1GrammarConsistencyTest.class.getResourceAsStream("/layer1-op-map.json"));
    }

    private static Path grammarNotePath() {
        Path current = Path.of("").toAbsolutePath();
        while (current != null && !Files.exists(current.resolve("retrieval-core-api/pom.xml"))) {
            current = current.getParent();
        }
        return current.resolve("tests/fixtures/public-inputs/contracts/2026-06-09-layer1-operation-grammar.md");
    }
}
