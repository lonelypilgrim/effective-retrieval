package io.effective.retrieval.index.lucene;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ConfigPropertyRoles;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.structural.Cardinality;
import io.effective.retrieval.core.api.model.structural.MatchStyle;
import io.effective.retrieval.core.api.model.structural.StructuralAttribute;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Feature 296: Lucene read-back of stored {@code attr.role} onto {@link RankedResult#role()}. */
class RankedResultRoleReadbackTest {

    private static final Map<String, List<StructuralAttribute>> PROJECTION = Map.of(
            "config.property", List.of(
                    new StructuralAttribute("config.property", "role", Cardinality.SINGLE, MatchStyle.GLOB,
                            Confidence.HEURISTIC)));

    @Test
    void configPropertyWithStoredRoleSurfacesOnRankedResult() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.setStructuralAttributeProjection(PROJECTION);
        Evidence ev = new Evidence("properties", "messages.properties", null, null, "s", "r",
                Confidence.HEURISTIC);
        Artifact artifact = new Artifact("config.property:GUI_SQLCONSOLE_ADMIN", "config.property", "core",
                "GUI_SQLCONSOLE_ADMIN", "GUI_SQLCONSOLE_ADMIN", "summary",
                "GUI SQL console admin message bundle key",
                "messages.properties", Map.of("role", ConfigPropertyRoles.MESSAGE_BUNDLE), "properties",
                "gen-296", List.of(ev));
        search.index(List.of(artifact), "gen-296");

        List<RankedResult> results = search.search("GUI SQLCONSOLE", null, null,
                LuceneArtifactSearchFixtures.DEFAULT_CONTROLS);

        assertThat(results).hasSize(1);
        assertThat(results.getFirst().role()).isEqualTo(ConfigPropertyRoles.MESSAGE_BUNDLE);
        assertThat(results.getFirst().kind()).isEqualTo("config.property");
    }

    @Test
    void artifactWithoutStoredRoleYieldsNullRole() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.setStructuralAttributeProjection(PROJECTION);
        Evidence ev = new Evidence("properties", "app.properties", null, null, "s", "r", Confidence.EXACT);
        Artifact artifact = new Artifact("config.property:server.port", "config.property", "core",
                "server.port", "server.port", "summary", "server port runtime config",
                "app.properties", Map.of(), "properties", "gen-296", List.of(ev));
        search.index(List.of(artifact), "gen-296");

        List<RankedResult> results = search.search("server port", null, null,
                LuceneArtifactSearchFixtures.DEFAULT_CONTROLS);

        assertThat(results).hasSize(1);
        assertThat(results.getFirst().role()).isNull();
    }
}
