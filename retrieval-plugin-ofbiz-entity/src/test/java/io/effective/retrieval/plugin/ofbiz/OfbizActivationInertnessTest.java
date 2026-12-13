package io.effective.retrieval.plugin.ofbiz;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * T090 (US1, FR-011/SC-008) — a corpus WITH delegator literals but NO entitymodel*.xml → exactly
 * 0 artifacts, 0 links, 0 diagnostics, asserted INDEPENDENTLY at the artifact extractor (empty
 * discovery → pre-scan skipped) AND the link extractor (empty discovery → AST walk skipped).
 */
class OfbizActivationInertnessTest {

    @TempDir
    Path projectRoot;

    @Test
    void bothPhasesAreInertWithoutAnEntitymodel() {
        // delegator literals present, but NO entitymodel*.xml anywhere.
        OfbizFixture fixture = OfbizFixture.at(projectRoot)
                .writeJava("NoModelButCalls");

        ExtractionContext artifactContext = fixture.extractionContext();
        List<Artifact> artifacts = new OfbizEntityModelExtractor().extract(projectRoot, artifactContext);
        assertThat(artifacts).isEmpty();
        assertThat(artifactContext.diagnostics()).isEmpty();
        assertThat(artifactContext.diagnosticSummaries()).isEmpty();

        LinkContext linkContext = fixture.linkContext(List.of());
        List<Link> links = new OfbizDelegatorLinkExtractor().extract(linkContext);
        assertThat(links).isEmpty();
        assertThat(linkContext.diagnostics()).isEmpty();
        assertThat(linkContext.diagnosticSummaries()).isEmpty();
    }
}
