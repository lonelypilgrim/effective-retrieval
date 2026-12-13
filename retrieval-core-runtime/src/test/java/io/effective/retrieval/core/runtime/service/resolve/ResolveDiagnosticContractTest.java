package io.effective.retrieval.core.runtime.service.resolve;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

/** Feature 292 (T044) — each resolve.* diagnostic on its trigger with exact code + severity. */
class ResolveDiagnosticContractTest {

    @TempDir
    Path projectRoot;

    @Test
    void blankNameEmitsErrorDiagnosticOnly() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, List.of(
                ResolveSymbolTestFixtures.javaClass("java.class:a.A", "A", "a.A")));
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("", null, null));
        assertThat(outcome.diagnostics()).extracting(d -> d.code())
                .containsExactly(ResolveDiagnosticCodes.BLANK_NAME);
        assertThat(outcome.diagnostics().get(0).severity()).isEqualTo(DiagnosticSeverity.ERROR);
    }

    @Test
    void indexUnavailableOnEmptyGeneration() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, List.of());
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("Missing", null, null));
        assertThat(outcome.diagnostics()).extracting(d -> d.code())
                .contains(ResolveDiagnosticCodes.INDEX_UNAVAILABLE);
        assertThat(outcome.diagnostics().stream()
                .filter(d -> ResolveDiagnosticCodes.INDEX_UNAVAILABLE.equals(d.code()))
                .findFirst().orElseThrow().severity()).isEqualTo(DiagnosticSeverity.WARN);
    }

    @Test
    void noMatchWhenIndexedButSymbolAbsent() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, List.of(
                ResolveSymbolTestFixtures.javaClass("java.class:a.A", "A", "a.A")));
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("Zzz", null, null));
        assertThat(outcome.variant()).isEqualTo(ResolveSymbolOutcome.Variant.NONE);
        assertThat(outcome.diagnostics()).extracting(d -> d.code())
                .contains(ResolveDiagnosticCodes.NO_MATCH);
        assertThat(outcome.diagnostics().stream()
                .filter(d -> ResolveDiagnosticCodes.NO_MATCH.equals(d.code()))
                .findFirst().orElseThrow().severity()).isEqualTo(DiagnosticSeverity.INFO);
    }

    @Test
    void limitClampedToDefaultWhenZeroRequested() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, List.of(
                ResolveSymbolTestFixtures.javaClass("java.class:a.A", "A", "a.A")));
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("A", null, 0));
        assertThat(outcome.diagnostics()).extracting(d -> d.code())
                .contains(ResolveDiagnosticCodes.LIMIT_CLAMPED);
        assertThat(outcome.diagnostics().stream()
                .filter(d -> ResolveDiagnosticCodes.LIMIT_CLAMPED.equals(d.code()))
                .findFirst().orElseThrow().details())
                .containsEntry("requested", "0")
                .containsEntry("applied", String.valueOf(ResolveSymbolRequest.DEFAULT_LIMIT));
    }

    @Test
    void limitClampedToMaxWhenAboveCeiling() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, List.of(
                ResolveSymbolTestFixtures.javaClass("java.class:a.A", "A", "a.A")));
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("A", null, 99));
        assertThat(outcome.diagnostics()).extracting(d -> d.code())
                .contains(ResolveDiagnosticCodes.LIMIT_CLAMPED);
        assertThat(outcome.diagnostics().stream()
                .filter(d -> ResolveDiagnosticCodes.LIMIT_CLAMPED.equals(d.code()))
                .findFirst().orElseThrow().details())
                .containsEntry("requested", "99")
                .containsEntry("applied", String.valueOf(ResolveSymbolRequest.MAX_LIMIT));
    }

    @Test
    void invalidKindIsWarnAndDoesNotSuppressHits() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, List.of(
                ResolveSymbolTestFixtures.javaClass("java.class:a.A", "A", "a.A")));
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("A", "phantom.kind", null));
        assertThat(outcome.variant()).isEqualTo(ResolveSymbolOutcome.Variant.UNIQUE);
        assertThat(outcome.diagnostics()).extracting(d -> d.code())
                .contains(ResolveDiagnosticCodes.INVALID_KIND);
        assertThat(outcome.diagnostics().stream()
                .filter(d -> ResolveDiagnosticCodes.INVALID_KIND.equals(d.code()))
                .findFirst().orElseThrow().severity()).isEqualTo(DiagnosticSeverity.WARN);
    }

    @Test
    void recognizedKindHintDoesNotEmitInvalidKind() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, List.of(
                ResolveSymbolTestFixtures.javaClass("java.class:a.A", "A", "a.A")));
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("A", "java.class", null));
        assertThat(outcome.diagnostics()).extracting(d -> d.code())
                .doesNotContain(ResolveDiagnosticCodes.INVALID_KIND);
        assertThat(outcome.unique().kind()).isEqualTo("java.class");
    }

    @Test
    void malformedClassifierInputEmitsNoMatchNotBlankName() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, List.of(
                ResolveSymbolTestFixtures.javaClass("java.class:a.A", "A", "a.A")));
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("pkg.", null, null));
        assertThat(outcome.diagnostics()).extracting(d -> d.code())
                .contains(ResolveDiagnosticCodes.NO_MATCH)
                .doesNotContain(ResolveDiagnosticCodes.BLANK_NAME);
    }

    @Test
    void unindexedServiceNeverReadsLuceneForBlankName() {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        RetrievalService service = new RetrievalService(null, lucene, null, null, null, projectRoot);
        service.resolveSymbol(new ResolveSymbolRequest("   ", null, null));
        assertThat(lucene.hasIndex()).isFalse();
    }

    @Test
    void combinedInvalidKindAndLimitClampRetainBothDiagnostics() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, List.of(
                ResolveSymbolTestFixtures.javaMethod("java.method:a#m", "m", "a#m", "a"),
                ResolveSymbolTestFixtures.javaMethod("java.method:b#m", "m", "b#m", "b")));
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("m", "missing.kind", -3));
        assertThat(outcome.diagnostics()).extracting(d -> d.code())
                .contains(ResolveDiagnosticCodes.INVALID_KIND, ResolveDiagnosticCodes.LIMIT_CLAMPED);
    }
}
