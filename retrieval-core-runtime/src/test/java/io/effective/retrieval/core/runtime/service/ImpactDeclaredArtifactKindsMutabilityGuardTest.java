package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactResult;
import java.nio.file.Path;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 327 FR-010 — {@code declaredArtifactKinds} must be read through the seam on EVERY call,
 * never captured when {@code ImpactReadModel} is constructed.
 *
 * <h2>Why a second mutability guard exists</h2>
 *
 * Feature 326 found one per-call value on the traverse seam ({@code traceNodeBudget}) and this
 * feature's FR-010 scan of the moved members found a <b>second</b> on impact's:
 * {@code declaredArtifactKinds}, mutated by the public fluent setter
 * {@code withDeclaredArtifactKinds(Set)} at {@code RetrievalService:1435} and read inside the impact
 * comparator at {@code ImpactReadModel:217-218}. It has the identical signature to the budget trap — its only
 * non-production call site applies it at fixture-build time, so <b>no test in the reactor sets it
 * after an {@code impact} call</b> and a construction-time capture would pass the whole suite.
 *
 * <h2>Why the fixture is shaped the way it is (plan D5a)</h2>
 *
 * A guard that cannot tell the two implementations apart is worse than no guard, because it reports
 * success. The vocabulary only changes observable output through {@code KindPriority.tier}
 * ({@code KindPriority:52-60}) — 0 for {@code CODE_KINDS}, <b>2</b> for a non-code kind present in
 * the vocabulary, <b>1</b> otherwise, including for a null vocabulary — and tier is only the
 * SECONDARY key of the impact comparator ({@code hopDistance} → {@code tier} → {@code artifactId},
 * {@code ImpactReadModel:216-219}). So the delta needs all four of:
 *
 * <ol>
 *   <li>two hops at the SAME {@code hopDistance}, or the primary key decides and tier never binds;</li>
 *   <li>one carrying a non-code kind the post-construction call declares (tier 2 live, 1 captured);</li>
 *   <li>the other carrying a non-code kind outside it (tier 1 in both worlds);</li>
 *   <li>artifact ids ordered so the id tie-break disagrees with the tier order.</li>
 * </ol>
 *
 * Drop any one and both implementations emit the same sequence.
 *
 * <p>Expected RED against a construction-time capture — recorded in
 * {@code specs/327-retrieval-service-read/evidence.md}. An assertion never shown to fail is not
 * evidence.
 */
class ImpactDeclaredArtifactKindsMutabilityGuardTest {

    @TempDir
    Path projectRoot;

    @Test
    void aVocabularySetAfterTheFirstImpactReordersTheNextImpact() {
        RetrievalService service = ImpactGuardFixture.origin().kindTierPair().index(projectRoot);

        // FIRST call, with NO vocabulary. Both callers score tier 1, so the artifact-id tie-break
        // decides: "config.property:fixture.aaa" before "custom.widget:fixture.zzz". This is also
        // the call that builds and caches the read model — the moment a buggy implementation would
        // freeze the null vocabulary.
        ImpactResult before = service.impact(ImpactGuardFixture.ORIGIN_ID);
        assertThat(before.impacted()).extracting(ImpactHop::artifactId)
                .as("with no declared vocabulary both hops are tier 1, so ids decide")
                .containsExactly(ImpactGuardFixture.DECLARED_CALLER_ID,
                        ImpactGuardFixture.UNDECLARED_CALLER_ID);

        // Declare the vocabulary AFTER the first call — the ordering no existing test exercises.
        service.withDeclaredArtifactKinds(Set.of(ImpactGuardFixture.DECLARED_KIND));

        ImpactResult after = service.impact(ImpactGuardFixture.ORIGIN_ID);
        assertThat(after.impacted()).extracting(ImpactHop::artifactId)
                .as("declaring config.property promotes that hop to tier 2, so it now sorts AFTER "
                        + "the undeclared tier-1 hop; if this fails, the vocabulary was captured at "
                        + "construction instead of read per call")
                .containsExactly(ImpactGuardFixture.UNDECLARED_CALLER_ID,
                        ImpactGuardFixture.DECLARED_CALLER_ID);
    }

    @Test
    void clearingTheVocabularyAfterAnImpactAlsoTakesEffect() {
        // The mirror direction. A capture refreshed on one transition but not the other would pass
        // the test above; driving both closes that.
        RetrievalService service = ImpactGuardFixture.origin().kindTierPair().index(projectRoot)
                .withDeclaredArtifactKinds(Set.of(ImpactGuardFixture.DECLARED_KIND));

        assertThat(service.impact(ImpactGuardFixture.ORIGIN_ID).impacted())
                .extracting(ImpactHop::artifactId)
                .containsExactly(ImpactGuardFixture.UNDECLARED_CALLER_ID,
                        ImpactGuardFixture.DECLARED_CALLER_ID);

        service.withDeclaredArtifactKinds(null);

        assertThat(service.impact(ImpactGuardFixture.ORIGIN_ID).impacted())
                .extracting(ImpactHop::artifactId)
                .as("clearing the vocabulary drops both hops to tier 1, restoring id order")
                .containsExactly(ImpactGuardFixture.DECLARED_CALLER_ID,
                        ImpactGuardFixture.UNDECLARED_CALLER_ID);
    }

    @Test
    void theTwoHopsSitAtTheSameDistanceSoTheTierKeyIsWhatBinds() {
        // The guard's own negative control: if a future fixture edit put these hops at different
        // distances, hopDistance would decide the order and BOTH assertions above would hold under
        // either implementation — the vacuous-guard failure plan D5a exists to prevent.
        RetrievalService service = ImpactGuardFixture.origin().kindTierPair().index(projectRoot);

        assertThat(service.impact(ImpactGuardFixture.ORIGIN_ID).impacted())
                .extracting(ImpactHop::hopDistance)
                .as("both callers are direct dependents; equal distance is what lets tier bind")
                .containsExactly(1, 1);
    }
}
