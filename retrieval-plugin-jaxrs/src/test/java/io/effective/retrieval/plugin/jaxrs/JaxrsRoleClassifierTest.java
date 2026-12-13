package io.effective.retrieval.plugin.jaxrs;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.RoleClassificationContext;
import java.util.List;
import java.util.Map;
import io.effective.retrieval.core.api.plugin.RoleClassificationResult;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 350 — the role classifier.
 *
 * <p>This class is load-bearing in a way its size hides: the extractor already stamps
 * {@code architecturalRole} at mint time, but the coordinator's role-assignment pass resets a kind
 * with NO classifier to {@code role.unknown}. Without this class the endpoints would silently
 * disappear from {@code get_architecture}'s entrypoint anchors while every artifact field still read
 * correctly. It was also completely untested until the reactor's class-coverage floor said so.
 */
class JaxrsRoleClassifierTest {

    private final JaxrsRoleClassifier classifier = new JaxrsRoleClassifier();

    private static RoleClassificationContext forArtifact(io.effective.retrieval.core.api.model.Artifact artifact) {
        return new RoleClassificationContext(JaxrsFixtures.profile(java.nio.file.Path.of(".")),
                RoleClassificationContext.ARTIFACT, artifact, null, null, null, "gen-1");
    }

    @Test
    @DisplayName("a jaxrs.endpoint is classified role.entry")
    void aJaxrsEndpointIsClassifiedRoleEntry() {
        RoleClassificationResult result = classifier.classify(
                forArtifact(JaxrsFixtures.endpoint("acme.AccountResource", "list()", "/accounts")));

        assertThat(result.role()).isEqualTo(ArchitecturalRole.ENTRY);
        assertThat(result.classifierId()).isEqualTo("jaxrs-role");
    }

    @Test
    @DisplayName("a jaxrs.application is deliberately given NO role")
    void aJaxrsApplicationIsGivenNoRole() {
        RoleClassificationResult result = classifier.classify(
                forArtifact(JaxrsFixtures.application("acme.Api", "/api")));

        // A deployment prefix is not a handler. Listing it as an entry anchor would put a node with
        // no handler chain into the section agents read as "things you can trace from".
        assertThat(result.role()).isNull();
    }

    @Test
    @DisplayName("a foreign artifact kind is given no role")
    void aForeignArtifactKindIsGivenNoRole() {
        RoleClassificationResult result = classifier.classify(
                forArtifact(JaxrsFixtures.javaMethod("acme.AccountResource", "list()")));

        assertThat(result.role()).isNull();
    }

    @Test
    @DisplayName("a LINK record — where context.artifact() is null — yields no role and does not throw")
    void aLinkRecordYieldsNoRoleAndDoesNotThrow() {
        // RoleClassificationContext requires EXACTLY one of artifact/link, so the null-artifact case
        // is reachable only through the link path — and it is reached, because the classifier is
        // consulted for links too. A NullPointerException here would abort role assignment for the
        // whole run.
        Link link = new Link("l1", "jaxrs.endpoint:acme.R#list()", "java.method:acme.R#list()",
                "jaxrs.endpoint.handled_by", Confidence.EXACT, "handles", Map.of(), "jaxrs", "gen-1",
                List.of(new Evidence("jaxrs", "src/main/java/R.java", 3, 5, "", "bridge",
                        Confidence.EXACT, EvidencePrecision.EXACT_RANGE)));
        RoleClassificationContext context = new RoleClassificationContext(
                JaxrsFixtures.profile(java.nio.file.Path.of(".")), RoleClassificationContext.LINK,
                null, link, null, null, "gen-1");

        assertThat(classifier.classify(context).role()).isNull();
    }

    @Test
    @DisplayName("the classifier declares the role it can produce")
    void theClassifierDeclaresTheRoleItCanProduce() {
        assertThat(classifier.supportedRoles()).containsExactly(ArchitecturalRole.ENTRY);
        assertThat(classifier.id()).isEqualTo("jaxrs-role");
    }
}
