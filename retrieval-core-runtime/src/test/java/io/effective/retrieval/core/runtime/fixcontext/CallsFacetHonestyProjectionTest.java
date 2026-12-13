package io.effective.retrieval.core.runtime.fixcontext;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.structure.UncertaintyView;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Neighbor;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView;
import io.effective.retrieval.core.runtime.fixcontext.risk.RiskFactProvider;
import io.effective.retrieval.core.runtime.fixcontext.risk.RiskFacts;
import io.effective.retrieval.core.runtime.structure.UncertaintyViewMapper;
import io.effective.retrieval.core.runtime.uncertainty.UncertaintyBlock;
import io.effective.retrieval.core.runtime.uncertainty.UnpinnedCall;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 343, FR-014 / PG-1 — the two facet keys reach the honesty surfaces that copy NAMED fields.
 *
 * <p>Why this class exists separately from the SC-006 agreement suite: every site asserted here copies
 * <b>named</b> fields onto its output object, so a new {@code Link.fields} key does NOT arrive by itself.
 * The SC-006 biconditional is a statement about links; it is satisfied in full by a build in which no
 * projection was edited and the served wire still shows only the seven feature-084 keys. Only a
 * named-field assertion can tell those two builds apart.
 *
 * <p>The other half of PG-1: the {@code UnpinnedCall} and {@code unresolvedDistinct} PREDICATES are NOT
 * changed. Both are asserted to still key on {@code candidateCount} alone, because re-deriving either from
 * {@code targetResolution == may} would newly admit count-0 fallbacks and fork the gate — the second
 * must/may vocabulary FR-004 exists to prevent.
 */
class CallsFacetHonestyProjectionTest {

    private static final String SUBJECT = "java.method:com.example.Svc#save(P)";
    private static final String SUBJECT_TYPE = "java.class:com.example.Svc";
    private static final String CALLER = "java.method:com.example.Web#create(P)";
    private static final String CALLEE = "java.method:com.example.Dao#persist(P)";

    private final FixContextReadModel model = new FixContextReadModel();

    // ---- FixContextPacket.Neighbor (the record the wire is built from) ---------------------------

    @Test
    @DisplayName("FixContextReadModel projects both facet keys onto the Neighbor record")
    void neighborRecordCarriesBothKeys() {
        FixContextPacket packet = model.assemble(graph(), SUBJECT);

        Neighbor caller = packet.callers().neighbors().get(0);
        assertThat(caller.targetId()).isEqualTo(CALLER);
        assertThat(caller.invocationForm()).isEqualTo("method-ref");
        assertThat(caller.targetResolution()).isEqualTo("must");

        Neighbor callee = packet.callees().neighbors().get(0);
        assertThat(callee.targetId()).isEqualTo(CALLEE);
        assertThat(callee.invocationForm()).isEqualTo("direct");
        assertThat(callee.targetResolution()).isEqualTo("may");
    }

