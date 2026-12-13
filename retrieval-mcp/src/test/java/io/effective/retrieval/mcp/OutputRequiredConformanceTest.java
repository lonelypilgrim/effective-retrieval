package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.mcp.schema.ServedSchemas;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/**
 * Feature 398 US2 (FR-005, SC-002) — a served success page must satisfy the output branch it claims.
 *
 * <p>ROADMAP {@code #299}: the output schemas declare {@code required} keys that {@code ResponseJson}
 * Rule 1 unconditionally drops, and feature 312 established there is no JSON-Schema validator on the
 * dispatch path, so {@code required} is documentation no test reads.
 *
 * <p><b>The observation is the WIRE, not the payload map.</b> Rule 1 runs inside
 * {@link ResponseJson#toJson}, so a key that is present in the {@code Map} the gateway returns can
 * still be absent from what the client receives. The first draft of this guard compared the map and
 * found no violation anywhere — a false green produced by looking one layer too early.
 *
 * <p><b>The success page is identified NEGATIVELY</b> — by the absence of the MADD deferral envelope
 * and of an error envelope — never by the presence of {@code data}. {@code data} is itself
 * Rule-1-droppable and is one of the keys this guard must find missing, so a predicate keyed on it
 * would skip precisely the page the guard exists to red on.
 *
 * <p>Two pages are gated per tool. A row-bearing page and a zero-row page drop different keys, and a
 * guard that only ever saw one of them would understate the defect by two thirds.
 */
class OutputRequiredConformanceTest {

    static final ServedSchemas SEAM = ServedSchemas.served();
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

    /** A served page under test: which tool, which request, and a label for the report. */
    record PageCase(String tool, String label, Map<String, Object> request) {}

    static List<PageCase> pageCases() {
        List<PageCase> cases = new ArrayList<>();
        for (String tool : SEAM.pOutput()) {
            switch (tool) {
                case "search_artifacts" -> {
                    cases.add(new PageCase(tool, "rows", Map.of("query", "Greeter")));
                    cases.add(new PageCase(tool, "zero-row", Map.of("query", "zzzzNoSuchSymbolZzzz")));
                    // Feature 407: the groupBy=file projection is a second success shape of one tool.
                    cases.add(new PageCase(tool, "grouped", Map.of("query", "Greeter", "groupBy", "file")));
                }
                case "structural_search" -> {
                    cases.add(new PageCase(tool, "rows", Map.of("match", Map.of("kind", "java.class"))));
                    cases.add(new PageCase(tool, "zero-row",
                            Map.of("match", Map.of("kind", "java.nosuchkind"))));
                }
                case "traverse" -> {
                    cases.add(new PageCase(tool, "rows", Map.of("fromArtifactId", artifactId())));
                    // A zero-path page. The diff gate found traverse was the only P-OUTPUT tool
                    // gated on a row-bearing page alone, which is exactly where `data` survives.
                    cases.add(new PageCase(tool, "zero-path",
                            Map.of("fromArtifactId", artifactId(), "linkTypeFilter", List.of("no_such_link"))));
                }
                default -> throw new IllegalStateException(
                        "P-OUTPUT gained '" + tool + "' with no page case here; it would be silently "
                                + "unmeasured, so this throws rather than skipping.");
            }
        }
        return cases;
    }

