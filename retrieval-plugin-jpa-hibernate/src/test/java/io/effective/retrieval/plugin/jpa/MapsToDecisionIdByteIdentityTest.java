package io.effective.retrieval.plugin.jpa;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.version.FrameworkSelectionStore;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 122 T056 [US4]: SC-004 byte-identity (D5). For a SINGLE-OCCURRENCE entity, the {@code maps_to} link's
 * {@code fields["frameworkDecisionId"]} is copied VERBATIM from the stamped entity artifact's
 * {@code frameworkDecisionId} (no second resolution), so the two strings are BYTE-FOR-BYTE identical.
 */
class MapsToDecisionIdByteIdentityTest {

    private static final String FIXTURE = "src/test/resources/fixtures/jakarta-entity";
    private static final String EXPECTED_FILE_ID =
            "jpa-hibernate:jakarta-persistence:persistence-api:file:src/main/java/com/acme/Patient.java";

    @Test
    void mapsToLinkCopiesEntityFrameworkDecisionIdVerbatim() {
        Path project = Paths.get(FIXTURE).toAbsolutePath().normalize();
        ProjectProfile profile = new ProjectProfile("jpa-122-mapsto", project, List.of(), List.of(),
                Map.of(), List.of(), Map.of(), "jpa-122-generation");
        ExtractionContext context = new ExtractionContext(profile, query -> null);
        context.setFrameworkSelectionStore(FrameworkSelectionStore.empty());
        JpaEntityExtractor entityExtractor = new JpaEntityExtractor();
        // Use the context-wired extract path so the entity is stamped with the version fields.
        ArtifactExtractor wired = new JpaHibernateRetrievalPlugin().artifactExtractors().get(0);
        List<Artifact> artifacts = wired.extract(project, context);

        Artifact entity = artifacts.stream().filter(a -> "jpa.entity".equals(a.kind())).findFirst().orElseThrow();
        String entityDecisionId = String.valueOf(entity.fields().get("frameworkDecisionId"));
        assertThat(entityDecisionId).isEqualTo(EXPECTED_FILE_ID);

        // The maps_to link is built from the stamped artifact list.
        List<Link> links = entityExtractor.links(artifacts);
        Link mapsTo = links.stream().filter(l -> "maps_to".equals(l.type())).findFirst().orElseThrow();
        String linkDecisionId = String.valueOf(mapsTo.fields().get("frameworkDecisionId"));

        // Byte-for-byte identical (same reference content; assert exact string equality).
        assertThat(linkDecisionId).isEqualTo(entityDecisionId);
        assertThat(linkDecisionId.equals(entityDecisionId)).isTrue();
    }
}
