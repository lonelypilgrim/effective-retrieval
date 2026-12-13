package io.effective.retrieval.plugin.jpa;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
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
 * 122 T053 [US2]: T-HBM-RELPATH precondition (data-model §13, D6). The
 * {@link HibernateMappingArtifactExtractor}'s emitted {@code jpa.entity} artifact {@code sourceLocation}
 * MUST be a BARE project-relative path — not absolute, not differently-rooted — so it is directly
 * comparable to {@link JpaEntityExtractor}'s relpath under {@code min(relpath)} at cross-id dedup.
 * Without this, the {@code path}-scope conflict id keyed at {@code min(relpath)} would be
 * non-deterministic / non-comparable across the two extractors.
 */
class HbmBareRelpathTest {

    private static final String FIXTURE = "src/test/resources/fixtures/hbm-vs-source";
    private static final String EXPECTED_RELPATH = "src/main/resources/com/acme/Order.hbm.xml";

    @Test
    void hbmEmittedEntitySourceLocationIsBareProjectRelativePath() {
        Path project = Paths.get(FIXTURE).toAbsolutePath().normalize();
        ProjectProfile profile = new ProjectProfile("jpa-122-hbm-relpath", project, List.of(), List.of(),
                Map.of(), List.of(), Map.of(), "jpa-122-generation");
        ExtractionContext context = new ExtractionContext(profile, query -> null);
        context.setFrameworkSelectionStore(FrameworkSelectionStore.empty());
        ArtifactExtractor hbmExtractor = new JpaHibernateRetrievalPlugin().artifactExtractors().get(1);

        Artifact entity = hbmExtractor.extract(project, context).stream()
                .filter(a -> "jpa.entity:com.acme.Order".equals(a.id()))
                .findFirst().orElseThrow();

        String relpath = entity.sourceLocation();
        // Bare: forward-slash, project-relative, no leading slash, no drive/absolute prefix, no "..".
        assertThat(relpath).isEqualTo(EXPECTED_RELPATH);
        assertThat(Path.of(relpath).isAbsolute()).isFalse();
        assertThat(relpath).doesNotStartWith("/").doesNotContain("..").doesNotContain("\\");
        assertThat(relpath).doesNotContain(project.toString());
    }
}
