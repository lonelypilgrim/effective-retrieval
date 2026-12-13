package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.mcp.schema.ServedSchemas;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 398 US3 (FR-011, FR-012, SC-004) — the default-less-by-contract set, enumerated once.
 *
 * <p>{@code appendixPlacement}, {@code tieBreak} and {@code appendixWindow} resolve their effective
 * rule at request time and only when expansion is on, so a declared {@code default} would state
 * something false about every request that leaves expansion off. ROADMAP {@code #270} refuses to add
 * one and {@code SearchControlsDeclarationTest} has enforced the refusal since feature 312.
 *
 * <p>What was missing is the other direction. Iterating the exempt set and asserting each member
 * carries no default passes just as happily when the set SHRINKS — remove a name and the loop simply
 * checks fewer things. So the set is asserted by EQUALITY against a test-owned literal (sabotage S3).
 *
 * <p>{@code maxDepth} is the row's own miscount: ROADMAP {@code #270} says "6 of 10 controls lack a
 * default" when 6 is the number that HAVE one and 4 lack it. {@code maxDepth} is one of the four,
 * but nothing contracts it to stay default-less — so the standing assertion here is its
 * NON-MEMBERSHIP of the exempt set, not a permanent ban on it ever gaining one.
 */
class UnsetContractTest {

    /** Test-owned, deliberately not read from the seam — that is what makes S3 detectable. */
    private static final Set<String> EXPECTED_EXEMPT =
            Set.of("appendixPlacement", "tieBreak", "appendixWindow");

    private final ServedSchemas seam = ServedSchemas.served();

    @Test
    void theExemptSetIsExactlyTheThreeRegistryBackedNames() {
        assertThat(ServedSchemas.EXEMPT_FROM_DEFAULT)
                .as("FR-012: set EQUALITY, not per-member iteration. Removing a name from the seam's "
                        + "exempt list must redden here; a loop over the list would silently check "
                        + "one fewer thing and pass (sabotage S3).")
                .isEqualTo(EXPECTED_EXEMPT);
    }

    @Test
    void everyExemptNameIsServedWithoutADefault() {
        for (String name : ServedSchemas.EXEMPT_FROM_DEFAULT) {
            assertThat(seam.declaredDefault("search_artifacts", name))
                    .as("FR-011: '%s' is unset by contract; declaring a concrete default would state "
                            + "something false about every request that leaves expansion off", name)
                    .isEmpty();
        }
    }

    @Test
    void maxDepthIsNotExemptByContract() {
        assertThat(ServedSchemas.EXEMPT_FROM_DEFAULT)
                .as("ROADMAP #270 miscounted maxDepth into this family. It declares no default today, "
                        + "but its default-less-ness is not a contract the way the three registry-"
                        + "backed names' is, and this feature neither gives it one nor adopts it.")
                .doesNotContain("maxDepth");
    }

    @Test
    void theExemptNamesAreRealServedProperties() {
        // Without this, the exempt set could drift to names no schema declares and every assertion
        // above would still pass — vacuously, since declaredDefault of a missing key is also empty.
        for (String name : ServedSchemas.EXEMPT_FROM_DEFAULT) {
            assertThat(seam.inputProperties("search_artifacts"))
                    .as("'%s' must be a property search_artifacts actually serves", name)
                    .containsKey(name);
        }
    }
}
