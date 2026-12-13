package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * Feature 472 FR-003 / FR-004 / FR-005a: a composite query token occurring verbatim in a row's stored
 * {@code searchableText} is BM25 support, in the no-anchor branch only, resolved in one batch.
 */
class Bm25SuppressionPolicyVerbatimTest {

    private static final String LITERAL_QUERY = "c.patient.patientId";

    /** Records every batch it is asked for and answers from a fixed id → text map. */
    private static final class RecordingLookup implements Bm25SuppressionPolicy.LiteralTextLookup {
        final Map<String, String> texts;
        final List<List<String>> calls = new ArrayList<>();

        RecordingLookup(Map<String, String> texts) {
            this.texts = texts;
        }

        @Override
        public Map<String, String> literalTexts(Collection<String> artifactIds) {
            calls.add(List.copyOf(artifactIds));
            Map<String, String> answer = new HashMap<>();
            for (String id : artifactIds) {
                if (texts.containsKey(id)) {
                    answer.put(id, texts.get(id));
                }
            }
            return answer;
        }
    }

    // A name-supported decoy: "patient" is a whole token of its name.
    private static final RankedResult DECOY = bm25("java.method:com.acme.PatientDao#getPatient()", "getPatient",
            "com.acme.PatientDao#getPatient", Confidence.EXACT);
    // The method whose body literal is the query; nothing in its name matches.
    private static final RankedResult TARGET = bm25("java.method:com.acme.HqlQueries#build()", "build",
            "com.acme.HqlQueries#build", Confidence.EXACT);
    // Unsupported either way.
    private static final RankedResult NOISE = bm25("java.method:com.acme.Util#run()", "run",
            "com.acme.Util#run", Confidence.EXACT);

    private static final Map<String, String> TEXTS = Map.of(
            TARGET.artifactId(), "build HqlQueries select c.patient.patientId from Encounter c",
            NOISE.artifactId(), "run Util patient c id");

    @Nested
    @DisplayName("FR-003 kept rows")
    class Kept {

        @Test
        void aVerbatimSupportedRowSurvivesBesideANameSupportedOneInInputOrder() {
            RecordingLookup lookup = new RecordingLookup(TEXTS);

            Bm25SuppressionPolicy.SuppressionResult result = new Bm25SuppressionPolicy(lookup)
                    .apply(List.of(TARGET, NOISE, DECOY), LITERAL_QUERY, false);

            assertThat(result.results()).extracting(RankedResult::artifactId)
                    .containsExactly(TARGET.artifactId(), DECOY.artifactId());
            assertThat(result.results()).extracting(RankedResult::rank).containsExactly(1, 2);
            assertThat(result.results()).extracting(RankedResult::confidence)
                    .containsExactly(Confidence.HEURISTIC, Confidence.HEURISTIC);
            assertThat(result.results()).extracting(RankedResult::matchPhase)
                    .containsExactly(MatchPhase.BM25, MatchPhase.BM25);
            assertThat(result.droppedCount()).isEqualTo(1);
            assertThat(result.suppressed()).isTrue();
            assertThat(result.floored()).isFalse();
        }

        @Test
        void withoutTheLookupTheSameRowIsDropped() {
            // The base behaviour this feature changes, pinned on the same input.
            Bm25SuppressionPolicy.SuppressionResult result = new Bm25SuppressionPolicy()
                    .apply(List.of(TARGET, NOISE, DECOY), LITERAL_QUERY, false);

            assertThat(result.results()).extracting(RankedResult::artifactId).containsExactly(DECOY.artifactId());
            assertThat(result.droppedCount()).isEqualTo(2);
        }

        @Test
        void keepingEveryRowReportsNothingSuppressed() {
            RecordingLookup lookup = new RecordingLookup(TEXTS);

            Bm25SuppressionPolicy.SuppressionResult result = new Bm25SuppressionPolicy(lookup)
                    .apply(List.of(DECOY, TARGET), LITERAL_QUERY, false);

            assertThat(result.results()).extracting(RankedResult::artifactId)
                    .containsExactly(DECOY.artifactId(), TARGET.artifactId());
            assertThat(result.droppedCount()).isZero();
            assertThat(result.suppressed()).isFalse();
        }

