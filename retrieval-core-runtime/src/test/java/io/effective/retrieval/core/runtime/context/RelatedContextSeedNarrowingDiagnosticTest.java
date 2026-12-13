package io.effective.retrieval.core.runtime.context;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 335 (T022 / RC-005 cases 8, 9, 11) — {@code related.seed_kind_narrowed} and the narrowing-aware
 * low-signal wording, per {@code contracts/seed-narrowing-diagnostic.md}.
 *
 * <p><b>Messages are asserted in full, never by substring.</b> A diagnostic whose text can drift is one an
 * agent cannot rely on, and this project has already shipped two vocabularies for one concept
 * ({@code FRESH} vs {@code CURRENT}) by leaving wording unfixed. The unconstrained low-signal strings are
 * asserted <i>verbatim unchanged</i> because FR-005(a)'s byte identity depends on them.
 */
class RelatedContextSeedNarrowingDiagnosticTest {

    private static final String GEN = "gen-335-diag";
    private static final String CODE = "related.seed_kind_narrowed";

    private static final String METHOD_A = "java.method:a.Foo#load()";
    private static final String CLASS_A = "java.class:a.Foo";

    private static final String EXCLUSION_BOUND =
            " The search offers no kind-exclusion control, so a window in which every row is an excluded kind"
            + " yields no seed even when an eligible artifact ranks below it.";

    // -----------------------------------------------------------------------------------------------
    // fixture
    // -----------------------------------------------------------------------------------------------

    private static Artifact art(String id, String kind) {
        Evidence ev = new Evidence("java-source", "src/x.java", 1, 2, "c", "declaration", Confidence.EXACT);
        String name = id.substring(id.indexOf(':') + 1);
        return new Artifact(id, kind, "root", name, id, "summary", "", "src/x.java", Map.of(), "java-source",
                GEN, List.of(ev));
    }

    private record Fixture(GraphSnapshot snapshot, RecordingSearchPort port) {
    }

    private static Fixture fixture(List<Map.Entry<String, String>> rows) {
        List<Artifact> arts = new ArrayList<>();
        List<RankedResult> ranked = new ArrayList<>();
        Map<String, String> kindById = new LinkedHashMap<>();
        int rank = 1;
        for (Map.Entry<String, String> e : rows) {
            arts.add(art(e.getKey(), e.getValue()));
            ranked.add(RankedResult.exact(e.getKey(), e.getKey(), rank++));
            kindById.put(e.getKey(), e.getValue());
        }
        return new Fixture(new GraphSnapshotStore().build(GEN, GEN, arts, List.of()),
                new RecordingSearchPort(ranked, kindById));
    }

    private static Fixture standard() {
        return fixture(List.of(Map.entry(CLASS_A, "java.class"), Map.entry(METHOD_A, "java.method")));
    }

    private static RelatedContextAssembler assembler(Fixture f) {
        return new RelatedContextAssembler(f.port(), f.snapshot(), null, new RelatedExpansionPolicy(),
                GEN, "index:" + GEN + ":" + GEN, "FRESH");
    }

    private static List<DiagnosticNote> narrowingNotes(RelatedContextResponse r) {
        return r.diagnostics().stream().filter(d -> d.code().equals(CODE)).toList();
    }

    // -----------------------------------------------------------------------------------------------
    // the three message forms
    // -----------------------------------------------------------------------------------------------

    @Test
    void inclusionOnlyNamesTheKindsAppliedInsideTheSearch() {
        RelatedContextResponse r = assembler(standard()).assemble(RelatedContextRequest.builder("load foo")
                .allowedKinds(List.of("test.junit.method", "java.method")).build());

        assertThat(narrowingNotes(r)).hasSize(1);
        assertThat(narrowingNotes(r).get(0).message())
                .isEqualTo("Seed discovery was narrowed inside the search to kinds: "
                        + "java.method, test.junit.method.");
        assertThat(narrowingNotes(r).get(0).message())
                .as("a caller who supplied no excludedKinds must not be told about an exclusion stage that "
                        + "did not run (FR-008)")
                .doesNotContain("excluded");
    }

