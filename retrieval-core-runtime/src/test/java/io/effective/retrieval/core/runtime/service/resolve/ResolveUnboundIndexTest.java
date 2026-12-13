package io.effective.retrieval.core.runtime.service.resolve;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolOutcome.Variant;
import org.junit.jupiter.api.Test;

/**
 * Feature 319 (ROADMAP #85) — symbol resolution against an UNBOUND project must answer, not throw.
 *
 * <p>Found by this feature's blast-radius census rather than reasoned about. Flipping {@code
 * subjectSeed} to default-ON put every {@code search_artifacts} call onto the resolver, including
 * calls made before a project is bound, and {@code McpStoredIndexRestartTest} came back with
 *
 * <pre>Cannot invoke "LuceneArtifactSearch.hasIndex()" because "this.artifactSearch" is null</pre>
 *
 * <p>The null field is not new and neither is the missing guard — {@code resolve_symbol} would have
 * thrown the same NPE on an unbound project before this feature existed. The default flip only made
 * the path reachable from the surface agents actually use, which is why this is repaired rather than
 * re-baselined: re-baselining it would have shipped a crash.
 *
 * <p>The chosen behaviour is the one the class already has for the adjacent case. "No index object
 * at all" and "an index object with no index in it" are the same answer to a caller — there is
 * nothing to resolve against — so both return {@link Variant#NONE} carrying
 * {@link ResolveDiagnosticCodes#INDEX_UNAVAILABLE}. Inventing a second, distinct code for the null
 * case would ask every consumer to learn a distinction that makes no difference to what they can do
 * next.
 */
class ResolveUnboundIndexTest {

    /** The service as {@code RetrievalService} builds it when no project has been bound yet. */
    private ResolveSymbolService unbound() {
        return new ResolveSymbolService(null);
    }

    @Test
    void resolvingAgainstAnUnboundIndexDoesNotThrow() {
        assertThatCode(() -> unbound().resolve(
                new ResolveSymbolRequest("PatientService", null, null),
                "not-indexed", GenerationFreshnessState.NOT_INDEXED))
                .doesNotThrowAnyException();
    }

    @Test
    void resolvingAgainstAnUnboundIndexReportsIndexUnavailableAndResolvesNothing() {
        ResolveSymbolOutcome outcome = unbound().resolve(
                new ResolveSymbolRequest("PatientService", null, null),
                "not-indexed", GenerationFreshnessState.NOT_INDEXED);

        assertThat(outcome.variant()).isEqualTo(Variant.NONE);
        assertThat(outcome.unique()).isNull();
        assertThat(outcome.candidates()).isEmpty();
        assertThat(outcome.diagnostics()).extracting(d -> d.code())
                .containsExactly(ResolveDiagnosticCodes.INDEX_UNAVAILABLE);
        assertThat(outcome.generationId()).isEqualTo("not-indexed");
        assertThat(outcome.freshness()).isEqualTo(GenerationFreshnessState.NOT_INDEXED);
    }

    @Test
    void theBlankNameRefusalStillTakesPrecedenceOverTheUnboundIndex() {
        // Ordering matters and is not arbitrary: a blank name is a REQUEST defect and stays the
        // caller's answer whether or not an index exists. Reporting `index_unavailable` for it would
        // send someone to check their configuration over a typo.
        ResolveSymbolOutcome outcome = unbound().resolve(
                new ResolveSymbolRequest("   ", null, null),
                "not-indexed", GenerationFreshnessState.NOT_INDEXED);

        assertThat(outcome.diagnostics()).extracting(d -> d.code())
                .doesNotContain(ResolveDiagnosticCodes.INDEX_UNAVAILABLE);
    }
}
