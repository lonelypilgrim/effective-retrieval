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

class RoleClassificationModelTest {
    @Test
    void createsArtifactContextWithPrimaryArtifactOnly() {
        Artifact artifact = artifact("java.class:OrderService", "java.class");
        RoleClassificationContext context = RoleClassificationContext.forArtifact(profile(), artifact, "gen-1");

        assertThat(context.recordKind()).isEqualTo(RoleClassificationContext.ARTIFACT);
        assertThat(context.artifact()).isEqualTo(artifact);
        assertThat(context.link()).isNull();
        assertThat(context.sourceArtifact()).isNull();
        assertThat(context.targetArtifact()).isNull();
        assertThat(context.generationId()).isEqualTo("gen-1");
    }

    @Test
    void createsLinkContextWithOptionalEndpoints() {
        Artifact source = artifact("java.class:OrderService", "java.class");
        Artifact target = artifact("db.table:orders", "db.table");
        Link link = link("java.class:OrderService:maps_to:db.table:orders", source.id(), target.id());

        RoleClassificationContext context = RoleClassificationContext.forLink(profile(), link, source, target, "gen-1");

        assertThat(context.recordKind()).isEqualTo(RoleClassificationContext.LINK);
        assertThat(context.artifact()).isNull();
        assertThat(context.link()).isEqualTo(link);
        assertThat(context.sourceArtifact()).isEqualTo(source);
        assertThat(context.targetArtifact()).isEqualTo(target);
    }

    @Test
    void contextRejectsMissingPrimaryRecord() {
        assertThatThrownBy(() -> new RoleClassificationContext(profile(), RoleClassificationContext.ARTIFACT,
                null, null, null, null, "gen-1"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Exactly one");
    }

    @Test
    void resultRepresentsPositiveAndNoRoleOutcomes() {
        RoleClassificationResult positive = RoleClassificationResult.role("spring-stereotype", "role.service",
                "service annotation");
        RoleClassificationResult none = RoleClassificationResult.noRole("spring-stereotype");

        assertThat(positive.classifierId()).isEqualTo("spring-stereotype");
        assertThat(positive.role()).isEqualTo("role.service");
        assertThat(positive.reason()).isEqualTo("service annotation");
        assertThat(none.classifierId()).isEqualTo("spring-stereotype");
        assertThat(none.role()).isNull();
        assertThat(none.reason()).isNull();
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
