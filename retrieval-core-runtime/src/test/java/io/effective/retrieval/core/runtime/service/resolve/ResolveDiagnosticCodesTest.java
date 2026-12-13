package io.effective.retrieval.core.runtime.service.resolve;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** Feature 292 (T004, FR-017) — closed diagnostic code set. */
class ResolveDiagnosticCodesTest {

    @Test
    void allReturnsExactlyTheSevenCodesInDeclarationOrder() {
        assertThat(ResolveDiagnosticCodes.all()).containsExactly(
                ResolveDiagnosticCodes.NO_MATCH,
                ResolveDiagnosticCodes.BLANK_NAME,
                ResolveDiagnosticCodes.INVALID_KIND,
                ResolveDiagnosticCodes.INDEX_UNAVAILABLE,
                ResolveDiagnosticCodes.LIMIT_CLAMPED,
                ResolveDiagnosticCodes.CANDIDATE_SCAN_TRUNCATED,
                ResolveDiagnosticCodes.TOKEN_NEAR_MISS_SCAN_TRUNCATED);
    }
}
