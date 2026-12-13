package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.RoleClassificationDiagnosticCodes;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.api.plugin.RoleClassificationContext;
import io.effective.retrieval.core.api.plugin.RoleClassificationResult;
import io.effective.retrieval.core.api.plugin.RoleClassifier;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RoleAssignmentServiceTest {
    private final RoleAssignmentService service = new RoleAssignmentService();

    @Test
    void assignsUnknownWhenOwnerPluginHasNoClassifiers() {
        Artifact artifact = artifact("java.class:OrderService", "java.class", "java-source");

        RoleAssignmentService.Result result = service.assign(profile(), "gen-1",
                List.of(plugin("java-source")), List.of(artifact), List.of());

        assertThat(result.artifacts().getFirst().fields())
                .containsEntry(ArchitecturalRole.FIELD, ArchitecturalRole.UNKNOWN)
                .doesNotContainKeys(ArchitecturalRole.CLASSIFIER_FIELD, ArchitecturalRole.REASON_FIELD);
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(RoleClassificationDiagnosticCodes.UNKNOWN);
    }

    @Test
    void assignsOnePositiveRoleAndStoresClassifierDetails() {
        Artifact artifact = artifact("spring.bean:orderService", "spring.bean", "spring-beans");
        RetrievalPlugin plugin = plugin("spring-beans",
                classifier("spring-stereotype", List.of(), context ->
                        RoleClassificationResult.role("spring-stereotype", ArchitecturalRole.SERVICE,
                                "service annotation")));

        RoleAssignmentService.Result result = service.assign(profile(), "gen-1",
                List.of(plugin), List.of(artifact), List.of());

        assertThat(result.artifacts().getFirst().fields())
                .containsEntry(ArchitecturalRole.FIELD, ArchitecturalRole.SERVICE)
                .containsEntry(ArchitecturalRole.CLASSIFIER_FIELD, "spring-stereotype")
                .containsEntry(ArchitecturalRole.REASON_FIELD, "service annotation")
                .containsEntry("role", "legacy-plugin-role");
        assertThat(result.diagnostics()).isEmpty();
    }

    @Test
    void aggregatesNoPositiveRoleAndProducerMismatchAsUnknown() {
        Artifact noPositive = artifact("spring.bean:unknown", "spring.bean", "spring-beans");
        Artifact mismatch = artifact("spring.bean:orphan", "spring.bean", "missing-plugin");
        RetrievalPlugin plugin = plugin("spring-beans",
                classifier("spring-stereotype", List.of(), context -> RoleClassificationResult.noRole("spring-stereotype")));

        RoleAssignmentService.Result result = service.assign(profile(), "gen-1",
                List.of(plugin), List.of(noPositive, mismatch), List.of());

        assertThat(result.artifacts()).extracting(artifact -> artifact.fields().get(ArchitecturalRole.FIELD))
                .containsExactly(ArchitecturalRole.UNKNOWN, ArchitecturalRole.UNKNOWN);
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(RoleClassificationDiagnosticCodes.UNKNOWN, RoleClassificationDiagnosticCodes.UNKNOWN);
        assertThat(result.diagnostics()).allSatisfy(diagnostic ->
                assertThat(diagnostic.severity()).isEqualTo(DiagnosticSeverity.INFO));
        assertThat(result.diagnostics()).extracting(diagnostic -> diagnostic.details().get("producer"))
                .containsExactly("missing-plugin", "spring-beans");
    }

    @Test
    void assignsUnknownAndWarnsForAmbiguousInvalidAndThrowingClassifiers() {
        Artifact ambiguous = artifact("spring.bean:ambiguous", "spring.bean", "spring-beans");
        Artifact invalid = artifact("spring.bean:invalid", "spring.bean", "spring-beans");
        Artifact failed = artifact("spring.bean:failed", "spring.bean", "spring-beans");
        RetrievalPlugin plugin = plugin("spring-beans",
                classifier("controller", List.of(), context -> context.artifact().id().endsWith("ambiguous")
                        ? RoleClassificationResult.role("controller", ArchitecturalRole.CONTROLLER)
                        : RoleClassificationResult.noRole("controller")),
                classifier("repository", List.of(), context -> context.artifact().id().endsWith("ambiguous")
                        ? RoleClassificationResult.role("repository", ArchitecturalRole.REPOSITORY)
                        : RoleClassificationResult.noRole("repository")),
                classifier("invalid", List.of(), context -> context.artifact().id().endsWith("invalid")
                        ? RoleClassificationResult.role("invalid", "custom.service")
                        : RoleClassificationResult.noRole("invalid")),
                classifier("failed", List.of(), context -> {
                    if (context.artifact().id().endsWith("failed")) {
                        throw new IllegalStateException("boom");
                    }
                    return RoleClassificationResult.noRole("failed");
                }));

        RoleAssignmentService.Result result = service.assign(profile(), "gen-1",
                List.of(plugin), List.of(ambiguous, invalid, failed), List.of());

        assertThat(result.artifacts()).extracting(artifact -> artifact.fields().get(ArchitecturalRole.FIELD))
                .containsExactly(ArchitecturalRole.UNKNOWN, ArchitecturalRole.UNKNOWN, ArchitecturalRole.UNKNOWN);
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(
                        RoleClassificationDiagnosticCodes.AMBIGUOUS,
                        RoleClassificationDiagnosticCodes.INVALID,
                        RoleClassificationDiagnosticCodes.FAILED);
        assertThat(result.diagnostics()).allSatisfy(diagnostic ->
                assertThat(diagnostic.severity()).isEqualTo(DiagnosticSeverity.WARN));
    }

    @Test
    void classifiesLinksUsingTheLinkProducerAndOptionalEndpoints() {
        Artifact source = artifact("jpa.entity:OrderEntity", "jpa.entity", "jpa-hibernate");
        Artifact target = artifact("db.table:ORDERS", "db.table", "jpa-hibernate");
        Link link = link("jpa.entity:OrderEntity:maps_to:db.table:ORDERS", source.id(), target.id(), "jpa-hibernate");
        RetrievalPlugin plugin = plugin("jpa-hibernate",
                classifier("jpa-table", List.of(), context -> {
                    if (RoleClassificationContext.ARTIFACT.equals(context.recordKind())) {
                        return RoleClassificationResult.noRole("jpa-table");
                    }
                    assertThat(context.recordKind()).isEqualTo(RoleClassificationContext.LINK);
                    assertThat(context.sourceArtifact()).isEqualTo(source);
                    assertThat(context.targetArtifact()).isEqualTo(target);
                    return RoleClassificationResult.role("jpa-table", ArchitecturalRole.DATA_STORE);
                }));

        RoleAssignmentService.Result result = service.assign(profile(), "gen-1",
                List.of(plugin), List.of(source, target), List.of(link));

        assertThat(result.links().getFirst().fields())
                .containsEntry(ArchitecturalRole.FIELD, ArchitecturalRole.DATA_STORE)
                .containsEntry(ArchitecturalRole.CLASSIFIER_FIELD, "jpa-table");
    }

    static ProjectProfile profile() {
        return new ProjectProfile("default", Path.of("."), List.of(), List.of(), Map.of(), List.of(), Map.of(),
                "gen-1");
    }

    static Artifact artifact(String id, String kind, String producer) {
        return new Artifact(id, kind, "orders", id.substring(id.indexOf(':') + 1), id,
                "Summary " + id, id, "src/Order.java", Map.of("role", "legacy-plugin-role"),
                producer, "gen-1", List.of(evidence(producer)));
    }

    static Link link(String id, String sourceId, String targetId, String producer) {
        return new Link(id, sourceId, targetId, "maps_to", Confidence.EXACT, "maps to table",
                Map.of("role", "legacy-link-role"), producer, "gen-1", List.of(evidence(producer)));
    }

    static Evidence evidence(String producer) {
        return new Evidence(producer, "src/Order.java", 1, 2, "Order", "test evidence", Confidence.EXACT);
    }

    static RetrievalPlugin plugin(String id, RoleClassifier... classifiers) {
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor(id, "0.1.0", List.of(), List.of(), List.of(), List.of(), List.of(),
                        List.of(), List.of(), List.of());
            }

            @Override
            public List<RoleClassifier> roleClassifiers() {
                return List.of(classifiers);
            }
        };
    }

    static RoleClassifier classifier(
            String id,
            List<String> supportedRoles,
            java.util.function.Function<RoleClassificationContext, RoleClassificationResult> function
    ) {
        return new RoleClassifier() {
            @Override
            public String id() {
                return id;
            }

            @Override
            public List<String> supportedRoles() {
                return supportedRoles;
            }

            @Override
            public RoleClassificationResult classify(RoleClassificationContext context) {
                return function.apply(context);
            }
        };
    }
}
