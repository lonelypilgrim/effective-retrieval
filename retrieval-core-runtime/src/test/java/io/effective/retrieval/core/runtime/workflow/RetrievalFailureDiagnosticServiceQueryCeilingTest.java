package io.effective.retrieval.core.runtime.workflow;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.workflow.WorkflowDiagnostic;
import org.junit.jupiter.api.Test;

/**
 * Feature 392 (T007): the ONE authored refusal sentence. Exact string, because the on-wire hint
 * carries it verbatim and TQ-003 forbids "contains a number" as the only check.
 */
class RetrievalFailureDiagnosticServiceQueryCeilingTest {

    @Test
    void theRefusalMessageIsTheStockSentenceWithBothIntegersAsPlainDigits() {
        WorkflowDiagnostic diagnostic = new RetrievalFailureDiagnosticService()
                .queryCeilingExceeded(25_000, 208_007);

        assertThat(diagnostic.code()).isEqualTo("search.query_ceiling_exceeded");
        assertThat(diagnostic.severity()).isEqualTo("INFO");
        assertThat(diagnostic.message()).isEqualTo(
                "Query of 208007 code points exceeds the 25000 code-point ceiling and was not executed; "
                        + "resend the report's title and the identifiers it names (class, method and file "
                        + "names). Queries between 1000 and 25000 code points are reduced automatically.");
    }

    @Test
    void theMessageCarriesNothingBeyondTheTwoIntegersAndTheStockText() {
        // Two different inputs differ ONLY in the digits: no placeholder, no derived text.
        String a = new RetrievalFailureDiagnosticService().queryCeilingExceeded(25_000, 30_000).message();
        String b = new RetrievalFailureDiagnosticService().queryCeilingExceeded(25_000, 208_007).message();
        assertThat(a.replace("30000", "208007")).isEqualTo(b);
        assertThat(a).doesNotContain("%d").doesNotContain("{").doesNotContain("null");
    }
}