        @Test
        void aContentRowKeepsItsPlaceAndRanksStayContiguous() {
            RankedResult content = row("java.method:com.acme.A#c()", "c", "com.acme.A#c", MatchPhase.CONTENT,
                    Confidence.EXACT, "java.method");
            RecordingLookup lookup = new RecordingLookup(TEXTS);

            Bm25SuppressionPolicy.SuppressionResult result = new Bm25SuppressionPolicy(lookup)
                    .apply(List.of(content, NOISE, TARGET), LITERAL_QUERY, false);

            assertThat(result.results()).extracting(RankedResult::artifactId)
                    .containsExactly(content.artifactId(), TARGET.artifactId());
            assertThat(result.results()).extracting(RankedResult::rank).containsExactly(1, 2);
            assertThat(result.results().get(0).confidence()).isEqualTo(Confidence.EXACT);
            assertThat(result.results().get(1).confidence()).isEqualTo(Confidence.HEURISTIC);
        }

        @Test
        void anyOfSeveralCompositeTokensIsEnoughAndMatchingIgnoresCase() {
            RecordingLookup lookup = new RecordingLookup(Map.of(TARGET.artifactId(),
                    "x \"/AUTH/LOGIN\" y"));

            Bm25SuppressionPolicy.SuppressionResult result = new Bm25SuppressionPolicy(lookup)
                    .apply(List.of(TARGET), "no.such9 auth/login", false);

            assertThat(result.results()).extracting(RankedResult::artifactId).containsExactly(TARGET.artifactId());
        }

        @Test
        void aRecallFloorIsNotNeededWhenARowIsVerbatimSupported() {
            RecordingLookup lookup = new RecordingLookup(TEXTS);

            Bm25SuppressionPolicy.SuppressionResult result = new Bm25SuppressionPolicy(lookup)
                    .apply(List.of(NOISE, TARGET), LITERAL_QUERY, false, true);

            assertThat(result.floored()).isFalse();
            assertThat(result.results()).extracting(RankedResult::artifactId).containsExactly(TARGET.artifactId());
            assertThat(result.droppedCount()).isEqualTo(1);
        }

        @Test
        void theRecallFloorStillRebuildsWhenNoRowIsSupported() {
            RecordingLookup lookup = new RecordingLookup(Map.of(NOISE.artifactId(), "nothing here"));

            Bm25SuppressionPolicy.SuppressionResult result = new Bm25SuppressionPolicy(lookup)
                    .apply(List.of(NOISE), LITERAL_QUERY, false, true);

            assertThat(result.floored()).isTrue();
            assertThat(result.results()).extracting(RankedResult::artifactId).containsExactly(NOISE.artifactId());
            assertThat(result.results().get(0).confidence()).isEqualTo(Confidence.HEURISTIC);
        }
    }

    @Nested
    @DisplayName("FR-005a one batch, only rows that need it")
    class Batch {

        @Test
        void theLookupRunsOnceWithExactlyTheRowsTheNameTestWouldDrop() {
            RankedResult table = row("db.table:ENCOUNTER", "ENCOUNTER", "ENCOUNTER", MatchPhase.BM25,
                    Confidence.EXACT, "db.table");
            RankedResult content = row("java.method:com.acme.A#c()", "c", "com.acme.A#c", MatchPhase.CONTENT,
                    Confidence.EXACT, "java.method");
            RecordingLookup lookup = new RecordingLookup(TEXTS);

            new Bm25SuppressionPolicy(lookup)
                    .apply(List.of(DECOY, table, content, TARGET, NOISE), LITERAL_QUERY, false);

            assertThat(lookup.calls).hasSize(1);
            assertThat(lookup.calls.get(0)).containsExactlyInAnyOrder(TARGET.artifactId(), NOISE.artifactId());
        }

