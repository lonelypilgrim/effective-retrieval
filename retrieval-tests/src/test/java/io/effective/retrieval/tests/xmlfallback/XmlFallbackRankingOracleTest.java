package io.effective.retrieval.tests.xmlfallback;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.plugin.properties.PropertiesArtifactExtractor;
import io.effective.retrieval.plugin.xmlfallback.XmlFallbackArtifactExtractor;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Feature 294 (T030/SC-006) — searchableText oracle + confidence-band rank ordering. */
class XmlFallbackRankingOracleTest {

    @TempDir
    Path projectRoot;

    private RetrievalService service;

    @BeforeEach
    void setUp() throws Exception {
        XmlFallbackIntegrationFixture.copyClasspathResource(projectRoot,
                "xmlfallback/ranking/app.properties", "src/main/resources/app.properties");
        XmlFallbackIntegrationFixture.copyClasspathResource(projectRoot,
                "xmlfallback/ranking/fallback.xml", "config/fallback.xml");
        service = XmlFallbackIntegrationFixture.indexWithXmlFallback(projectRoot,
                List.of("**/fallback.xml"));
    }

    @Test
    void exactPropertyRanksAboveHeuristicXmlElement() {
        Artifact property = new PropertiesArtifactExtractor().extract(projectRoot, null).stream()
                .filter(a -> "config.property:zxqfoo".equals(a.id())).findFirst().orElseThrow();
        ProjectProfile profile = new ProjectProfile("test", projectRoot, List.of(), List.of(),
                Map.of("xml-fallback", Map.of("files", List.of("**/fallback.xml"))), List.of(), Map.of(),
                "profile-hash");
        Artifact xml = new XmlFallbackArtifactExtractor().extract(projectRoot, profile, p -> true, d -> { })
                .stream().filter(a -> "zxqfoo".equals(a.name())).findFirst().orElseThrow();

        assertThat(property.searchableText()).isEqualTo("zxqfoo zxqfoo");
        assertThat(xml.searchableText()).isEqualTo("zxqfoo zxqfoo");

        AgentNavigationResponse<RankedResult> search = service.searchArtifactsForAgent(
                "zxqfoo", null, null, RetrievalControls.defaults());
        RankedResult exact = search.data().stream()
                .filter(r -> "config.property:zxqfoo".equals(r.artifactId())).findFirst().orElseThrow();
        RankedResult heuristic = search.data().stream()
                .filter(r -> r.artifactId().startsWith("xml.element:")).findFirst().orElseThrow();
        assertThat(exact.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(heuristic.confidence()).isEqualTo(Confidence.HEURISTIC);
        assertThat(exact.rank()).isLessThan(heuristic.rank());
    }
}