    @Test
    void exclusionOnlySaysWhereItWasAppliedAndDisclosesTheWindowBound() {
        RelatedContextResponse r = assembler(standard()).assemble(RelatedContextRequest.builder("load foo")
                .excludedKinds(List.of("java.class")).build());

        assertThat(narrowingNotes(r)).hasSize(1);
        assertThat(narrowingNotes(r).get(0).message())
                .isEqualTo("Seed discovery ran unnarrowed; kinds java.class were then excluded from the "
                        + "discovered seeds." + EXCLUSION_BOUND);
    }

    @Test
    void bothFormsAttributeEachKindToTheStageThatEnforcedIt() {
        RelatedContextResponse r = assembler(standard()).assemble(RelatedContextRequest.builder("load foo")
                .allowedKinds(List.of("java.method"))
                .excludedKinds(List.of("db.table")).build());

        assertThat(narrowingNotes(r)).hasSize(1);
        assertThat(narrowingNotes(r).get(0).message())
                .isEqualTo("Seed discovery was narrowed inside the search to kinds: java.method."
                        + " Kinds db.table were then excluded from the discovered seeds after the search."
                        + EXCLUSION_BOUND);
    }

    @Test
    void theMessageIsIndependentOfTheOrderTheCallerListedTheKinds() {
        RelatedContextResponse ab = assembler(standard()).assemble(RelatedContextRequest.builder("load foo")
                .allowedKinds(List.of("java.method", "db.table")).build());
        RelatedContextResponse ba = assembler(standard()).assemble(RelatedContextRequest.builder("load foo")
                .allowedKinds(List.of("db.table", "java.method")).build());

        assertThat(narrowingNotes(ab).get(0).message()).isEqualTo(narrowingNotes(ba).get(0).message());
        assertThat(narrowingNotes(ab).get(0).message()).contains("db.table, java.method");
    }

    // -----------------------------------------------------------------------------------------------
    // when the diagnostic must be ABSENT — every case where no seed search ran
    // -----------------------------------------------------------------------------------------------

    @Test
    void noConstraintEmitsNoNarrowingDiagnostic() {
        RelatedContextResponse r = assembler(standard())
                .assemble(RelatedContextRequest.builder("load foo").build());
        assertThat(narrowingNotes(r)).isEmpty();
    }

    @Test
    void suppliedSeedsEmitNoNarrowingDiagnosticBecauseNoSearchRan() {
        RelatedContextResponse r = assembler(standard()).assemble(RelatedContextRequest.builder("load foo")
                .seedArtifactIds(List.of(METHOD_A))
                .allowedKinds(List.of("java.class")).build());
        assertThat(narrowingNotes(r))
                .as("a diagnostic about a search that never happened would be a false statement")
                .isEmpty();
    }

    @Test
    void aWhitespaceThinPromptEmitsNoNarrowingDiagnosticBecauseNoSearchRan() {
        RelatedContextResponse r = assembler(standard()).assemble(RelatedContextRequest.builder(" .")
                .allowedKinds(List.of("java.method")).build());
        assertThat(narrowingNotes(r)).isEmpty();
    }

    @Test
    void anAbsentSearchPortEmitsNoNarrowingDiagnostic() {
        Fixture f = standard();
        RelatedContextResponse r = new RelatedContextAssembler(null, f.snapshot(), null,
                new RelatedExpansionPolicy(), GEN, "index:" + GEN + ":" + GEN, "FRESH")
                .assemble(RelatedContextRequest.builder("load foo")
                        .allowedKinds(List.of("java.method")).build());
        assertThat(narrowingNotes(r)).isEmpty();
    }