        @Test
        void noLookupWhenTheQueryHasNoCompositeToken() {
            RecordingLookup lookup = new RecordingLookup(TEXTS);
            List<RankedResult> input = List.of(TARGET, NOISE, DECOY);

            Bm25SuppressionPolicy.SuppressionResult result = new Bm25SuppressionPolicy(lookup)
                    .apply(input, "patient encounter", false);

            assertThat(lookup.calls).isEmpty();
            assertSameOutcome(result, new Bm25SuppressionPolicy().apply(input, "patient encounter", false));
        }

        @Test
        void noLookupWhenEveryRowIsNameSupported() {
            RecordingLookup lookup = new RecordingLookup(TEXTS);

            new Bm25SuppressionPolicy(lookup).apply(List.of(DECOY), LITERAL_QUERY, false);

            assertThat(lookup.calls).isEmpty();
        }

        @Test
        void noLookupOnAnAnchoredPage() {
            RankedResult exact = row("java.type:com.acme.Patient", "Patient", "com.acme.Patient", MatchPhase.EXACT,
                    Confidence.EXACT, "java.type");
            RecordingLookup lookup = new RecordingLookup(TEXTS);
            List<RankedResult> input = List.of(exact, TARGET, NOISE);

            Bm25SuppressionPolicy.SuppressionResult result = new Bm25SuppressionPolicy(lookup)
                    .apply(input, LITERAL_QUERY, false);

            assertThat(lookup.calls).isEmpty();
            assertSameOutcome(result, new Bm25SuppressionPolicy().apply(input, LITERAL_QUERY, false));
            assertThat(result.results()).hasSize(3);
        }

        @Test
        void noLookupUnderIncludeFuzzyMatches() {
            RecordingLookup lookup = new RecordingLookup(TEXTS);
            List<RankedResult> input = List.of(TARGET, NOISE);

            Bm25SuppressionPolicy.SuppressionResult result = new Bm25SuppressionPolicy(lookup)
                    .apply(input, LITERAL_QUERY, true);

            assertThat(lookup.calls).isEmpty();
            assertThat(result.results()).extracting(RankedResult::artifactId)
                    .containsExactly(TARGET.artifactId(), NOISE.artifactId());
        }

        @Test
        void aNonSuppressibleKindIsNeverLookedUpAndAlwaysKept() {
            RankedResult property = row("config.property:a.b", "a.b", "a.b", MatchPhase.BM25, Confidence.EXACT,
                    "config.property");
            RecordingLookup lookup = new RecordingLookup(TEXTS);

            Bm25SuppressionPolicy.SuppressionResult result = new Bm25SuppressionPolicy(lookup)
                    .apply(List.of(property), LITERAL_QUERY, false);

            assertThat(lookup.calls).isEmpty();
            assertThat(result.results()).extracting(RankedResult::artifactId).containsExactly(property.artifactId());
        }
    }

    @Nested
    @DisplayName("FR-005a unresolvable text is no support")
    class Unresolvable {

        @Test
        void aThrowingLookupBehavesExactlyLikeNoLookup() {
            Bm25SuppressionPolicy.LiteralTextLookup throwing = ids -> {
                throw new IllegalStateException("index gone");
            };
            List<RankedResult> input = List.of(TARGET, NOISE, DECOY);

            Bm25SuppressionPolicy.SuppressionResult result = new Bm25SuppressionPolicy(throwing)
                    .apply(input, LITERAL_QUERY, false);

            assertSameOutcome(result, new Bm25SuppressionPolicy().apply(input, LITERAL_QUERY, false));
            assertThat(result.results()).extracting(RankedResult::artifactId).containsExactly(DECOY.artifactId());
        }

        @Test
        void aMissingIdIsDropped() {
            RecordingLookup lookup = new RecordingLookup(Map.of());

            Bm25SuppressionPolicy.SuppressionResult result = new Bm25SuppressionPolicy(lookup)
                    .apply(List.of(TARGET, DECOY), LITERAL_QUERY, false);

            assertThat(lookup.calls).hasSize(1);
            assertThat(result.results()).extracting(RankedResult::artifactId).containsExactly(DECOY.artifactId());
        }

