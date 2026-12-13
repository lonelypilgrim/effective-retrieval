package io.effective.retrieval.mcp.tools;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 151 T042 (O-D, the 133 over-trust lesson) — a dedicated contract test pinning that the
 * {@code validate_refactoring} tool description LITERALLY NAMES the unchecked domains so an agent does not
 * over-trust a SAFE verdict.
 */
class ValidateRefactoringDescriptionNamesUncheckedDomainsTest {

    @Test
    void toolDescriptionNamesEveryUncheckedDomain() {
        // Feature 177 (FIX 1): the unchecked-domain honesty prose moved to the lossless MANUAL.
        String description = ValidateRefactoringTool.MANUAL;
        assertThat(description)
                .contains("reflection")
                .contains("spring default-bean-naming")
                .contains("by-type")
                .contains("template")
                .contains("jsp")
                .contains("field-references")
                // CG3 (275, FR-007): precise java.caller rule — compiler-grade callers auto-BREAKING.
                .contains("bytecode-confirmed")
                .contains("auto-BREAKING")
                .doesNotContain("never auto-BREAKING")
                // FreeMarker is UNCHECKED in v1 (no template->class edge) — named in the honesty surface, not
                // as a checked finding domain (151 gate-4 #1).
                .contains("freemarker.template-refs")
                .contains("UNCHECKED");
    }

    @Test
    void toolDescriptionStatesItIsNoLlmNoResolverNoScore() {
        String description = ValidateRefactoringTool.MANUAL; // Feature 177 (FIX 1): lossless MANUAL.
        assertThat(description).contains("no-LLM").contains("NO resolver").contains("NO scores");
    }
}
