package io.effective.retrieval.core.runtime.index;

import static io.effective.retrieval.core.runtime.index.RoleAssignmentServiceTest.artifact;
import static io.effective.retrieval.core.runtime.index.RoleAssignmentServiceTest.profile;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.api.plugin.RoleClassificationContext;
import io.effective.retrieval.core.api.plugin.RoleClassificationResult;
import io.effective.retrieval.core.api.plugin.RoleClassifier;
import java.util.List;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

/**
 * Feature 116 — the cross-plugin (FOREIGN) role-classification path: a framework plugin's classifier
 * that opts into foreign artifacts can assign a role to an artifact it did NOT produce (e.g. a
 * {@code java.class} produced by {@code java-source}), and cross-plugin conflicts resolve by the
 * deterministic {@link ArchitecturalRole#precedence} ordering — never by the intra-plugin AMBIGUOUS path.
 */
class RoleAssignmentForeignClassifierTest {

    private final RoleAssignmentService service = new RoleAssignmentService();

    private static RetrievalPlugin plugin(String id, boolean foreign, List<RoleClassifier> classifiers) {
        return new RetrievalPlugin() {
            @Override public PluginDescriptor descriptor() {
                return new PluginDescriptor(id, "0.1.0", List.of(), List.of(), List.of(), List.of(),
                        List.of(), List.of(), List.of(), List.of());
            }
            @Override public List<RoleClassifier> roleClassifiers() {
                return classifiers;
            }
        };
    }

    private static RoleClassifier foreignClassifier(String classifierId, boolean foreign,
            Function<RoleClassificationContext, RoleClassificationResult> body) {
        return new RoleClassifier() {
            @Override public String id() { return classifierId; }
            @Override public List<String> supportedRoles() { return List.of(); }
            @Override public boolean appliesToForeignArtifacts() { return foreign; }
            @Override public RoleClassificationResult classify(RoleClassificationContext context) {
                return body.apply(context);
            }
        };
    }

    @Test
    void foreignClassifierAssignsRoleToAnArtifactItDidNotProduce() {
        Artifact javaClass = artifact("java.class:com.acme.OrderController", "java.class", "java-source");
        RetrievalPlugin javaSource = plugin("java-source", false, List.of(
                foreignClassifier("java-role", false, c -> RoleClassificationResult.noRole("java-role"))));
        RetrievalPlugin springBeans = plugin("spring-beans", true, List.of(
                foreignClassifier("spring-mvc", true, c ->
                        RoleClassificationResult.role("spring-mvc", ArchitecturalRole.CONTROLLER, "@RestController"))));

        RoleAssignmentService.Result result = service.assign(profile(), "gen-1",
                List.of(javaSource, springBeans), List.of(javaClass), List.of());

        assertThat(result.artifacts().getFirst().fields())
                .containsEntry(ArchitecturalRole.FIELD, ArchitecturalRole.CONTROLLER)
                .containsEntry(ArchitecturalRole.CLASSIFIER_FIELD, "spring-mvc")
                .containsEntry(ArchitecturalRole.REASON_FIELD, "@RestController");
        assertThat(result.diagnostics()).isEmpty();
    }

    @Test
    void nonForeignClassifierIsNotConsultedForOtherProducersArtifacts() {
        Artifact javaClass = artifact("java.class:com.acme.Plain", "java.class", "java-source");
        RetrievalPlugin javaSource = plugin("java-source", false, List.of(
                foreignClassifier("java-role", false, c -> RoleClassificationResult.noRole("java-role"))));
        // A NON-foreign classifier in another plugin must NOT run on java-source's artifact.
        RetrievalPlugin springBeans = plugin("spring-beans", false, List.of(
                foreignClassifier("spring-mvc", false, c ->
                        RoleClassificationResult.role("spring-mvc", ArchitecturalRole.CONTROLLER))));

        RoleAssignmentService.Result result = service.assign(profile(), "gen-1",
                List.of(javaSource, springBeans), List.of(javaClass), List.of());

        assertThat(result.artifacts().getFirst().fields())
                .containsEntry(ArchitecturalRole.FIELD, ArchitecturalRole.UNKNOWN);
    }

