package io.effective.retrieval.core.runtime.service.search;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolOutcome;
import io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolRequest;
import io.effective.retrieval.core.runtime.service.resolve.ResolvedRef;
import io.effective.retrieval.core.runtime.service.search.SubjectSeedResolver.ResolvedSubject;
import io.effective.retrieval.core.runtime.service.search.SubjectSeedResolver.Resolution;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 402 (FR-004a): every resolved subject carries the resolve-outcome variant it was accepted under,
 * so the anchor hint and the slice readout can attribute a promotion to a UNIQUE name or to a 2–5-way
 * CANDIDATES name. The resolver's retention and order are untouched: {@code AGGREGATE_ORDER} still sorts
 * by confidence then id, and dedup is still by artifact id.
 */
class SubjectSeedResolverResolutionTest {

    @Test
    void aUniqueOutcomeStampsUnique() {
        FakeResolver fake = new FakeResolver();
        fake.unique("Orchestrator", "java.class:Orchestrator");

        List<ResolvedSubject> subjects = new SubjectSeedResolver(fake).resolve("lost Orchestrator").subjects();

        assertThat(subjects).extracting(ResolvedSubject::artifactId).containsExactly("java.class:Orchestrator");
        assertThat(subjects.get(0).resolution()).isEqualTo(Resolution.UNIQUE);
    }

    @Test
    void aTwoCandidateOutcomeStampsCandidatesOnBoth() {
        FakeResolver fake = new FakeResolver();
        fake.candidates("Widget", ref("java.class:com.a.Widget"), ref("java.class:com.b.Widget"));

        List<ResolvedSubject> subjects = new SubjectSeedResolver(fake).resolve("lost Widget").subjects();

        assertThat(subjects).extracting(ResolvedSubject::artifactId)
                .containsExactly("java.class:com.a.Widget", "java.class:com.b.Widget");
        assertThat(subjects).extracting(ResolvedSubject::resolution)
                .containsExactly(Resolution.CANDIDATES, Resolution.CANDIDATES);
    }

    @Test
    void anIdReachedUniqueByOneTokenAndAsACandidateByAnotherRecordsTheStrongest() {
        FakeResolver fake = new FakeResolver();
        // "Widget" resolves to two candidates; "com.a.Widget" resolves the first of them uniquely. The
        // candidates token sorts first (same confidence, and the aggregate order is confidence desc then
        // id asc, so the retained entry for com.a.Widget would otherwise be the CANDIDATES one).
        fake.candidates("Widget", ref("java.class:com.a.Widget"), ref("java.class:com.b.Widget"));
        fake.unique("com.a.Widget", "java.class:com.a.Widget");

        List<ResolvedSubject> subjects = new SubjectSeedResolver(fake).resolve("Widget com.a.Widget").subjects();

        assertThat(subjects).extracting(ResolvedSubject::artifactId)
                .as("retention and order are unchanged — one slot per id, confidence then id")
                .containsExactly("java.class:com.a.Widget", "java.class:com.b.Widget");
        assertThat(subjects.get(0).resolution()).isEqualTo(Resolution.UNIQUE);
        assertThat(subjects.get(1).resolution()).isEqualTo(Resolution.CANDIDATES);
    }

    @Test
    void theCanonicalConstructorRejectsANullResolutionRatherThanCoercingIt() {
        // A null resolution used to be coerced to UNIQUE, so a producer that forgot to stamp one would have
        // been attributed as UNIQUE in every applied hint's servedResolutions.
        org.assertj.core.api.Assertions.assertThatNullPointerException()
                .isThrownBy(() -> new ResolvedSubject("java.class:X", "java.class", "X", Confidence.EXACT, null))
                .withMessage("resolution");
    }

    @Test
    void theFourArgConstructorDefaultsToUniqueForTheExistingCallSites() {
        ResolvedSubject legacy = new ResolvedSubject("java.class:X", "java.class", "X", Confidence.EXACT);
        assertThat(legacy.resolution()).isEqualTo(Resolution.UNIQUE);
        assertThat(legacy).isEqualTo(new ResolvedSubject("java.class:X", "java.class", "X", Confidence.EXACT,
                Resolution.UNIQUE));
    }

    private static ResolvedRef ref(String artifactId) {
        String kind = artifactId.substring(0, artifactId.indexOf(':'));
        String name = artifactId.substring(artifactId.lastIndexOf('.') + 1);
        return new ResolvedRef(artifactId, kind, name, artifactId.substring(artifactId.indexOf(':') + 1),
                Confidence.EXACT, List.of(), "src/" + name + ".java", 1);
    }

    private static final class FakeResolver implements SubjectSeedResolver.SymbolResolver {
        private final Map<String, ResolveSymbolOutcome> byName = new LinkedHashMap<>();

        void unique(String name, String artifactId) {
            byName.put(name, ResolveSymbolOutcome.unique(ref(artifactId), "g1",
                    GenerationFreshnessState.CURRENT, List.of()));
        }

        void candidates(String name, ResolvedRef... refs) {
            byName.put(name, ResolveSymbolOutcome.candidates(List.of(refs), 0, "g1",
                    GenerationFreshnessState.CURRENT, List.of()));
        }

        @Override
        public ResolveSymbolOutcome resolve(ResolveSymbolRequest request) {
            ResolveSymbolOutcome outcome = byName.get(request.name());
            return outcome != null ? outcome
                    : ResolveSymbolOutcome.none("g1", GenerationFreshnessState.CURRENT, List.of());
        }
    }
}
