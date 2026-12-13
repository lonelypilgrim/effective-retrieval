package io.effective.retrieval.core.api.diagnostics;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.ChainDiagnosticCodes;
import io.effective.retrieval.core.api.model.NamespacedName;
import org.junit.jupiter.api.Test;

/**
 * Feature 060 / FR-010 — vocabulary guard for the new {@code chain.*} diagnostic codes
 * owned by {@code retrieval-core-runtime}.
 *
 * <p>The {@code bean.*} and {@code mybatis.*} chain-verification codes are owned by their
 * respective plugin modules and tested in their per-fix contract tests
 * ({@code BeanBacksActionLinkerContractTest}, {@code ClassImplementsStatementLinkerContractTest}).
 */
class ChainVerificationDiagnosticVocabularyTest {

    @Test
    void chainGenerationDriftCodeIsExposedAsCompileTimeConstantAndPassesNamespacedValidation() {
        String code = ChainDiagnosticCodes.GENERATION_DRIFT;

        assertThat(code).isEqualTo("chain.generation_drift");
        assertThat(NamespacedName.requireValid(code, "code")).isEqualTo(code);
        assertThat(code).startsWith("chain.");
    }
}
