package io.effective.retrieval.core.runtime.context;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 180 (FR-034) — the deterministic summary: rule-generated from counts + intent + top resources;
 * {@code llm} always null, {@code llmDiagnostics} always empty.
 */
class RelatedContextSummaryTest {

    private static RankedResource resource(String id, String kind, String name) {
        return new RankedResource(1, id, kind, name, id, "root", "java-source", 100, "primary", null,
                List.of("why"), null, List.of(), List.of(), null);
    }

    @Test
    void summaryIsRuleGeneratedAndLlmFieldsAreNull() {
        Summary s = RelatedContextSummary.build("understand",
                List.of(resource("java.method:a#x()", "java.method", "x")), List.of(), List.of());
        assertThat(s.deterministic()).contains("Intent understand").contains("1 related resource");
        assertThat(s.deterministic()).contains("x (java.method)");
        assertThat(s.llm()).isNull();
        assertThat(s.llmDiagnostics()).isEmpty();
    }

    @Test
    void summaryPluralizesCorrectly() {
        Summary one = RelatedContextSummary.build("understand",
                List.of(resource("a:1", "java.method", "a")), List.of(), List.of());
        assertThat(one.deterministic()).contains("1 related resource,").contains("0 relationship paths");

        Summary none = RelatedContextSummary.build("modify", List.of(), List.of(), List.of());
        assertThat(none.deterministic()).contains("0 related resources");
    }

    @Test
    void summaryListsAtMostThreeTopResources() {
        Summary s = RelatedContextSummary.build("understand", List.of(
                resource("a:1", "java.method", "one"),
                resource("a:2", "java.method", "two"),
                resource("a:3", "java.method", "three"),
                resource("a:4", "java.method", "four")), List.of(), List.of());
        assertThat(s.deterministic()).contains("one").contains("two").contains("three")
                .doesNotContain("four");
    }
}
