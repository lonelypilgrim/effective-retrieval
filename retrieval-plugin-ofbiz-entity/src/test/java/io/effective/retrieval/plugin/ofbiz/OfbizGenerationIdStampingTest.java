package io.effective.retrieval.plugin.ofbiz;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * T100 (RC-004) — the profile's profileHash is stamped as the generationId on every minted artifact
 * and link; an absent/blank hash falls back to the default generation tag.
 */
class OfbizGenerationIdStampingTest {

    @TempDir
    Path projectRoot;

    @Test
    void profileHashIsStampedAsGenerationId() {
        OfbizFixture fixture = OfbizFixture.at(projectRoot)
                .writeResource("golden-entitymodel.xml", "entitydef/entitymodel.xml")
                .writeJava("DelegatorReads");
        ProjectProfile profile = new ProjectProfile("test", projectRoot, List.of(), List.of(),
                java.util.Map.of(), List.of(), java.util.Map.of(), "gen-256-abc");

        ExtractionContext artifactContext = fixture.extractionContext(profile);
        List<Artifact> artifacts =
                new OfbizEntityModelExtractor().extract(projectRoot, artifactContext);
        assertThat(artifacts).filteredOn(a -> "db.table".equals(a.kind()))
                .allSatisfy(a -> assertThat(a.generationId()).isEqualTo("gen-256-abc"));

        LinkContext linkContext = fixture.linkContext(profile, artifacts);
        List<Link> links = new OfbizDelegatorLinkExtractor().extract(linkContext);
        assertThat(links).isNotEmpty();
        assertThat(links).allSatisfy(l -> assertThat(l.generationId()).isEqualTo("gen-256-abc"));
    }

    @Test
    void blankProfileHashFallsBackToTheDefaultGeneration() {
        assertThat(OfbizEntityModelExtractor.generationId(
                new ProjectProfile("test", projectRoot, List.of(), List.of(), java.util.Map.of(),
                        List.of(), java.util.Map.of(), "")))
                .isEqualTo("artifacts-1");
    }
}
