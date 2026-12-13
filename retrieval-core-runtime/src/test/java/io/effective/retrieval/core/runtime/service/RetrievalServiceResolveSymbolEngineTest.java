package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.runtime.service.resolve.ResolveDiagnosticCodes;
import io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolOutcome;
import io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolRequest;
import io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolTestFixtures;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

/** Feature 292 (T007) — resolveSymbol engine guards, clamp, ordering, diagnostics. */
class RetrievalServiceResolveSymbolEngineTest {

    @TempDir
    Path projectRoot;

    @Test
    void blankNameRejectsWithoutIndexRead() {
        LuceneArtifactSearch spy = new LuceneArtifactSearch();
        RetrievalService service = new RetrievalService(null, spy, null, null, null, projectRoot);
        ResolveSymbolOutcome outcome = service.resolveSymbol(new ResolveSymbolRequest("   ", null, null));
        assertThat(outcome.diagnostics()).extracting(d -> d.code())
                .contains(ResolveDiagnosticCodes.BLANK_NAME);
        assertThat(spy.hasIndex()).isFalse();
    }

    @Test
    void emptyIndexReturnsNoneWithIndexUnavailable() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, List.of());
        ResolveSymbolOutcome outcome = service.resolveSymbol(new ResolveSymbolRequest("Foo", null, null));
        assertThat(outcome.variant()).isEqualTo(ResolveSymbolOutcome.Variant.NONE);
        assertThat(outcome.diagnostics()).extracting(d -> d.code())
                .contains(ResolveDiagnosticCodes.INDEX_UNAVAILABLE);
    }

    @Test
    void limitClampDiagnostics() {
        var artifacts = List.of(ResolveSymbolTestFixtures.javaClass("java.class:a.A", "A", "a.A"));
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, artifacts);
        assertThat(service.resolveSymbol(new ResolveSymbolRequest("A", null, 0)).diagnostics())
                .extracting(d -> d.code()).contains(ResolveDiagnosticCodes.LIMIT_CLAMPED);
        assertThat(service.resolveSymbol(new ResolveSymbolRequest("A", null, 100)).diagnostics())
                .extracting(d -> d.code()).contains(ResolveDiagnosticCodes.LIMIT_CLAMPED);
        assertThat(service.resolveSymbol(new ResolveSymbolRequest("A", null, 5)).diagnostics())
                .extracting(d -> d.code()).doesNotContain(ResolveDiagnosticCodes.LIMIT_CLAMPED);
    }

    @Test
    void unrecognizedKindAdvisoryNeverEmpties() {
        var artifacts = List.of(ResolveSymbolTestFixtures.javaClass("java.class:a.A", "A", "a.A"));
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, artifacts);
        ResolveSymbolOutcome outcome = service.resolveSymbol(
                new ResolveSymbolRequest("A", "not.a.real.kind", null));
        assertThat(outcome.diagnostics()).extracting(d -> d.code())
                .contains(ResolveDiagnosticCodes.INVALID_KIND);
        assertThat(outcome.variant()).isEqualTo(ResolveSymbolOutcome.Variant.UNIQUE);
    }

    @Test
    void orderingOracleUsesQualifiedNameNullsLastThenArtifactId() {
        var artifacts = List.of(
                ResolveSymbolTestFixtures.javaMethod("java.method:z#m", "m", "z#m", "z"),
                ResolveSymbolTestFixtures.javaMethod("java.method:a#m", "m", null, "a"),
                ResolveSymbolTestFixtures.javaMethod("java.method:b#m", "m", "b.b#m", "b"));
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, artifacts);
        ResolveSymbolOutcome outcome = service.resolveSymbol(new ResolveSymbolRequest("m", null, 10));
        assertThat(outcome.candidates()).extracting(r -> r.artifactId()).containsExactly(
                "java.method:b#m", "java.method:z#m", "java.method:a#m");
    }

    @Test
    void uniqueRowHasExactConfidence() {
        var artifacts = List.of(ResolveSymbolTestFixtures.javaClass("java.class:a.A", "A", "a.A"));
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, artifacts);
        assertThat(service.resolveSymbol(new ResolveSymbolRequest("A", null, null)).unique().confidence())
                .isEqualTo(Confidence.EXACT);
    }
}
