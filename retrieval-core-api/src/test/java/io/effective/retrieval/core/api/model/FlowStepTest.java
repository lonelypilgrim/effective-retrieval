package io.effective.retrieval.core.api.model;

import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FlowStepTest {
    @Test
    void preservesExactStepMetadataAndConfidenceWeight() {
        Evidence evidence = evidence();
        FlowStep step = new FlowStep(1, 2, "java.class:Controller", "db.table:ORDERS",
                "db.table", "ORDERS", "public.ORDERS", "role.data",
                "link-1", "reads", Confidence.INFERRED, "JPA table read",
                "jpa-plugin", "generation-1", "schema.sql:L1-L4", List.of(evidence));

        assertThat(step.order()).isEqualTo(1);
        assertThat(step.distance()).isEqualTo(2);
        assertThat(step.sourceArtifactId()).isEqualTo("java.class:Controller");
        assertThat(step.artifactId()).isEqualTo("db.table:ORDERS");
        assertThat(step.architecturalRole()).isEqualTo("role.data");
        assertThat(step.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(step.confidenceWeight()).isEqualTo(0.85);
        assertThat(step.evidence()).containsExactly(evidence);
    }

    @Test
    void fallsBackToUnknownRoleAndAllowsMissingEvidence() {
        FlowStep step = new FlowStep(1, 1, "java.class:Controller", "java.class:Service",
                "java.class", "Service", null, " ",
                "link-1", "calls", Confidence.EXACT, "fixture", "java-plugin",
                "generation-1", null, List.of());

        assertThat(step.architecturalRole()).isEqualTo("role.unknown");
        assertThat(step.qualifiedName()).isEqualTo("");
        assertThat(step.sourceLocation()).isNull();
        assertThat(step.evidence()).isEmpty();
    }

    @Test
    void rejectsNonPositiveOrderAndDistance() {
        assertThatThrownBy(() -> new FlowStep(0, 1, "a:b", "c:d", "c", "d", null, null,
                "l", "calls", Confidence.EXACT, "r", "p", "g", null, List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("order");

        assertThatThrownBy(() -> new FlowStep(1, 0, "a:b", "c:d", "c", "d", null, null,
                "l", "calls", Confidence.EXACT, "r", "p", "g", null, List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("distance");
    }

    private Evidence evidence() {
        return new Evidence("jpa-plugin", "schema.sql", 1, 4, "ORDERS", "fixture", Confidence.INFERRED);
    }
}
