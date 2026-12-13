package io.effective.retrieval.plugin.spring;

import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.RoleClassificationContext;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 150 (gate-4 fix #7 / 4b O-3, FR-010/Q1) — dedicated unit coverage for
 * {@link SpringEndpointRoleClassifier}: only {@code spring.endpoint} artifacts get {@code role.entry}; every
 * other kind (incl. the controller {@code java.class}, which keeps {@code role.controller} elsewhere) is left
 * unroled; the result advertises ENTRY in {@code supportedRoles}, carries a reason, and is idempotent.
 */
class SpringEndpointRoleClassifierTest {

    private final SpringEndpointRoleClassifier classifier = new SpringEndpointRoleClassifier();

    @Test
    void springEndpointArtifactGetsRoleEntry() {
        Artifact endpoint = artifact("spring.endpoint:com.acme.PatientController#save(String)", "spring.endpoint");
        assertThat(classifier.classify(context(endpoint)).role()).isEqualTo(ArchitecturalRole.ENTRY);
    }

    @Test
    void nonEndpointKindsAreLeftUnroled() {
        for (String kind : List.of("java.class", "java.method", "spring.bean", "web.mapping", "struts.action")) {
            Artifact other = artifact(kind + ":com.acme.X", kind);
            assertThat(classifier.classify(context(other)).role()).as(kind).isNull();
        }
    }

    @Test
    void controllerClassIsNotRoledByThisClassifier() {
        // The controller CLASS keeps role.controller via SpringTypeRoleClassifier — NOT via this classifier
        // (no double-anchor of the same HTTP entry).
        Artifact controllerClass = artifact("java.class:com.acme.PatientController", "java.class");
        assertThat(classifier.classify(context(controllerClass)).role()).isNull();
    }

    @Test
    void advertisesEntryReasonAndIsIdempotent() {
        Artifact endpoint = artifact("spring.endpoint:com.acme.PatientController#save(String)", "spring.endpoint");
        assertThat(classifier.supportedRoles()).containsExactly(ArchitecturalRole.ENTRY);
        assertThat(classifier.id()).isEqualTo("spring-endpoint-role");
        assertThat(classifier.classify(context(endpoint)).reason()).isNotBlank();
        assertThat(classifier.classify(context(endpoint)).role())
                .isEqualTo(classifier.classify(context(endpoint)).role())
                .isEqualTo(ArchitecturalRole.ENTRY);
    }

    private RoleClassificationContext context(Artifact artifact) {
        return RoleClassificationContext.forArtifact(new ProjectProfile("default", Path.of("."), List.of(),
                List.of(), Map.of(), List.of(), Map.of(), "gen-1"), artifact, "gen-1");
    }

    private Artifact artifact(String id, String kind) {
        return new Artifact(id, kind, "root", "n", "q", "s", "search", "src/X.java", Map.of(),
                "spring-beans", "gen-1",
                List.of(new Evidence("spring-beans", "src/X.java", 1, 2, "n", "f", Confidence.EXACT)));
    }
}
