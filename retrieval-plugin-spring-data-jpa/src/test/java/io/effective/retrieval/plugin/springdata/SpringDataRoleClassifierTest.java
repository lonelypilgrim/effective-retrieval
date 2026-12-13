package io.effective.retrieval.plugin.springdata;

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
 * T022 (US4, item 16) — {@code role.repository} is assigned to {@code springdata.repository} artifacts ONLY
 * (even when the entity is unresolved); NO role on any other kind.
 */
class SpringDataRoleClassifierTest {

    private final SpringDataRoleClassifier classifier = new SpringDataRoleClassifier();

    private RoleClassificationResult classify(Artifact artifact) {
        return classifier.classify(RoleClassificationContext.forArtifact(profile(), artifact, "artifacts-1"));
    }

    @Test
    void springDataRepositoryGetsRoleRepository() {
        RoleClassificationResult result = classify(artifact("springdata.repository:com.x.FooRepository",
                "springdata.repository", Map.of("entityType", "com.x.Foo")));
        assertThat(result.role()).isEqualTo(ArchitecturalRole.REPOSITORY);
        assertThat(classifier.supportedRoles()).containsExactly(ArchitecturalRole.REPOSITORY);
    }

    @Test
    void roleIsAssignedEvenWhenEntityUnresolved() {
        RoleClassificationResult result = classify(artifact("springdata.repository:com.x.GhostRepository",
                "springdata.repository", Map.of("entityType", "")));
        assertThat(result.role()).isEqualTo(ArchitecturalRole.REPOSITORY);
    }

    @Test
    void noRoleOnOtherKinds() {
        assertThat(classify(artifact("jpa.entity:com.x.Foo", "jpa.entity", Map.of())).role()).isNull();
        assertThat(classify(artifact("java.interface:com.x.FooRepository", "java.interface", Map.of())).role())
                .isNull();
        assertThat(classify(artifact("java.method:com.x.FooRepository#findByName(String)", "java.method",
                Map.of())).role()).isNull();
    }

    @Test
    void classifierIdIsStable() {
        assertThat(classifier.id()).isEqualTo("spring-data-jpa-architectural-role");
    }

    @Test
    void roleResultCarriesTheClassifierIdAndAReason() {
        RoleClassificationResult result = classify(artifact("springdata.repository:com.x.FooRepository",
                "springdata.repository", Map.of("entityType", "com.x.Foo")));
        assertThat(result.classifierId()).isEqualTo("spring-data-jpa-architectural-role");
        assertThat(result.reason()).isEqualTo("Spring Data repository");
    }

    @Test
    void noRoleResultStillCarriesTheClassifierId() {
        RoleClassificationResult result = classify(artifact("jpa.entity:com.x.Foo", "jpa.entity", Map.of()));
        assertThat(result.role()).isNull();
        assertThat(result.classifierId()).isEqualTo("spring-data-jpa-architectural-role");
    }

    @Test
    void doesNotApplyToForeignArtifactsByDefault() {
        // The classifier runs only on its own plugin's records (the historical contract).
        assertThat(classifier.appliesToForeignArtifacts()).isFalse();
    }

    private static ProjectProfile profile() {
        return new ProjectProfile("p", Path.of("."), List.of(), List.of(), Map.of(), List.of(), Map.of(),
                "artifacts-1");
    }

    private static Artifact artifact(String id, String kind, Map<String, Object> fields) {
        Evidence evidence = new Evidence("spring-data-jpa", "src/main/java/X.java", 1, 1, "x", "x",
                Confidence.EXACT);
        return new Artifact(id, kind, "root", "X", "com.x.X", "summary", "X", "src/main/java/X.java", fields,
                "spring-data-jpa", "artifacts-1", List.of(evidence));
    }
}
