package io.effective.retrieval.core.api.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RoleClassificationContextValidationTest {
    @Test
    void trimsRecordKindAndGenerationIdForClassifierInputs() {
        Artifact artifact = artifact("java.class:OrderController", "java.class");

        RoleClassificationContext context = new RoleClassificationContext(profile(), " artifact ",
                artifact, null, null, null, " gen-1 ");

        assertThat(context.recordKind()).isEqualTo(RoleClassificationContext.ARTIFACT);
        assertThat(context.generationId()).isEqualTo("gen-1");
        assertThat(context.artifact()).isEqualTo(artifact);
    }

    @Test
    void rejectsUnknownRecordKindBeforeClassifiersCanInterpretIt() {
        Artifact artifact = artifact("java.class:OrderController", "java.class");

        assertThatThrownBy(() -> new RoleClassificationContext(profile(), "file",
                artifact, null, null, null, "gen-1"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("recordKind must be artifact or link");
    }

    @Test
    void rejectsContextWithBothArtifactAndLinkAsPrimaryRecords() {
        Artifact artifact = artifact("java.class:OrderController", "java.class");
        Link link = link("java.class:OrderController:maps_to:db.table:ORDERS",
                artifact.id(), "db.table:ORDERS");

        assertThatThrownBy(() -> new RoleClassificationContext(profile(), RoleClassificationContext.ARTIFACT,
                artifact, link, artifact, null, "gen-1"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Exactly one primary artifact or link is required");
    }

    @Test
    void rejectsContextWithNoPrimaryRecord() {
        assertThatThrownBy(() -> new RoleClassificationContext(profile(), RoleClassificationContext.LINK,
                null, null, null, null, "gen-1"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Exactly one primary artifact or link is required");
    }

    @Test
    void rejectsMismatchedRecordKindAndPrimaryRecord() {
        Artifact artifact = artifact("java.class:OrderController", "java.class");
        Link link = link("java.class:OrderController:maps_to:db.table:ORDERS",
                artifact.id(), "db.table:ORDERS");

        assertThatThrownBy(() -> new RoleClassificationContext(profile(), RoleClassificationContext.LINK,
                artifact, null, null, null, "gen-1"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("link record kind requires a link");
        assertThatThrownBy(() -> new RoleClassificationContext(profile(), RoleClassificationContext.ARTIFACT,
                null, link, artifact, null, "gen-1"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("artifact record kind requires an artifact");
    }

    @Test
    void rejectsMissingGenerationIdBeforeRuntimeAssignment() {
        Artifact artifact = artifact("java.class:OrderController", "java.class");

        assertThatThrownBy(() -> RoleClassificationContext.forArtifact(profile(), artifact, " "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("generationId is required");
    }

    @Test
    void resultTrimsClassifierIdAndReasonButPreservesRoleLiteral() {
        RoleClassificationResult result = RoleClassificationResult.role(
                " spring-stereotype ", "role.service", " service annotation ");

        assertThat(result.classifierId()).isEqualTo("spring-stereotype");
        assertThat(result.role()).isEqualTo("role.service");
        assertThat(result.reason()).isEqualTo("service annotation");
    }

    @Test
    void resultRejectsBlankClassifierIdForPositiveAndNoRoleOutcomes() {
        assertThatThrownBy(() -> RoleClassificationResult.role(" ", "role.service"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("classifierId is required");
        assertThatThrownBy(() -> RoleClassificationResult.noRole(" "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("classifierId is required");
    }

    @Test
    void resultNormalizesBlankReasonToNull() {
        RoleClassificationResult result = RoleClassificationResult.role(
                "spring-stereotype", "role.controller", " ");

        assertThat(result.reason()).isNull();
    }

    private ProjectProfile profile() {
        return new ProjectProfile("default", Path.of("."), List.of(), List.of(), Map.of(), List.of(), Map.of(),
                "gen-1");
    }

    private Artifact artifact(String id, String kind) {
        return new Artifact(id, kind, "orders", id.substring(id.indexOf(':') + 1), id,
                "Summary " + id, id, "src/Order.java", Map.of("role", "plugin-local"),
                "test-plugin", "gen-1", List.of(evidence()));
    }

    private Link link(String id, String sourceId, String targetId) {
        return new Link(id, sourceId, targetId, "maps_to", Confidence.EXACT, "maps to table",
                Map.of(), "test-plugin", "gen-1", List.of(evidence()));
    }

    private Evidence evidence() {
        return new Evidence("test-plugin", "src/Order.java", 1, 2, "Order", "test evidence", Confidence.EXACT);
    }
}