    @Test
    @DisplayName("an UNLABELLED calls edge projects null, never a fabricated `direct`/`must`")
    void unlabelledEdgeProjectsNull() {
        GraphSnapshot snapshot = FixContextFixtures.builder()
                .add(SUBJECT, "java.method", "save", "a/Svc.java")
                .add(SUBJECT_TYPE, "java.class", "Svc", "a/Svc.java")
                .add(CALLER, "java.method", "create", "b/Web.java")
                .declares(SUBJECT_TYPE, SUBJECT)
                .calls(CALLER, SUBJECT, Confidence.EXACT, "exact-member", 1)
                .build();

        Neighbor caller = model.assemble(snapshot, SUBJECT).callers().neighbors().get(0);

        assertThat(caller.invocationForm())
                .as("absence is unlabelled; defaulting it to `direct` would invent a fact about a link "
                        + "written before the mint existed")
                .isNull();
        assertThat(caller.targetResolution()).isNull();
        // The 084 fields are still projected as before — this is a pure addition.
        assertThat(caller.resolutionStrategy()).isEqualTo("exact-member");
        assertThat(caller.candidateCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("a ONE-KEY-ONLY calls edge projects that key and null for the other")
    void oneKeyOnlyEdgeProjectsPerAxis() {
        GraphSnapshot snapshot = FixContextFixtures.builder()
                .add(SUBJECT, "java.method", "save", "a/Svc.java")
                .add(SUBJECT_TYPE, "java.class", "Svc", "a/Svc.java")
                .add(CALLER, "java.method", "create", "b/Web.java")
                .declares(SUBJECT_TYPE, SUBJECT)
                .callsWithFacets(CALLER, SUBJECT, Confidence.EXACT, "exact-member", 1, "direct", null)
                .build();

        Neighbor caller = model.assemble(snapshot, SUBJECT).callers().neighbors().get(0);

        assertThat(caller.invocationForm()).isEqualTo("direct");
        assertThat(caller.targetResolution()).isNull();
    }

    // ---- the WIRE maps (ChangePacketWire) ---------------------------------------------------------

    @Test
    @DisplayName("PG-1: the neighbor WIRE map carries both keys as named entries")
    @SuppressWarnings("unchecked")
    void neighborWireMapCarriesBothKeys() {
        Map<String, Object> wire = ChangePacketWire.toWire(model.assemble(graph(), SUBJECT));

        Map<String, Object> callers = (Map<String, Object>) wire.get("callers");
        Map<String, Object> neighbor = ((List<Map<String, Object>>) callers.get("neighbors")).get(0);

        // The shipped ChangePacketWireTest asserts containsKeys(... "resolutionStrategy",
        // "candidateCount", "interfaceCoverage") and would stay green with both new keys missing.
        assertThat(neighbor).containsKeys("invocationForm", "targetResolution");
        assertThat(neighbor).containsEntry("invocationForm", "method-ref")
                .containsEntry("targetResolution", "must");
    }

    @Test
    @DisplayName("PG-1: the unpinnedCalls WIRE map carries both keys as named entries")
    @SuppressWarnings("unchecked")
    void unpinnedCallsWireMapCarriesBothKeys() {
        Map<String, Object> wire = ChangePacketWire.toWire(model.assemble(graph(), SUBJECT));

        Map<String, Object> uncertainty = (Map<String, Object>) wire.get("uncertainty");
        List<Map<String, Object>> unpinned =
                (List<Map<String, Object>>) uncertainty.get("unpinnedCalls");

        assertThat(unpinned).hasSize(1);
        assertThat(unpinned.get(0)).containsKeys("invocationForm", "targetResolution");
        assertThat(unpinned.get(0))
                .as("projected off the link, not synthesized — a hard-coded `may` here would keep passing "
                        + "with the mint deleted")
                .containsEntry("targetResolution", "may")
                .containsEntry("invocationForm", "direct");
    }

    // ---- UncertaintyReadModel / UnpinnedCall / UncertaintyView ------------------------------------

    @Test
    @DisplayName("UnpinnedCall carries both keys WITHOUT its count>1 gate changing")
    void unpinnedCallCarriesKeysAndKeepsItsGate() {
        UncertaintyBlock block = model.assemble(graph(), SUBJECT).uncertaintyBlock();

        assertThat(block.unpinnedCalls()).hasSize(1);
        UnpinnedCall call = block.unpinnedCalls().get(0);
        assertThat(call.candidateCount()).isEqualTo(3);
        assertThat(call.invocationForm()).isEqualTo("direct");
        assertThat(call.targetResolution()).isEqualTo("may");
    }

    @Test
    @DisplayName("FR-004: a `may` with candidateCount == 0 is still `may` and is NOT an UnpinnedCall")
    void mayWithZeroCandidatesIsNotUnpinned() {
        // The subset relation, asserted directly. If the predicate had been re-derived from
        // targetResolution == may, this link would newly appear as an UnpinnedCall and the gate would have
        // forked — the feature-316 FRESH==CURRENT shape.
        GraphSnapshot snapshot = FixContextFixtures.builder()
                .add(SUBJECT, "java.method", "save", "a/Svc.java")
                .add(SUBJECT_TYPE, "java.class", "Svc", "a/Svc.java")
                .add(CALLEE, "java.method", "persist", "c/Dao.java")
                .declares(SUBJECT_TYPE, SUBJECT)
                .callsWithFacets(SUBJECT, CALLEE, Confidence.HEURISTIC, "declaring-class-fallback", 0,
                        "direct", "may")
                .build();

        UncertaintyBlock block = model.assemble(snapshot, SUBJECT).uncertaintyBlock();

        assertThat(block.unpinnedCalls())
                .as("count>1 is still the gate; `may` alone does not make a row")
                .isEmpty();
        // ...and the link really is `may`, so the emptiness is the SUBSET rule and not a missing key.
        assertThat(model.assemble(snapshot, SUBJECT).callees().neighbors().get(0).targetResolution())
                .isEqualTo("may");
    }

    @Test
    @DisplayName("UncertaintyViewMapper stays a faithful 1:1 projection of the two new components")
    void viewMapperProjectsBothKeys() {
        UncertaintyView view = UncertaintyViewMapper.toView(
                model.assemble(graph(), SUBJECT).uncertaintyBlock());

        assertThat(view.unpinnedCalls()).hasSize(1);
        UncertaintyView.UnpinnedCall projected = view.unpinnedCalls().get(0);
        assertThat(projected.invocationForm()).isEqualTo("direct");
        assertThat(projected.targetResolution()).isEqualTo("may");
        assertThat(projected.candidateCount()).isEqualTo(3);
    }

    // ---- RiskFactProvider: predicate UNCHANGED ----------------------------------------------------

    @Test
    @DisplayName("FR-013: unresolvedDistinct still keys on candidateCount > 1 alone, not on the band")
    void unresolvedDistinctPredicateIsUnchanged() {
        // A `must` neighbor with candidateCount > 1, carrying the two new keys. Under the SHIPPED predicate
        // it is unresolved-distinct because of the COUNT; under a band-derived rewrite it would not be,
        // because it is `must`. The two implementations disagree here.
        Neighbor mustWithManyCandidates = new Neighbor(CALLEE, "java.method", "persist", "INFERRED",
                "single-implementor-interface", 3, false, "direct", "must");

        RiskFacts facts = new RiskFactProvider().derive(null, SUBJECT, null, SUBJECT_TYPE, List.of(),
                List.of(mustWithManyCandidates), coverage(), java.util.Set.of());

        assertThat(facts.unresolvedDistinctPresent())
                .as("candidateCount 3 on a `must` edge is still unresolved-distinct — the band is not "
                        + "consulted. FR-004's `no must edge is unresolved-distinct` holds by CONSTRUCTION "
                        + "(minted/withRetarget carry 0, chained carries 1), not by a predicate rewrite")
                .isTrue();
    }

    @Test
    @DisplayName("FR-013: a `may` neighbor with candidateCount == 1 is NOT unresolved-distinct")
    void mayAloneDoesNotMakeAnEdgeUnresolvedDistinct() {
        // The mirror case. A band-derived predicate would flip this one to true, so the pair pins the
        // direction of the difference rather than just its existence.
        Neighbor mayWithOneCandidate = new Neighbor(CALLEE, "java.method", "persist", "INFERRED",
                "declaring-class-fallback", 1, false, "direct", "may");

        RiskFacts facts = new RiskFactProvider().derive(null, SUBJECT, null, SUBJECT_TYPE, List.of(),
                List.of(mayWithOneCandidate), coverage(), java.util.Set.of());

        assertThat(facts.unresolvedDistinctPresent()).isFalse();
    }

    private static TestCoverageView coverage() {
        return new TestCoverageView(TestCoverageView.STATUS_OK, SUBJECT, "java.method",
                TestCoverageView.DIRECTION_COVERED_BY, List.of(),
                new TestCoverageView.Notes(1, 0, 0, 0), false, 0, null);
    }

    // ---- fixture ---------------------------------------------------------------------------------

    /**
     * One caller labelled {@code method-ref}/{@code must} and one callee labelled {@code direct}/{@code may}
     * with {@code candidateCount = 3}, so the same graph drives the neighbor projection, the wire maps and
     * the unpinned row.
     */
    private static GraphSnapshot graph() {
        return FixContextFixtures.builder()
                .add(SUBJECT, "java.method", "save", "a/Svc.java")
                .add(SUBJECT_TYPE, "java.class", "Svc", "a/Svc.java")
                .add(CALLER, "java.method", "create", "b/Web.java")
                .add(CALLEE, "java.method", "persist", "c/Dao.java")
                .declares(SUBJECT_TYPE, SUBJECT)
                .callsWithFacets(CALLER, SUBJECT, Confidence.EXACT, "exact-member", 1, "method-ref", "must")
                .callsWithFacets(SUBJECT, CALLEE, Confidence.HEURISTIC, "declaring-class-fallback", 3,
                        "direct", "may")
                .build();
    }

}
