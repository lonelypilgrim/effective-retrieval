package io.effective.retrieval.plugin.annotationentrypoint;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.RoleClassificationContext;
import io.effective.retrieval.core.api.plugin.RoleClassificationResult;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 249 — the role classifier stamps {@code role.entry} for {@code entrypoint.annotated} (keeping the
 * role through the coordinator role pass) and abstains for any other kind.
 */
class AnnotationEntrypointRoleClassifierTest {

    private final AnnotationEntrypointRoleClassifier classifier = new AnnotationEntrypointRoleClassifier();

    private static Artifact art(String id, String kind) {
        Evidence e = new Evidence("p", "src/X.java", 1, 1, "", "f", Confidence.INFERRED);
        return new Artifact(id, kind, "root", "n", "n", "summary", "search", "src/X.java:L1", Map.of(),
                "p", "g", List.of(e));
    }

    @Test
    void supportedRolesAndIdAreStable() {
        assertThat(classifier.id()).isEqualTo("annotation-entrypoint-role");
        assertThat(classifier.supportedRoles()).containsExactly(ArchitecturalRole.ENTRY);
    }

    private static RoleClassificationContext context(Artifact artifact) {
        return RoleClassificationContext.forArtifact(new ProjectProfile("default", Path.of("."), List.of(),
                List.of(), Map.of(), List.of(), Map.of(), "g"), artifact, "g");
    }

    @Test
    void rolesAnnotatedEntrypointAsEntry() {
        RoleClassificationResult result = classifier.classify(
                context(art("entrypoint.annotated:com.x.R#read()", "entrypoint.annotated")));
        assertThat(result.role()).isEqualTo(ArchitecturalRole.ENTRY);
    }

    @Test
    void abstainsForOtherKinds() {
        RoleClassificationResult result = classifier.classify(
                context(art("java.method:com.x.R#read()", "java.method")));
        assertThat(result.role()).isNull();
    }
}