    @Test
    void aConstraintThatNormalizesToEmptyEmitsNoNarrowingDiagnostic() {
        RelatedContextResponse r = assembler(standard()).assemble(RelatedContextRequest.builder("load foo")
                .allowedKinds(List.of("", "   ")).excludedKinds(List.of("  ")).build());
        assertThat(narrowingNotes(r))
                .as("emission is gated on the NORMALIZED sets — a constraint that collapses to nothing did "
                        + "not narrow anything")
                .isEmpty();
    }

    // -----------------------------------------------------------------------------------------------
    // FR-009 — the low-signal pair, both wordings
    // -----------------------------------------------------------------------------------------------

    @Test
    void emptyUnderNarrowingSaysTheNarrowingWasInForce() {
        RelatedContextResponse r = assembler(standard()).assemble(RelatedContextRequest.builder("load foo")
                .allowedKinds(List.of("java.methods")).build()); // typo kind ⇒ nothing matches

        assertThat(r.rankedResources()).isEmpty();
        assertThat(narrowingNotes(r)).hasSize(1);
        assertThat(r.uncertainty().stream().filter(u -> u.code().equals("low_signal"))
                .map(UncertaintyNote::message))
                .containsExactly("No typed seed of the eligible kinds matched the prompt within the "
                        + "searched window; packet is empty or near-empty.");
        assertThat(r.diagnostics().stream().filter(d -> d.code().equals("related.low_signal"))
                .map(DiagnosticNote::message))
                .containsExactly("No typed artifact matched under the kind narrowing in force; returning an "
                        + "honest empty packet. The narrowing is described in related.seed_kind_narrowed.");
    }

    @Test
    void emptyUnderExclusionOnlyDoesNotClaimTheCallerRequestedAnyKind() {
        // The branch the final review caught: with only excludedKinds the caller requested NO kinds, so a
        // message saying "of the requested kinds" would describe a narrowing that never happened. Asserted
        // by full message — the exhaustion case asserts only the CODE, which is why the wording went
        // unexercised here.
        Fixture f = fixture(List.of(Map.entry(CLASS_A, "java.class")));
        RelatedContextResponse r = assembler(f).assemble(RelatedContextRequest.builder("load foo")
                .excludedKinds(List.of("java.class")).build());

        assertThat(r.rankedResources()).isEmpty();
        assertThat(r.uncertainty().stream().filter(u -> u.code().equals("low_signal"))
                .map(UncertaintyNote::message))
                .containsExactly("No typed seed of the eligible kinds matched the prompt within the "
                        + "searched window; packet is empty or near-empty.");
        assertThat(r.uncertainty().stream().map(UncertaintyNote::message))
                .as("nothing may claim the caller requested a kind when they only excluded one")
                .noneMatch(m -> m.contains("requested kinds"));
    }

    @Test
    void emptyWithoutNarrowingKeepsThePreFeatureStringsVerbatim() {
        Fixture empty = fixture(List.of());
        RelatedContextResponse r = assembler(empty)
                .assemble(RelatedContextRequest.builder("nothing matches this").build());

        assertThat(r.uncertainty().stream().filter(u -> u.code().equals("low_signal"))
                .map(UncertaintyNote::message))
                .as("byte identity under FR-005(a) depends on these strings not moving")
                .containsExactly("No typed seed matched the prompt; packet is empty or near-empty.");
        assertThat(r.diagnostics().stream().filter(d -> d.code().equals("related.low_signal"))
                .map(DiagnosticNote::message))
                .containsExactly("No typed artifact matched; returning an honest empty packet.");
    }

    @Test
    void theNarrowingDiagnosticIsInfoLevel() {
        RelatedContextResponse r = assembler(standard()).assemble(RelatedContextRequest.builder("load foo")
                .allowedKinds(List.of("java.method")).build());
        assertThat(narrowingNotes(r).get(0).severity())
                .as("nothing went wrong — the caller asked for a narrowing and got it")
                .isEqualTo("INFO");
    }
}
