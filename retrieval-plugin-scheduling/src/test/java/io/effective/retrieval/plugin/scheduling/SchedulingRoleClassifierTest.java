package io.effective.retrieval.plugin.scheduling;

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

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T009 (FND, mirrors {@code SpringEndpointRoleClassifier}) — both scheduling kinds classify to
 * {@code role.entry}; an unrelated kind is NOT touched.
 */
class SchedulingRoleClassifierTest {

    private final SchedulingRoleClassifier classifier = new SchedulingRoleClassifier();
    private static final List<Evidence> EV =
            List.of(new Evidence("scheduling", "src/X.java", 1, 1, "", "x", Confidence.EXACT));

    private static Artifact artifact(String id, String kind) {
        return new Artifact(id, kind, "root", id, id, id, id, "src/X.java", Map.of(),
                "scheduling", "gen-1", EV);
    }

    private RoleClassificationResult classify(Artifact artifact) {
        return classifier.classify(RoleClassificationContext.forArtifact(
                new ProjectProfile("default", Path.of("."), List.of(), List.of(), Map.of(), List.of(),
                        Map.of(), "gen-1"),
                artifact, "gen-1"));
    }

    @Test
    void scheduledMethodIsRoleEntry() {
        RoleClassificationResult result = classify(
                artifact("scheduling.scheduled_method:com.acme.Jobs#nightly()", "scheduling.scheduled_method"));
        assertThat(result.role()).isEqualTo(ArchitecturalRole.ENTRY);
    }

    @Test
    void quartzJobIsRoleEntry() {
        RoleClassificationResult result = classify(
                artifact("scheduling.quartz_job:com.acme.ReindexJob", "scheduling.quartz_job"));
        assertThat(result.role()).isEqualTo(ArchitecturalRole.ENTRY);
    }

    @Test
    void unrelatedKindIsNotTouched() {
        RoleClassificationResult result = classify(
                artifact("java.method:com.acme.Jobs#nightly()", "java.method"));
        assertThat(result.role()).isNull();
    }
}
