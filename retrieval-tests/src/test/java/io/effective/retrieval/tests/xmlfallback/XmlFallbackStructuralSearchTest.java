package io.effective.retrieval.tests.xmlfallback;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate.And;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate.Leaf;
import io.effective.retrieval.core.api.model.structural.StructuralSearchRequest;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Feature 294 (T028/SC-009) — structural filters on xml.element tag and attributeNames. */
class XmlFallbackStructuralSearchTest {

    @TempDir
    Path projectRoot;

    private RetrievalService service;

    @BeforeEach
    void setUp() throws Exception {
        XmlFallbackIntegrationFixture.copyClasspathResource(projectRoot,
                "xmlfallback/opencms-system.xml", "config/opencms-system.xml");
        service = XmlFallbackIntegrationFixture.indexWithXmlFallback(projectRoot,
                List.of("**/opencms-system.xml"));
    }

    @Test
    void tagFilterReturnsLoginmanagerOnly() {
        AgentNavigationResponse<RankedResult> response = service.structuralSearch(new StructuralSearchRequest(
                new And(List.of(new Leaf("kind", "xml.element"), new Leaf("tag", "loginmanager")))));
        assertThat(response.data()).isNotEmpty();
        assertThat(response.data()).allSatisfy(r -> assertThat(r.name()).isEqualTo("loginmanager"));
        assertThat(response.data()).extracting(RankedResult::artifactId)
                .allMatch(id -> id.contains("loginmanager"));
    }

    @Test
    void attributeNamesFilterReturnsClassDeclarersOnly() {
        AgentNavigationResponse<RankedResult> response = service.structuralSearch(new StructuralSearchRequest(
                new And(List.of(new Leaf("kind", "xml.element"), new Leaf("attributeNames", "class")))));
        assertThat(response.data()).isNotEmpty();
        assertThat(response.data()).extracting(RankedResult::name)
                .allSatisfy(name -> assertThat(name).isIn("passwordhandler", "loginmanager"));
    }
}