    @Test
    void crossPluginConflictResolvesByPrecedenceNotAmbiguous() {
        Artifact javaClass = artifact("java.class:com.acme.SecuredServlet", "java.class", "java-source");
        // java-source (producer) says ENTRY (servlet base type); spring-security (foreign) says SECURITY.
        RetrievalPlugin javaSource = plugin("java-source", false, List.of(
                foreignClassifier("java-role", false, c ->
                        RoleClassificationResult.role("java-role", ArchitecturalRole.ENTRY, "servlet"))));
        RetrievalPlugin springSecurity = plugin("spring-security", true, List.of(
                foreignClassifier("sec-role", true, c ->
                        RoleClassificationResult.role("sec-role", ArchitecturalRole.SECURITY, "security filter"))));

        RoleAssignmentService.Result result = service.assign(profile(), "gen-1",
                List.of(javaSource, springSecurity), List.of(javaClass), List.of());

        // security outranks entry → SECURITY; NO ambiguous diagnostic.
        assertThat(result.artifacts().getFirst().fields())
                .containsEntry(ArchitecturalRole.FIELD, ArchitecturalRole.SECURITY);
        assertThat(result.diagnostics()).isEmpty();
    }

    @Test
    void foreignClassifierFailureIsIgnoredAndDoesNotCorruptProducerDiagnostics() {
        Artifact javaClass = artifact("java.class:com.acme.Plain", "java.class", "java-source");
        RetrievalPlugin javaSource = plugin("java-source", false, List.of(
                foreignClassifier("java-role", false, c -> RoleClassificationResult.noRole("java-role"))));
        RetrievalPlugin buggy = plugin("buggy", true, List.of(
                foreignClassifier("boom", true, c -> { throw new IllegalStateException("boom"); })));

        RoleAssignmentService.Result result = service.assign(profile(), "gen-1",
                List.of(javaSource, buggy), List.of(javaClass), List.of());

        // The buggy foreign classifier is ignored; the artifact is a clean unknown (INFO bucket only).
        assertThat(result.artifacts().getFirst().fields())
                .containsEntry(ArchitecturalRole.FIELD, ArchitecturalRole.UNKNOWN);
        assertThat(result.diagnostics()).extracting(d -> d.code())
                .containsExactly(io.effective.retrieval.core.api.model.RoleClassificationDiagnosticCodes.UNKNOWN);
    }

    @Test
    void conflictResolutionIsIndependentOfPluginOrder() {
        Artifact javaClass = artifact("java.class:com.acme.SecuredServlet", "java.class", "java-source");
        RetrievalPlugin javaSource = plugin("java-source", false, List.of(
                foreignClassifier("java-role", false, c ->
                        RoleClassificationResult.role("java-role", ArchitecturalRole.ENTRY))));
        RetrievalPlugin sec = plugin("spring-security", true, List.of(
                foreignClassifier("sec-role", true, c ->
                        RoleClassificationResult.role("sec-role", ArchitecturalRole.SECURITY))));

        // Either plugin ordering yields SECURITY (precedence is deterministic, not order-dependent).
        assertThat(service.assign(profile(), "g", List.of(javaSource, sec), List.of(javaClass), List.of())
                .artifacts().getFirst().fields().get(ArchitecturalRole.FIELD))
                .isEqualTo(ArchitecturalRole.SECURITY);
        assertThat(service.assign(profile(), "g", List.of(sec, javaSource), List.of(javaClass), List.of())
                .artifacts().getFirst().fields().get(ArchitecturalRole.FIELD))
                .isEqualTo(ArchitecturalRole.SECURITY);
    }

