package io.effective.retrieval.plugin.entrypointxml;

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
 * Feature 261 — the role classifier keeps {@code entrypoint.profile} at {@code role.entry} (so it lights up
 * in get_architecture) and returns no-role for any other kind. Mirrors AnnotationEntrypointRoleClassifierTest.
 */
class EntrypointXmlRoleClassifierTest {

    private final EntrypointXmlRoleClassifier classifier = new EntrypointXmlRoleClassifier();

    private static Artifact artifact(String id, String kind) {
        Evidence ev = new Evidence("entrypoint-xml", "c.xml", 1, 1, "", "fixture", Confidence.INFERRED);
        return new Artifact(id, kind, "root", "n", id, "s", "search", "c.xml:L1",
                Map.of(ArchitecturalRole.FIELD, ArchitecturalRole.ENTRY), "entrypoint-xml", "gen-1",
                List.of(ev));
    }

    private static RoleClassificationContext context(Artifact artifact) {
        return RoleClassificationContext.forArtifact(
                new ProjectProfile("p", Path.of("."), List.of(), List.of(), Map.of(), List.of(), Map.of(),
                        "h"),
                artifact, "gen-1");
    }

    @Test
    void entrypointProfileIsClassifiedRoleEntry() {
        RoleClassificationResult result = classifier.classify(
                context(artifact("entrypoint.profile:c.xml#/x", "entrypoint.profile")));
        assertThat(result.role()).isEqualTo(ArchitecturalRole.ENTRY);
        assertThat(classifier.supportedRoles()).containsExactly(ArchitecturalRole.ENTRY);
    }

    @Test
    void otherKindReturnsNoRole() {
        RoleClassificationResult result = classifier.classify(
                context(artifact("java.method:c.A#m()", "java.method")));
        assertThat(result.role()).isNull();
    }
}
