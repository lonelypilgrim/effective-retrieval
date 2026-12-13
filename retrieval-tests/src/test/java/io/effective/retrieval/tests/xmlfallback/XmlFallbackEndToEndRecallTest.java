package io.effective.retrieval.tests.xmlfallback;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SourceLocation;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate.And;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate.Leaf;
import io.effective.retrieval.core.api.model.structural.StructuralSearchRequest;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Feature 294 (T029/SC-002) — end-to-end recall on opencms/gwt/tld fixtures. */
class XmlFallbackEndToEndRecallTest {

    private static final String SECRET = "s3cr3t";

    @TempDir
    Path projectRoot;

    private RetrievalService service;

    @BeforeEach
    void setUp() throws Exception {
        XmlFallbackIntegrationFixture.copyClasspathResource(projectRoot,
                "xmlfallback/opencms-system.xml", "config/opencms-system.xml");
        XmlFallbackIntegrationFixture.copyClasspathResource(projectRoot,
                "xmlfallback/widgetset.gwt.xml", "config/widgetset.gwt.xml");
        XmlFallbackIntegrationFixture.copyClasspathResource(projectRoot,
                "xmlfallback/taglib.tld", "config/taglib.tld");
        service = XmlFallbackIntegrationFixture.indexWithXmlFallback(projectRoot, List.of("**/*"));
    }

    @Test
    void opencmsTargetsRecallViaSearchAndStructural() {
        assertRecall(new RecallTarget(
                "passwordhandler", "passwordhandler",
                "xml.element:config/opencms-system.xml#/opencms/system/passwordhandler[1]", 4, 8));
        assertRecall(new RecallTarget(
                "loginmanager", "loginmanager",
                "xml.element:config/opencms-system.xml#/opencms/system/loginmanager[1]", 9, 9));
        assertRecall(new RecallTarget(
                "scrypt", "digest",
                "xml.element:config/opencms-system.xml#/opencms/system/passwordhandler/digests/digest[1]",
                6, 6));
    }

    @Test
    void gwtAndTldTargetsRecallViaSearchAndStructural() {
        assertRecall(new RecallTarget(
                "set-property", "set-property",
                "xml.element:config/widgetset.gwt.xml#/module/set-property[1]", 3, 3));
        assertRecall(new RecallTarget(
                "tag-class", "tag-class",
                "xml.element:config/taglib.tld#/taglib/tag/tag-class[1]", 4, 4));
        assertRecall(new RecallTarget(
                "taglib", "taglib",
                "xml.element:config/taglib.tld#/taglib[1]", 2, 6));
    }

    private void assertRecall(RecallTarget target) {
        AgentNavigationResponse<RankedResult> search = service.searchArtifactsForAgent(
                target.searchTerm(), "xml.element", null, RetrievalControls.defaults());
        RankedResult searchHit = search.data().stream()
                .filter(r -> target.expectedArtifactId().equals(r.artifactId()))
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "search_artifacts(%s) must return %s".formatted(
                                target.searchTerm(), target.expectedArtifactId())));
        assertRankedRecallOracle(searchHit, target);

        AgentNavigationResponse<RankedResult> structural = service.structuralSearch(new StructuralSearchRequest(
                new And(List.of(new Leaf("kind", "xml.element"), new Leaf("tag", target.structuralTag())))));
        RankedResult structuralHit = structural.data().stream()
                .filter(r -> target.expectedArtifactId().equals(r.artifactId()))
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "structural_search(tag=%s) must return %s".formatted(
                                target.structuralTag(), target.expectedArtifactId())));
        assertRankedRecallOracle(structuralHit, target);
    }

    private void assertRankedRecallOracle(RankedResult hit, RecallTarget target) {
        assertThat(hit.artifactId()).isEqualTo(target.expectedArtifactId());
        assertThat(hit.name()).isEqualTo(target.structuralTag());
        assertThat(hit.confidence()).isEqualTo(Confidence.HEURISTIC);
        assertThat(hit.kind()).isEqualTo("xml.element");
        SourceLocation location = hit.location();
        assertThat(location).isNotNull();
        assertThat(location.startLine()).isEqualTo(target.startLine());
        assertThat(location.endLine()).isEqualTo(target.endLine());
        assertRedactionSafe(ResponseJson.toJson(hit));
    }

    private static void assertRedactionSafe(String payload) {
        assertThat(payload).doesNotContain(SECRET);
    }

    private record RecallTarget(
            String searchTerm,
            String structuralTag,
            String expectedArtifactId,
            int startLine,
            int endLine) {
    }
}