    @Test
    void foreignClassifierIsNotConsultedForItsOwnProducedArtifact() {
        // A foreign classifier that is ALSO the producer runs once (as producer), not twice.
        Artifact own = artifact("spring.bean:x", "spring.bean", "spring-beans");
        RetrievalPlugin springBeans = plugin("spring-beans", true, List.of(
                foreignClassifier("spring-mvc", true, c ->
                        RoleClassificationResult.role("spring-mvc", ArchitecturalRole.CONTROLLER))));

        RoleAssignmentService.Result result = service.assign(profile(), "g",
                List.of(springBeans), List.of(own), List.of());

        assertThat(result.artifacts().getFirst().fields())
                .containsEntry(ArchitecturalRole.FIELD, ArchitecturalRole.CONTROLLER);
        assertThat(result.diagnostics()).isEmpty();
    }

    @Test
    void foreignClassifierWithUndeclaredCustomRoleIsIgnored() {
        // A foreign classifier returning a non-common role it does not declare is best-effort-skipped,
        // never escalated to an INVALID diagnostic against the producing plugin.
        Artifact javaClass = artifact("java.class:com.acme.X", "java.class", "java-source");
        RetrievalPlugin javaSource = plugin("java-source", false, List.of(
                foreignClassifier("java-role", false, c -> RoleClassificationResult.noRole("java-role"))));
        RetrievalPlugin rogue = plugin("rogue", true, List.of(
                foreignClassifier("rogue", true, c -> RoleClassificationResult.role("rogue", "role.custom"))));

        RoleAssignmentService.Result result = service.assign(profile(), "g",
                List.of(javaSource, rogue), List.of(javaClass), List.of());

        assertThat(result.artifacts().getFirst().fields())
                .containsEntry(ArchitecturalRole.FIELD, ArchitecturalRole.UNKNOWN);
        assertThat(result.diagnostics()).extracting(d -> d.code())
                .containsExactly(io.effective.retrieval.core.api.model.RoleClassificationDiagnosticCodes.UNKNOWN);
    }

    @Test
    void multipleForeignPositivesResolveToHighestPrecedence() {
        Artifact javaClass = artifact("java.class:com.acme.X", "java.class", "java-source");
        RetrievalPlugin javaSource = plugin("java-source", false, List.of(
                foreignClassifier("java-role", false, c -> RoleClassificationResult.noRole("java-role"))));
        RetrievalPlugin a = plugin("a", true, List.of(
                foreignClassifier("a", true, c -> RoleClassificationResult.role("a", ArchitecturalRole.SERVICE))));
        RetrievalPlugin b = plugin("b", true, List.of(
                foreignClassifier("b", true, c -> RoleClassificationResult.role("b", ArchitecturalRole.CONTROLLER))));

        RoleAssignmentService.Result result = service.assign(profile(), "g",
                List.of(javaSource, a, b), List.of(javaClass), List.of());

        // controller outranks service.
        assertThat(result.artifacts().getFirst().fields())
                .containsEntry(ArchitecturalRole.FIELD, ArchitecturalRole.CONTROLLER);
    }

    @Test
    void producerPositiveWinsWhenHigherPrecedenceThanForeign() {
        Artifact javaClass = artifact("java.class:com.acme.X", "java.class", "java-source");
        // producer says CONTROLLER; foreign says SERVICE → controller outranks service.
        RetrievalPlugin javaSource = plugin("java-source", false, List.of(
                foreignClassifier("java-role", false, c ->
                        RoleClassificationResult.role("java-role", ArchitecturalRole.CONTROLLER))));
        RetrievalPlugin other = plugin("other", true, List.of(
                foreignClassifier("svc", true, c ->
                        RoleClassificationResult.role("svc", ArchitecturalRole.SERVICE))));

        RoleAssignmentService.Result result = service.assign(profile(), "gen-1",
                List.of(javaSource, other), List.of(javaClass), List.of());

        assertThat(result.artifacts().getFirst().fields())
                .containsEntry(ArchitecturalRole.FIELD, ArchitecturalRole.CONTROLLER);
    }
}
