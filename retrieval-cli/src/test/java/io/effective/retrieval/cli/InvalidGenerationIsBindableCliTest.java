package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.index.CoverageFixtures;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 345 (final-review C1) — an {@code INVALID} generation MUST be bindable.
 *
 * <p>The regression this pins was measured on the shipped distribution jar, not read off a diff: a tree
 * that indexes to {@code INVALID} reported {@code INVALID} from {@code index} and from
 * {@code manage_project_index action=inspect}, and then {@code switch-project} / {@code action=bind}
 * answered {@code NOT_INDEXED} with <i>"No FRESH on-disk index exists … Index this project before
 * switching to it."</i> With nothing bound, every read surface — {@code traverse}, {@code impact},
 * {@code get_test_coverage} — reported the project as not indexed. The generation this feature exists to
 * DESCRIBE became the one generation an agent could not reach.
 *
 * <p>The cause was one predicate: {@code !"FRESH".equals(loaded.freshness())} in
 * {@code RetrievalCliFacade.switchProject} and {@code McpRetrievalFacade.switchProject}. FR-032's rule is
 * publish-with-a-label rather than refuse, and SC-001/SC-008 require the aggregate on EVERY surface.
 *
 * <p>Both cells run through {@code withRuntimeFactory} — the production wiring. The embedded
 * single-service constructor has no per-root binding machinery and short-circuits {@code switchProject}
 * before the gate, so a test built on it could not have observed this at all.
 */
class InvalidGenerationIsBindableCliTest {

    private static final String ALPHA = "coverage-alpha";

    private static RetrievalCliFacade wiredFacade() {
        return RetrievalCliFacade.withRuntimeFactory(RetrievalRuntimeFactory.withPlugins(
                List.of(CoverageFixtures.readingFrom(ALPHA, List.of("*.java"), "src/main/java"))));
    }

    @Test
    void switchProjectBindsAGenerationTheCoverageVerdictDemoted(@TempDir Path projectRoot) {
        // The whole-index-zero fixture: files the extractor's declared domain matches, zero artifacts.
        CoverageFixtures.copyFixture("whole-index-zero", projectRoot);
        RetrievalStatus indexed = wiredFacade().index(projectRoot);
        assertThat(indexed.freshness())
                .as("precondition: this tree indexes to INVALID (the demotion under test)")
                .isEqualTo("INVALID");

        // A SEPARATE facade, so the binding is genuinely established from disk rather than inherited.
        RetrievalStatus bound = wiredFacade().switchProject(projectRoot);

        assertThat(bound.freshness())
                .as("an INVALID generation opened, loaded and is readable; refusing to bind it makes "
                        + "every read surface answer not_indexed about an indexed project")
                .isEqualTo("INVALID");
        assertThat(bound.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain(IndexDiagnosticCodes.SWITCH_FAILED);
        assertThat(bound.artifactGenerationId()).isEqualTo(indexed.artifactGenerationId());
        // The bind carries the verdict through rather than flattening it (FR-038): the demotion is still
        // reported, it just no longer costs the agent the binding.
        assertThat(bound.diagnostics()).extracting(Diagnostic::code)
                .contains(IndexDiagnosticCodes.COVERAGE_VIOLATION);
    }

    @Test
    void switchProjectStillRefusesARootWithNoIndexAtAll(@TempDir Path empty) {
        // The control that keeps the widening honest. "Bind anything" would pass the cell above while
        // binding roots that cannot be read; the gate must still refuse a genuinely unusable one.
        RetrievalStatus refused = wiredFacade().switchProject(empty);

        assertThat(refused.freshness()).isEqualTo("NOT_INDEXED");
        assertThat(refused.diagnostics()).extracting(Diagnostic::code)
                .contains(IndexDiagnosticCodes.SWITCH_FAILED);
    }

    @Test
    void aBoundInvalidGenerationIsActuallyREADABLE(@TempDir Path projectRoot) {
        // The claim under test is not "the status string changed" — it is that the generation an agent
        // now binds can be served from. A bind that reported INVALID and then served nothing would
        // satisfy SC-001 and still leave US4 unreachable.
        CoverageFixtures.copyFixture("whole-index-zero", projectRoot);
        wiredFacade().index(projectRoot);

        RetrievalCliFacade reader = wiredFacade();
        RetrievalStatus bound = reader.switchProject(projectRoot);
        assertThat(bound.freshness()).isEqualTo("INVALID");

        RetrievalStatus afterBinding = reader.status();
        assertThat(afterBinding.freshness())
                .as("the ACTIVE read root is the bound project, so status() reports its generation")
                .isEqualTo("INVALID");
        assertThat(afterBinding.artifactGenerationId()).isEqualTo(bound.artifactGenerationId());
    }
}
