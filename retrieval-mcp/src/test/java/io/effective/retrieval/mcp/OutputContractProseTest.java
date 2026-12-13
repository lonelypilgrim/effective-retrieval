package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.mcp.schema.ServedSchemas;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;

/**
 * Feature 398 (T012a, FR-006, sabotage S7) — the contract SENTENCE is served, not just implied.
 *
 * <p>FR-006 removes Rule-1-droppable keys from a branch's {@code required} list and requires the
 * branch to say, once and in prose the client reads, that {@code absent ≡ null ≡ empty} for them.
 * Without this test that sentence can be dropped with every other guard in the feature still green —
 * which is the exact failure mode ("the schema claims something no test reads") that this whole
 * feature exists to close.
 */
class OutputContractProseTest {

    private static final ServedSchemas SEAM = ServedSchemas.served();

    /** The served description of a tool's success branch, lower-cased. */
    private static String successBranchProse(String tool) {
        return SEAM.successBranch(tool).node().path("description").asText("").toLowerCase(Locale.ROOT);
    }

    /**
     * The sentence must name keys the tool ACTUALLY DECLARES. The first version of it was the same
     * boilerplate pasted onto all three branches, so it promised `followupHandles` on
     * {@code structural_search} and `responseConfidence` on {@code traverse} — neither of which
     * those tools have. A prose contract that names fictional keys is worse than none, and a test
     * that greps for two words cannot tell.
     */
    @Test
    void theNamedKeysAreOnesTheToolReallyDeclares() {
        List<String> undeclared = new ArrayList<>();
        for (String tool : SEAM.pOutput()) {
            String prose = SEAM.successBranch(tool).node().path("description").asText("");
            String clause = prose.contains("for ") && prose.contains(" an absent key")
                    ? prose.substring(prose.indexOf("for ") + 4, prose.indexOf(" an absent key"))
                    : "";
            for (String key : clause.split(",| and ")) {
                String name = key.trim();
                if (!name.isEmpty() && !SEAM.successBranch(tool).properties().containsKey(name)) {
                    undeclared.add(tool + " names '" + name + "', which it does not declare");
                }
            }
            assertThat(clause).as("%s's contract sentence must name the keys it covers", tool)
                    .isNotBlank();
        }
        assertThat(undeclared)
                .as("every key named in a branch's absent-equals-empty sentence must be a property "
                        + "that branch actually declares")
                .isEmpty();
    }

    @Test
    void everyRowCarryingToolStatesTheAbsentEqualsEmptyContract() {
        for (String tool : SEAM.pOutput()) {
            String prose = successBranchProse(tool);
            assertThat(prose)
                    .as("%s's success branch must state the absent-equals-empty contract for the "
                            + "keys Rule 1 drops. A client reading `required` and finding a key "
                            + "missing has no other way to learn that absence is normal (FR-006). "
                            + "The exact equivalence is asserted, not the words 'absent' and 'empty' "
                            + "separately — those two occur in unrelated prose all over these "
                            + "schemas and would pass on a branch that says nothing of the kind.",
                            tool)
                    .contains("absent = null = empty");
        }
    }
}