        @Test
        void aNullTextIsDropped() {
            Map<String, String> withNull = new HashMap<>();
            withNull.put(TARGET.artifactId(), null);
            Bm25SuppressionPolicy.LiteralTextLookup nulls = ids -> withNull;

            Bm25SuppressionPolicy.SuppressionResult result = new Bm25SuppressionPolicy(nulls)
                    .apply(List.of(TARGET, DECOY), LITERAL_QUERY, false);

            assertThat(result.results()).extracting(RankedResult::artifactId).containsExactly(DECOY.artifactId());
        }

        @Test
        void aNullAnswerMapIsDropped() {
            Bm25SuppressionPolicy.LiteralTextLookup none = ids -> null;

            Bm25SuppressionPolicy.SuppressionResult result = new Bm25SuppressionPolicy(none)
                    .apply(List.of(TARGET, DECOY), LITERAL_QUERY, false);

            assertThat(result.results()).extracting(RankedResult::artifactId).containsExactly(DECOY.artifactId());
        }
    }

    @Nested
    @DisplayName("SC-003a precision with realistic scatter text")
    class Precision {

        // A realistic flattened searchableText: name, owner FQN (package path), parameter types, and body
        // text that holds every sub-token of the nonsense queries, scattered.
        private final RankedResult service = bm25(
                "java.method:org.openmrs.api.PatientService#getPatient(java.lang.Integer)", "getPatient",
                "org.openmrs.api.PatientService#getPatient", Confidence.EXACT);
        private final RankedResult handler = bm25(
                "java.method:org.openmrs.web.Handler#handle()", "handle", "org.openmrs.web.Handler#handle",
                Confidence.EXACT);
        private final Map<String, String> texts = Map.of(
                service.artifactId(),
                "getPatient org.openmrs.api.PatientService java.lang.Integer no such openmrs method patient "
                        + "throws NoSuchMethodException \"openmrs.api.xyz\"",
                handler.artifactId(),
                "handle org.openmrs.web.Handler method xyz no-such openmrs.api.impl");

        private void assertAllDropped(String query) {
            RecordingLookup lookup = new RecordingLookup(texts);

            Bm25SuppressionPolicy.SuppressionResult result = new Bm25SuppressionPolicy(lookup)
                    .apply(List.of(service, handler), query, false);

            assertThat(lookup.calls).as("the verbatim test must actually run").hasSize(1);
            assertThat(result.results()).as(query).isEmpty();
            assertThat(result.droppedCount()).isEqualTo(2);
        }

        @Test
        void aNonsenseCamelIdentifierStaysSuppressed() {
            assertAllDropped("NoSuchOpenmrsMethodXYZ");
        }

        @Test
        void aPackagePrefixPlusNonsenseStaysSuppressed() {
            assertAllDropped("org.openmrs NoSuchMethod");
        }

        @Test
        void aPackageInfixStaysSuppressed() {
            // Every "openmrs.api" in the texts is continued by a joiner and a name character.
            assertAllDropped("openmrs.api");
        }
    }

    private static void assertSameOutcome(Bm25SuppressionPolicy.SuppressionResult actual,
            Bm25SuppressionPolicy.SuppressionResult expected) {
        assertThat(actual.results()).isEqualTo(expected.results());
        assertThat(actual.droppedCount()).isEqualTo(expected.droppedCount());
        assertThat(actual.suppressed()).isEqualTo(expected.suppressed());
        assertThat(actual.floored()).isEqualTo(expected.floored());
    }

    private static RankedResult bm25(String id, String name, String qualifiedName, Confidence confidence) {
        return row(id, name, qualifiedName, MatchPhase.BM25, confidence, "java.method");
    }

    private static RankedResult row(String id, String name, String qualifiedName, MatchPhase phase,
            Confidence confidence, String kind) {
        return new RankedResult(id, id, name, qualifiedName, phase, 1, 1.0, List.of("searchableText"),
                "src/" + name + ".java", true, "explanation", confidence, List.of(), kind, null, null, null);
    }
}