    /** The keys a client actually receives — Rule 1 and Rule 3 applied. */
    static Set<String> wireKeys(Object page) {
        try {
            JsonNode node = JSON.readTree(ResponseJson.toJson(page));
            Set<String> keys = new TreeSet<>();
            node.fieldNames().forEachRemaining(keys::add);
            return keys;
        } catch (Exception ex) {
            throw new IllegalStateException("could not serialize the page", ex);
        }
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> serve(PageCase c) {
        Object page = fixture().invoke(c.tool(), c.request());
        Map<String, Object> map = (Map<String, Object>) page;
        // A malformed request yields an error envelope, which is NOT a success page. Comparing one
        // against a success branch's `required` reports every key missing and looks like a huge
        // finding; the first draft of this test did exactly that for structural_search because its
        // `match` was a string rather than a predicate object. Fail loudly instead of measuring it.
        assertThat(map)
                .as("%s/%s must serve a real page — got an error envelope: %s", c.tool(), c.label(), map)
                .doesNotContainKey("error");
        assertThat(map.containsKey("resultHandle") || map.containsKey("status"))
                .as("%s/%s must not be a MADD deferral; a fixture that only deferred would satisfy "
                        + "this guard vacuously (FR-005)", c.tool(), c.label())
                .isFalse();
        return map;
    }

    /** Declared-required keys the client does not receive. */
    static Set<String> missingOnTheWire(PageCase c) {
        return missingOnTheWire(c, SEAM);
    }

    static Set<String> missingOnTheWire(PageCase c, ServedSchemas seam) {
        Set<String> wire = wireKeys(serve(c));
        Set<String> missing = new TreeSet<>();
        for (String key : seam.successBranch(c.tool()).required()) {
            if (!wire.contains(key)) {
                missing.add(key);
            }
        }
        return missing;
    }

    /** The FR-005 comparison over an arbitrary served view, so sabotage S4 can plant one. */
    static Map<String, Set<String>> violations(ServedSchemas seam) {
        Map<String, Set<String>> violations = new LinkedHashMap<>();
        for (PageCase c : pageCases()) {
            Set<String> missing = missingOnTheWire(c, seam);
            if (!missing.isEmpty()) {
                violations.put(c.tool() + "/" + c.label(), missing);
            }
        }
        return violations;
    }

    @Test
    void everyServedSuccessPageSatisfiesItsDeclaredBranch() {
        Map<String, Set<String>> violations = new LinkedHashMap<>();
        for (PageCase c : pageCases()) {
            Set<String> missing = missingOnTheWire(c);
            if (!missing.isEmpty()) {
                violations.put(c.tool() + "/" + c.label(), missing);
            }
        }
        assertThat(violations)
                .as("a key in a branch's `required` list must reach the client on a page claiming "
                        + "that branch. Rule 1 drops empty collections unconditionally, so a "
                        + "droppable key cannot be `required` and honest at the same time "
                        + "(FR-005/FR-006).")
                .isEmpty();
    }

    /** The frozen HEAD-red sets for {@code evidence/output-required-head.md} (T007). */
    @Test
    void emitsTheHeadRedKeySets() {
        StringBuilder out = new StringBuilder(
                "| tool | page | branch `required` | ABSENT on the wire |\n|---|---|---|---|\n");
        for (PageCase c : pageCases()) {
            out.append("| `%s` | %s | %s | %s |%n".formatted(
                    c.tool(), c.label(), SEAM.successBranch(c.tool()).required(), missingOnTheWire(c)));
        }
        System.out.println("=== SC-002 HEAD-red key sets (WIRE) ===\n" + out);
        assertThat(pageCases()).isNotEmpty();
    }

    /** FR-008 — both populations, emitted by the seam, never transcribed. */
    @Test
    void emitsBothRequiredPopulations() {
        int topLevel = 0;
        int nested = 0;
        for (String tool : SEAM.names()) {
            topLevel += SEAM.topLevelRequiredCount(tool);
            nested += SEAM.nestedRequiredCount(tool);
        }
        System.out.println("=== FR-008 populations === tools=" + SEAM.names().size()
                + " topLevelRequired=" + topLevel + " nestedRequired=" + nested);
        assertThat(nested).isGreaterThan(topLevel);
    }

    @Test
    void pOutputIsTheToolsWhoseRowKeyIsSpelledData() {
        assertThat(SEAM.pOutput())
                .as("P-OUTPUT is NOT 'the row-carrying tools' — it is the tools whose row key is "
                        + "spelled `data`. impact, search_source, resolve_symbol and others carry "
                        + "rows under other names and are outside this population by construction.")
                .containsExactlyInAnyOrder("search_artifacts", "structural_search", "traverse");
    }

    /**
     * FR-008 residual: the same defect class OUTSIDE P-OUTPUT, measured and published rather than
     * left implied. The fresh-Opus final review found the feature had served six violating tools and
     * reported three; this emits the whole population so the remainder is a stated number.
     */
    @Test
    void emitsTheDroppableRequiredResidualOutsidePOutput() {
        StringBuilder rows = new StringBuilder("| tool | droppable required keys |\n|---|---|\n");
        int tools = 0;
        int keys = 0;
        for (String tool : SEAM.names()) {
            if (SEAM.pOutput().contains(tool)) {
                continue;
            }
            Set<String> droppable = new TreeSet<>();
            for (ServedSchemas.OutputBranch branch : SEAM.nonDeferralBranches(tool)) {
                for (String key : branch.required()) {
                    // Feature 399 (T004b): declaredTypes, NOT path("type").asText(""). The latter
                    // yields "" for a union node, so this emitter scored every ["string","null"]
                    // key as non-droppable and published 94 where the answer was 123 — and union
                    // types are the population MOST at risk, since Rule 1 drops null outright.
                    if (ServedSchemas.isRule1Droppable(
                            ServedSchemas.declaredTypes(branch.properties().get(key)))) {
                        droppable.add(key);
                    }
                }
            }
            if (!droppable.isEmpty()) {
                tools++;
                keys += droppable.size();
                rows.append("| `%s` | %s |%n".formatted(tool, droppable));
            }
        }
        System.out.println("=== FR-008 residual outside P-OUTPUT === tools=" + tools
                + " droppableRequiredKeys=" + keys + "\n" + rows);
        assertThat(tools)
                .as("the residual is non-empty and is published, not implied")
                .isPositive();
    }
}
