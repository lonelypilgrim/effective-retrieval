package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.mcp.schema.ServedSchemas;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 398 (T007a, SC-002) — the FR-006 fix must be to the CLAIM, never to the behaviour.
 *
 * <p>After the droppable keys leave {@code required}, {@link OutputRequiredConformanceTest} only
 * checks {@code required ⊆ wire}. Populating those keys on the wire — emitting an empty
 * {@code data: []} instead of omitting it — would satisfy that check just as well, and would break
 * `#280`, `#387` and `#394`, all of which rest on Rule 1 dropping empties.
 *
 * <p>So the frozen HEAD-red keys are asserted to remain <b>absent</b>. This is the half of SC-002
 * that has to survive as a standing regression guard rather than a one-off demonstration.
 *
 * <p>The set is frozen from {@code evidence/output-required-head.md}, captured before any schema was
 * edited. It is a literal here on purpose: deriving it from the schema after the fix would make the
 * test agree with whatever the schema says, which is the opposite of a regression guard.
 */
class Rule1StillDropsTest {

    /** Frozen at HEAD, T007. tool -> page label -> keys Rule 1 removed. */
    private static final List<Frozen> FROZEN = List.of(
            new Frozen("search_artifacts", "rows", Set.of("followupHandles")),
            new Frozen("search_artifacts", "zero-row",
                    Set.of("data", "followupHandles", "responseConfidence")),
            new Frozen("structural_search", "rows", Set.of("diagnostics")),
            new Frozen("structural_search", "zero-row",
                    Set.of("data", "diagnostics", "responseConfidence")),
            new Frozen("traverse", "rows", Set.of("followupHandles")),
            // Added after the diff gate: traverse was the only P-OUTPUT tool frozen on a row-bearing
            // page alone, which is exactly where `data` survives. Its zero-path page omits it.
            new Frozen("traverse", "zero-path", Set.of("data", "followupHandles")));

    private record Frozen(String tool, String label, Set<String> absentKeys) {}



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

    private static Map<String, Object> request(String tool, String label) {
        boolean zero = "zero-row".equals(label) || "zero-path".equals(label);
        return switch (tool) {
            case "search_artifacts" -> Map.of("query", zero ? "zzzzNoSuchSymbolZzzz" : "Greeter");
            case "structural_search" -> Map.of("match",
                    Map.of("kind", zero ? "java.nosuchkind" : "java.class"));
            case "traverse" -> zero
                    ? Map.of("fromArtifactId", artifactId(), "linkTypeFilter", List.of("no_such_link"))
                    : Map.of("fromArtifactId", artifactId());
            default -> throw new IllegalStateException("no frozen request for " + tool);
        };
    }

    @Test
    void theFrozenKeysAreStillDroppedFromTheWire() {
        for (Frozen f : FROZEN) {
            Object page = fixture().invoke(f.tool(), request(f.tool(), f.label()));
            Set<String> wire = OutputRequiredConformanceTest.wireKeys(page);
            assertThat(wire)
                    .as("Rule 1 must still omit %s on %s/%s. If these keys reappear, the FR-006 fix "
                            + "was made to the BEHAVIOUR rather than to the schema's claim, and "
                            + "#280 / #387 / #394 all rest on Rule 1 dropping empties.",
                            f.absentKeys(), f.tool(), f.label())
                    .doesNotContainAnyElementsOf(f.absentKeys());
        }
    }

    @Test
    void theFrozenKeysAreNoLongerClaimedAsRequired() {
        ServedSchemas seam = ServedSchemas.served();
        for (Frozen f : FROZEN) {
            assertThat(seam.successBranch(f.tool()).required())
                    .as("after FR-006, %s must not claim %s as required on its success branch",
                            f.tool(), f.absentKeys())
                    .doesNotContainAnyElementsOf(f.absentKeys());
        }
    }
}
