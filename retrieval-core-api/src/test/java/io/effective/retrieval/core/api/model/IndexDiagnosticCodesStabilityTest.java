package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * Feature 194 (FR-008/SC-007, enumeration item 5): exact-string stability pins for the
 * project-root-guard diagnostic codes (and the pre-existing {@code index.*} codes the guard
 * messages and tests reference), so an accidental rename cannot ship silently.
 */
class IndexDiagnosticCodesStabilityTest {

    @Test
    void guardCodesAreExactStableStrings() {
        assertThat(IndexDiagnosticCodes.ROOT_NOT_FOUND).isEqualTo("index.root_not_found");
        assertThat(IndexDiagnosticCodes.ROOT_SUSPICIOUS).isEqualTo("index.root_suspicious");
        assertThat(IndexDiagnosticCodes.ROOT_EMPTY_DIR).isEqualTo("index.root_empty_dir");
        assertThat(IndexDiagnosticCodes.ROOT_NO_PROJECT_MARKERS)
                .isEqualTo("index.root_no_project_markers");
    }

    @Test
    void guardCodesAreValidNamespacedIndexFamilyNames() {
        for (String code : new String[] {
                IndexDiagnosticCodes.ROOT_NOT_FOUND,
                IndexDiagnosticCodes.ROOT_SUSPICIOUS,
                IndexDiagnosticCodes.ROOT_EMPTY_DIR,
                IndexDiagnosticCodes.ROOT_NO_PROJECT_MARKERS}) {
            assertThat(NamespacedName.requireValid(code, "code")).isEqualTo(code);
            assertThat(code).startsWith("index.");
        }
    }

    @Test
    void preExistingNeighborCodesRemainUntouched() {
        assertThat(IndexDiagnosticCodes.GENERATION_MISMATCH).isEqualTo("index.generation_mismatch");
        assertThat(IndexDiagnosticCodes.SWITCH_FAILED).isEqualTo("index.switch_failed");
        assertThat(IndexDiagnosticCodes.INCOMPATIBLE_INDEX).isEqualTo("index.incompatible_index");
    }
}
