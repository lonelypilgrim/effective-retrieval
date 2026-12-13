package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.RoleClassificationDiagnosticCodes;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.api.plugin.RoleClassificationContext;
import io.effective.retrieval.core.api.plugin.RoleClassificationResult;
import io.effective.retrieval.core.api.plugin.RoleClassifier;
import java.util.List;
import org.junit.jupiter.api.Test;

class RoleAssignmentFailureDetailTest {
    @Test
    void invalidSupportedRoleProducesActionableDiagnosticWithoutCallingClassifier() {
        Artifact artifact = RoleAssignmentServiceTest.artifact("java.class:OrderService", "java.class",
                "java-source");
        RoleClassifier classifier = RoleAssignmentServiceTest.classifier("bad-supported-role",
                List.of("custom.service"),
                context -> RoleClassificationResult.role("bad-supported-role", ArchitecturalRole.SERVICE));

        RoleAssignmentService.Result result = assign(RoleAssignmentServiceTest.plugin("java-source", classifier),
                List.of(artifact), List.of());

        Diagnostic diagnostic = result.diagnostics().getFirst();
        assertThat(result.artifacts().getFirst().fields())
                .containsEntry(ArchitecturalRole.FIELD, ArchitecturalRole.UNKNOWN)
                .doesNotContainKeys(ArchitecturalRole.CLASSIFIER_FIELD, ArchitecturalRole.REASON_FIELD);
        assertThat(diagnostic.code()).isEqualTo(RoleClassificationDiagnosticCodes.INVALID);
        assertThat(diagnostic.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(diagnostic.affectedArtifactIds()).containsExactly(artifact.id());
        assertThat(diagnostic.sourceLocation()).isEqualTo(artifact.sourceLocation());
        assertThat(diagnostic.evidence()).isEqualTo(artifact.evidence());
        assertThat(diagnostic.details())
                .containsEntry("producer", "java-source")
                .containsEntry("recordKind", "artifact")
                .containsEntry("recordId", artifact.id())
                .containsEntry("classifierId", "bad-supported-role");
    }

    @Test
    void nullClassifierResultIsInvalidAndGroupedByProducer() {
        Artifact artifact = RoleAssignmentServiceTest.artifact("spring.bean:OrderService", "spring.bean",
                "spring-beans");
        RetrievalPlugin plugin = RoleAssignmentServiceTest.plugin("spring-beans",
                RoleAssignmentServiceTest.classifier("null-result", List.of(), context -> null));

        RoleAssignmentService.Result result = assign(plugin, List.of(artifact), List.of());

        Diagnostic diagnostic = result.diagnostics().getFirst();
        assertThat(diagnostic.code()).isEqualTo(RoleClassificationDiagnosticCodes.INVALID);
        assertThat(diagnostic.details())
                .containsEntry("producer", "spring-beans")
                .containsEntry("classifierId", "null-result");
        assertThat(result.diagnosticsByProducer())
                .containsOnlyKeys("spring-beans")
                .extractingByKey("spring-beans").asList().containsExactly(diagnostic);
    }

    @Test
    void throwingClassifierRecordsErrorTypeWithoutLeakingExceptionMessageAsContract() {
        Artifact artifact = RoleAssignmentServiceTest.artifact("spring.bean:OrderService", "spring.bean",
                "spring-beans");
        RetrievalPlugin plugin = RoleAssignmentServiceTest.plugin("spring-beans",
                RoleAssignmentServiceTest.classifier("throwing-role", List.of(), context -> {
                    throw new IllegalStateException("database password: secret");
                }));

        Diagnostic diagnostic = assign(plugin, List.of(artifact), List.of()).diagnostics().getFirst();

        assertThat(diagnostic.code()).isEqualTo(RoleClassificationDiagnosticCodes.FAILED);
        assertThat(diagnostic.message()).isEqualTo("A role classifier failed for one record.");
        assertThat(diagnostic.details())
                .containsEntry("classifierId", "throwing-role")
                .containsEntry("errorType", "IllegalStateException")
                .doesNotContainEntry("message", "database password: secret");
    }

    @Test
    void ambiguousDiagnosticDeduplicatesClassifierIdsAndSortsDistinctRoles() {
        Artifact artifact = RoleAssignmentServiceTest.artifact("spring.bean:OrderController", "spring.bean",
                "spring-beans");
        RetrievalPlugin plugin = RoleAssignmentServiceTest.plugin("spring-beans",
                RoleAssignmentServiceTest.classifier("stereotype", List.of(),
                        context -> RoleClassificationResult.role("stereotype", ArchitecturalRole.CONTROLLER)),
                RoleAssignmentServiceTest.classifier("stereotype", List.of(),
                        context -> RoleClassificationResult.role("stereotype", ArchitecturalRole.CONTROLLER)),
                RoleAssignmentServiceTest.classifier("repository", List.of(),
                        context -> RoleClassificationResult.role("repository", ArchitecturalRole.REPOSITORY)));

        Diagnostic diagnostic = assign(plugin, List.of(artifact), List.of()).diagnostics().getFirst();

        assertThat(diagnostic.code()).isEqualTo(RoleClassificationDiagnosticCodes.AMBIGUOUS);
        assertThat(diagnostic.details().get("classifierIds"))
                .isEqualTo(List.of("stereotype", "repository"));
        assertThat(diagnostic.details().get("roles"))
                .isEqualTo(List.of(ArchitecturalRole.CONTROLLER, ArchitecturalRole.REPOSITORY));
    }

    @Test
    void linkFailureDiagnosticUsesLinkIdEvidenceAndSourcePath() {
        Artifact source = RoleAssignmentServiceTest.artifact("jpa.entity:OrderEntity", "jpa.entity",
                "jpa-hibernate");
        Artifact target = RoleAssignmentServiceTest.artifact("db.table:ORDERS", "db.table",
                "jpa-hibernate");
        Link link = RoleAssignmentServiceTest.link("jpa.entity:OrderEntity:maps_to:db.table:ORDERS",
                source.id(), target.id(), "jpa-hibernate");
        RetrievalPlugin plugin = RoleAssignmentServiceTest.plugin("jpa-hibernate",
                RoleAssignmentServiceTest.classifier("link-failure", List.of(), context -> {
                    if (RoleClassificationContext.ARTIFACT.equals(context.recordKind())) {
                        return RoleClassificationResult.noRole("link-failure");
                    }
                    throw new IllegalArgumentException("bad link");
                }));

        RoleAssignmentService.Result result = assign(plugin, List.of(source, target), List.of(link));

        Diagnostic diagnostic = result.diagnostics().getFirst();
        assertThat(result.links().getFirst().fields())
                .containsEntry(ArchitecturalRole.FIELD, ArchitecturalRole.UNKNOWN)
                .containsEntry("role", "legacy-link-role");
        assertThat(diagnostic.code()).isEqualTo(RoleClassificationDiagnosticCodes.FAILED);
        assertThat(diagnostic.affectedArtifactIds()).containsExactly(link.id());
        assertThat(diagnostic.sourceLocation()).isEqualTo("src/Order.java");
        assertThat(diagnostic.evidence()).isEqualTo(link.evidence());
        assertThat(diagnostic.details())
                .containsEntry("recordKind", "link")
                .containsEntry("recordId", link.id())
                .containsEntry("producer", "jpa-hibernate");
    }

    @Test
    void unknownDiagnosticsByProducerKeepsSeparateProducerBuckets() {
        Artifact javaArtifact = RoleAssignmentServiceTest.artifact("java.class:OrderService", "java.class",
                "java-source");
        Artifact springArtifact = RoleAssignmentServiceTest.artifact("spring.bean:OrderService", "spring.bean",
                "spring-beans");

        RoleAssignmentService.Result result = new RoleAssignmentService().assign(RoleAssignmentServiceTest.profile(),
                "gen-1", List.of(
                        RoleAssignmentServiceTest.plugin("java-source"),
                        RoleAssignmentServiceTest.plugin("spring-beans")),
                List.of(javaArtifact, springArtifact), List.of());

        assertThat(result.diagnostics()).extracting(diagnostic -> diagnostic.details().get("producer"))
                .containsExactly("java-source", "spring-beans");
        assertThat(result.diagnosticsByProducer()).containsOnlyKeys("java-source", "spring-beans");
        assertThat(result.diagnosticsByProducer().get("java-source").getFirst().affectedArtifactIds())
                .containsExactly(javaArtifact.id());
        assertThat(result.diagnosticsByProducer().get("spring-beans").getFirst().affectedArtifactIds())
                .containsExactly(springArtifact.id());
    }

    @Test
    void pluginIdCollisionsUseFirstDescriptorToKeepAssignmentDeterministic() {
        Artifact artifact = RoleAssignmentServiceTest.artifact("java.class:OrderService", "java.class",
                "java-source");
        RetrievalPlugin first = RoleAssignmentServiceTest.plugin("java-source",
                RoleAssignmentServiceTest.classifier("first", List.of(),
                        context -> RoleClassificationResult.role("first", ArchitecturalRole.SERVICE)));
        RetrievalPlugin duplicate = RoleAssignmentServiceTest.plugin("java-source",
                RoleAssignmentServiceTest.classifier("duplicate", List.of(),
                        context -> RoleClassificationResult.role("duplicate", ArchitecturalRole.REPOSITORY)));

        Artifact enriched = new RoleAssignmentService().assign(RoleAssignmentServiceTest.profile(),
                "gen-1", List.of(first, duplicate), List.of(artifact), List.of()).artifacts().getFirst();

        assertThat(enriched.fields())
                .containsEntry(ArchitecturalRole.FIELD, ArchitecturalRole.SERVICE)
                .containsEntry(ArchitecturalRole.CLASSIFIER_FIELD, "first");
    }

    private RoleAssignmentService.Result assign(
            RetrievalPlugin plugin,
            List<Artifact> artifacts,
            List<Link> links
    ) {
        return new RoleAssignmentService().assign(RoleAssignmentServiceTest.profile(), "gen-1",
                List.of(plugin), artifacts, links);
    }
}
