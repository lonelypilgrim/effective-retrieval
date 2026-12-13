package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.util.HashSet;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 204 (T003, US-foundational) — registry contract for the {@code query_graph} diagnostic codes.
 * Mirrors {@link ClusteringDiagnosticCodesTest}: a closed {@code graph_query.*} vocabulary surfaced
 * through the shared {@link Diagnostic} channel, validated by {@link NamespacedName#requireValid}.
 */
class GraphQueryDiagnosticCodesTest {

    @Test
    void canonicalCodesHaveStableStrings() {
        assertThat(GraphQueryDiagnosticCodes.TRUNCATED).isEqualTo("graph_query.truncated");
        assertThat(GraphQueryDiagnosticCodes.CLAMPED).isEqualTo("graph_query.clamped");
        assertThat(GraphQueryDiagnosticCodes.NO_RESULTS).isEqualTo("graph_query.no_results");
        assertThat(GraphQueryDiagnosticCodes.NOT_INDEXED).isEqualTo("graph_query.not_indexed");
        assertThat(GraphQueryDiagnosticCodes.PRODUCER).isEqualTo("core-runtime");
    }

    @Test
    void allContainsExactlyTheThirteenGraphQueryCodes() {
        assertThat(GraphQueryDiagnosticCodes.all()).containsExactly(
                "graph_query.truncated",
                "graph_query.clamped",
                "graph_query.no_results",
                "graph_query.not_indexed",
                "graph_query.invalid_artifact_id",
                "graph_query.artifact_not_found",
                "graph_query.undeclared_edge_type",
                "graph_query.unknown_kind",
                "graph_query.unsupported_where_key",
                "graph_query.invalid_where",
                "graph_query.invalid_direction",
                "graph_query.unsupported_group_by",
                "graph_query.unknown_parameter");
        assertThat(GraphQueryDiagnosticCodes.all()).hasSize(13);
    }

    @Test
    void everyCodeMatchesNamespacedNameFormat() {
        for (String code : GraphQueryDiagnosticCodes.all()) {
            assertThat(code)
                    .as("code " + code + " must be of the form graph_query.<name>")
                    .startsWith("graph_query.")
                    .matches("[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)*");
            assertThatCode(() -> NamespacedName.requireValid(code, "graph_query code"))
                    .as(code)
                    .doesNotThrowAnyException();
        }
    }

    @Test
    void allHasNoDuplicates() {
        assertThat(new HashSet<>(GraphQueryDiagnosticCodes.all()))
                .hasSize(GraphQueryDiagnosticCodes.all().size());
    }

    @Test
    void allIsImmutable() {
        List<String> all = GraphQueryDiagnosticCodes.all();
        assertThatCode(() -> all.add("graph_query.extra"))
                .isInstanceOf(UnsupportedOperationException.class);
    }
}
