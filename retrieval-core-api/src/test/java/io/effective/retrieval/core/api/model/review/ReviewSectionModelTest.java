package io.effective.retrieval.core.api.model.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 212 (RC1a): construction, null-safety, defensive copy, and factories for the per-target
 * section records: {@link StructureRef}, {@link MemberRef}, {@link NeighborhoodSection},
 * {@link NeighborList}, {@link Neighbor}, {@link SpineRef}, {@link ImpactSection}, {@link ImpactRef},
 * {@link CoverageSection}, {@link CoverageRef}, {@link CalleeRef}, and {@link SmellsSection}.
 */
class ReviewSectionModelTest {

    private static Evidence evidence() {
        return new Evidence("producer", "src/Foo.java", 10, 12, "snip", "reason", Confidence.EXACT);
    }

    // ---- MemberRef --------------------------------------------------------

    @Test
    void memberRefTrimsStringsAndKeepsNullableLine() {
        MemberRef m = new MemberRef("  a1  ", "  doThing  ", "  java.method  ", 7);
        assertThat(m.artifactId()).isEqualTo("a1");
        assertThat(m.name()).isEqualTo("doThing");
        assertThat(m.kind()).isEqualTo("java.method");
        assertThat(m.sourceLine()).isEqualTo(7);
    }

    @Test
    void memberRefNullStringsBecomeEmptyAndLineMayBeNull() {
        MemberRef m = new MemberRef(null, null, null, null);
        assertThat(m.artifactId()).isEmpty();
        assertThat(m.name()).isEmpty();
        assertThat(m.kind()).isEmpty();
        assertThat(m.sourceLine()).isNull();
    }

    // ---- StructureRef -----------------------------------------------------

    @Test
    void structureRefTrimsStringsAndRoundTripsFlags() {
        MemberRef member = new MemberRef("m1", "x", "java.field", 3);
        StructureRef s = new StructureRef(
                "  a1  ", "  java.class  ", "  io.Foo  ", "  src/Foo.java  ",
                5, List.of(member), true, 4);
        assertThat(s.artifactId()).isEqualTo("a1");
        assertThat(s.kind()).isEqualTo("java.class");
        assertThat(s.qualifiedName()).isEqualTo("io.Foo");
        assertThat(s.sourcePath()).isEqualTo("src/Foo.java");
        assertThat(s.sourceLine()).isEqualTo(5);
        assertThat(s.members()).containsExactly(member);
        assertThat(s.truncated()).isTrue();
        assertThat(s.omittedCount()).isEqualTo(4);
    }

    @Test
    void structureRefNullMembersBecomeEmptyAndNullLineKept() {
        StructureRef s = new StructureRef("a1", "k", "q", "p", null, null, false, 0);
        assertThat(s.members()).isEmpty();
        assertThat(s.sourceLine()).isNull();
    }

    @Test
    void structureRefMembersAreDefensiveCopyAndUnmodifiable() {
        List<MemberRef> input = new ArrayList<>();
        input.add(new MemberRef("m1", "x", "java.field", 1));
        StructureRef s = new StructureRef("a1", "k", "q", "p", 1, input, false, 0);
        input.add(new MemberRef("m2", "y", "java.field", 2));
        assertThat(s.members()).hasSize(1);
        assertThatThrownBy(() -> s.members().clear())
                .isInstanceOf(UnsupportedOperationException.class);
    }

    // ---- Neighbor ---------------------------------------------------------

    @Test
    void neighborTrimsStringsAndRoundTripsConfidenceAndEvidence() {
        Evidence ev = evidence();
        Neighbor n = new Neighbor("  a1  ", "  java.method  ", "  call  ", Confidence.EXACT, List.of(ev));
        assertThat(n.artifactId()).isEqualTo("a1");
        assertThat(n.kind()).isEqualTo("java.method");
        assertThat(n.name()).isEqualTo("call");
        assertThat(n.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(n.evidence()).containsExactly(ev);
    }

    @Test
    void neighborNullConfidenceDefaultsToHeuristicAndNullEvidenceEmpty() {
        Neighbor n = new Neighbor(null, null, null, null, null);
        assertThat(n.artifactId()).isEmpty();
        assertThat(n.confidence()).isEqualTo(Confidence.HEURISTIC);
        assertThat(n.evidence()).isEmpty();
    }

    @Test
    void neighborEvidenceIsDefensiveCopyAndUnmodifiable() {
        List<Evidence> input = new ArrayList<>();
        input.add(evidence());
        Neighbor n = new Neighbor("a1", "k", "n", Confidence.INFERRED, input);
        input.add(evidence());
        assertThat(n.evidence()).hasSize(1);
        assertThatThrownBy(() -> n.evidence().add(evidence()))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    // ---- SpineRef ---------------------------------------------------------

    @Test
    void spineRefTrimsStringsAndDefaultsConfidence() {
        Evidence ev = evidence();
        SpineRef s = new SpineRef("  a1  ", "  java.class  ", "  Servlet  ", null, List.of(ev));
        assertThat(s.artifactId()).isEqualTo("a1");
        assertThat(s.kind()).isEqualTo("java.class");
        assertThat(s.name()).isEqualTo("Servlet");
        assertThat(s.confidence()).isEqualTo(Confidence.HEURISTIC);
        assertThat(s.evidence()).containsExactly(ev);
    }

    @Test
    void spineRefEvidenceIsDefensiveCopy() {
        List<Evidence> input = new ArrayList<>();
        input.add(evidence());
        SpineRef s = new SpineRef("a1", "k", "n", Confidence.EXACT, input);
        input.clear();
        assertThat(s.evidence()).hasSize(1);
    }

    // ---- NeighborList -----------------------------------------------------

    @Test
    void neighborListEmptyFactoryIsEmptyAndNotTruncated() {
        NeighborList nl = NeighborList.empty();
        assertThat(nl.neighbors()).isEmpty();
        assertThat(nl.truncated()).isFalse();
        assertThat(nl.omittedCount()).isZero();
        assertThat(nl.followupHandle()).isEmpty();
    }

    @Test
    void neighborListTrimsHandleAndRoundTripsTruncation() {
        Neighbor n = new Neighbor("a1", "k", "n", Confidence.EXACT, List.of());
        NeighborList nl = new NeighborList(List.of(n), true, 3, "  callers@after=a1  ");
        assertThat(nl.neighbors()).containsExactly(n);
        assertThat(nl.truncated()).isTrue();
        assertThat(nl.omittedCount()).isEqualTo(3);
        assertThat(nl.followupHandle()).isEqualTo("callers@after=a1");
    }

    @Test
    void neighborListNullsBecomeEmpty() {
        NeighborList nl = new NeighborList(null, false, 0, null);
        assertThat(nl.neighbors()).isEmpty();
        assertThat(nl.followupHandle()).isEmpty();
    }

    @Test
    void neighborListNeighborsAreDefensiveCopyAndUnmodifiable() {
        List<Neighbor> input = new ArrayList<>();
        input.add(new Neighbor("a1", "k", "n", Confidence.EXACT, List.of()));
        NeighborList nl = new NeighborList(input, false, 0, "");
        input.add(new Neighbor("a2", "k", "n2", Confidence.EXACT, List.of()));
        assertThat(nl.neighbors()).hasSize(1);
        assertThatThrownBy(() -> nl.neighbors().remove(0))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    // ---- NeighborhoodSection ----------------------------------------------

    @Test
    void neighborhoodSectionNullListsBecomeEmptyAndNullNeighborListsBecomeEmptyFactory() {
        NeighborhoodSection ns = new NeighborhoodSection(null, null, null);
        assertThat(ns.callers()).isEqualTo(NeighborList.empty());
        assertThat(ns.callees()).isEqualTo(NeighborList.empty());
        assertThat(ns.spine()).isEmpty();
    }

    @Test
    void neighborhoodSectionRoundTripsAllParts() {
        NeighborList callers = new NeighborList(
                List.of(new Neighbor("c1", "k", "caller", Confidence.EXACT, List.of())), false, 0, "");
        NeighborList callees = NeighborList.empty();
        SpineRef spine = new SpineRef("s1", "java.class", "Servlet", Confidence.HEURISTIC, List.of());
        NeighborhoodSection ns = new NeighborhoodSection(callers, callees, List.of(spine));
        assertThat(ns.callers()).isSameAs(callers);
        assertThat(ns.callees()).isSameAs(callees);
        assertThat(ns.spine()).containsExactly(spine);
    }

    @Test
    void neighborhoodSectionSpineIsDefensiveCopyAndUnmodifiable() {
        List<SpineRef> input = new ArrayList<>();
        input.add(new SpineRef("s1", "k", "n", Confidence.EXACT, List.of()));
        NeighborhoodSection ns = new NeighborhoodSection(null, null, input);
        input.clear();
        assertThat(ns.spine()).hasSize(1);
        assertThatThrownBy(() -> ns.spine().clear())
                .isInstanceOf(UnsupportedOperationException.class);
    }

    // ---- ImpactRef --------------------------------------------------------

    @Test
    void impactRefTrimsStringsAndRoundTripsHops() {
        Evidence ev = evidence();
        ImpactRef ir = new ImpactRef("  a1  ", "  java.class  ", 2, List.of(ev));
        assertThat(ir.artifactId()).isEqualTo("a1");
        assertThat(ir.kind()).isEqualTo("java.class");
        assertThat(ir.hops()).isEqualTo(2);
        assertThat(ir.evidence()).containsExactly(ev);
    }

    @Test
    void impactRefNullsBecomeEmpty() {
        ImpactRef ir = new ImpactRef(null, null, 1, null);
        assertThat(ir.artifactId()).isEmpty();
        assertThat(ir.kind()).isEmpty();
        assertThat(ir.evidence()).isEmpty();
    }

    // ---- ImpactSection ----------------------------------------------------

    @Test
    void impactSectionTrimsHandleAndRoundTripsTruncation() {
        ImpactRef ir = new ImpactRef("a1", "k", 1, List.of());
        ImpactSection is = new ImpactSection(List.of(ir), true, 5, "  impact@after=a1  ");
        assertThat(is.reverseImpact()).containsExactly(ir);
        assertThat(is.truncated()).isTrue();
        assertThat(is.omittedCount()).isEqualTo(5);
        assertThat(is.followupHandle()).isEqualTo("impact@after=a1");
    }

    @Test
    void impactSectionNullsBecomeEmpty() {
        ImpactSection is = new ImpactSection(null, false, 0, null);
        assertThat(is.reverseImpact()).isEmpty();
        assertThat(is.followupHandle()).isEmpty();
    }

    @Test
    void impactSectionReverseImpactIsDefensiveCopyAndUnmodifiable() {
        List<ImpactRef> input = new ArrayList<>();
        input.add(new ImpactRef("a1", "k", 1, List.of()));
        ImpactSection is = new ImpactSection(input, false, 0, "");
        input.add(new ImpactRef("a2", "k", 2, List.of()));
        assertThat(is.reverseImpact()).hasSize(1);
        assertThatThrownBy(() -> is.reverseImpact().clear())
                .isInstanceOf(UnsupportedOperationException.class);
    }

    // ---- CoverageRef ------------------------------------------------------

    @Test
    void coverageRefTrimsStringsAndDefaultsConfidence() {
        Evidence ev = evidence();
        CoverageRef cr = new CoverageRef("  a1  ", "  java.method  ", null, null, List.of(ev));
        assertThat(cr.artifactId()).isEqualTo("a1");
        assertThat(cr.kind()).isEqualTo("java.method");
        assertThat(cr.confidence()).isEqualTo(Confidence.HEURISTIC);
        assertThat(cr.evidence()).containsExactly(ev);
    }

    @Test
    void coverageRefEvidenceIsDefensiveCopy() {
        List<Evidence> input = new ArrayList<>();
        input.add(evidence());
        CoverageRef cr = new CoverageRef("a1", "k", CoverageRef.CALL_EVIDENCE, Confidence.EXACT, input);
        input.clear();
        assertThat(cr.evidence()).hasSize(1);
    }

    // ---- CalleeRef --------------------------------------------------------

    @Test
    void calleeRefTrimsStringsAndCopiesEvidence() {
        Evidence ev = evidence();
        CalleeRef cr = new CalleeRef("  a1  ", "  java.method  ", List.of(ev));
        assertThat(cr.artifactId()).isEqualTo("a1");
        assertThat(cr.kind()).isEqualTo("java.method");
        assertThat(cr.evidence()).containsExactly(ev);
    }

    @Test
    void calleeRefNullsBecomeEmptyAndEvidenceUnmodifiable() {
        CalleeRef cr = new CalleeRef(null, null, null);
        assertThat(cr.artifactId()).isEmpty();
        assertThat(cr.kind()).isEmpty();
        assertThat(cr.evidence()).isEmpty();
        assertThatThrownBy(() -> cr.evidence().add(evidence()))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    // ---- CoverageSection --------------------------------------------------

    @Test
    void coverageSectionTrimsStringsAndRoundTripsAllFields() {
        CoverageRef test = new CoverageRef("t1", "java.method", CoverageRef.CALL_EVIDENCE,
                Confidence.EXACT, List.of());
        CoverageSection cs = new CoverageSection(
                "  COVERED  ", "  covered_by  ", List.of(test), List.of(), 1, 0,
                true, true, 3, "  get_test_coverage  ");
        assertThat(cs.status()).isEqualTo("COVERED");
        assertThat(cs.direction()).isEqualTo("covered_by");
        assertThat(cs.coveringTests()).containsExactly(test);
        assertThat(cs.uncoveredCallees()).isEmpty();
        assertThat(cs.coverageGap()).isTrue();
        assertThat(cs.truncated()).isTrue();
        assertThat(cs.omittedCount()).isEqualTo(3);
        assertThat(cs.followupHandle()).isEqualTo("get_test_coverage");
    }

    @Test
    void coverageSectionNullsBecomeEmpty() {
        CoverageSection cs = new CoverageSection(null, null, null, null, 0, 0, false, false, 0, null);
        assertThat(cs.status()).isEmpty();
        assertThat(cs.direction()).isEmpty();
        assertThat(cs.coveringTests()).isEmpty();
        assertThat(cs.uncoveredCallees()).isEmpty();
        assertThat(cs.followupHandle()).isEmpty();
    }

    @Test
    void coverageSectionListsAreDefensiveCopiesAndUnmodifiable() {
        List<CoverageRef> tests = new ArrayList<>();
        tests.add(new CoverageRef("t1", "k", CoverageRef.CALL_EVIDENCE, Confidence.EXACT, List.of()));
        List<CalleeRef> callees = new ArrayList<>();
        callees.add(new CalleeRef("c1", "k", List.of()));
        CoverageSection cs = new CoverageSection(
                "COVERED", "covered_by", tests, callees, 1, 0, false, false, 0, "");
        tests.clear();
        callees.clear();
        assertThat(cs.coveringTests()).hasSize(1);
        assertThat(cs.uncoveredCallees()).hasSize(1);
        assertThatThrownBy(() -> cs.coveringTests().clear())
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> cs.uncoveredCallees().clear())
                .isInstanceOf(UnsupportedOperationException.class);
    }

    // ---- SmellsSection ----------------------------------------------------

    @Test
    void smellsSectionUnavailableFactoryIsEmptyAndUnavailable() {
        SmellsSection ss = SmellsSection.unavailable();
        assertThat(ss.findings()).isEmpty();
        assertThat(ss.detectorAvailable()).isFalse();
    }

    @Test
    void smellsSectionRoundTripsFindingsAndAvailability() {
        Map<String, Object> finding = Map.of("rule", "long-method");
        SmellsSection ss = new SmellsSection(List.of(finding), true);
        assertThat(ss.findings()).containsExactly(finding);
        assertThat(ss.detectorAvailable()).isTrue();
    }

    @Test
    void smellsSectionNullFindingsBecomeEmpty() {
        SmellsSection ss = new SmellsSection(null, false);
        assertThat(ss.findings()).isEmpty();
    }

    @Test
    void smellsSectionFindingsAreDefensiveCopyAndUnmodifiable() {
        List<Map<String, Object>> input = new ArrayList<>();
        input.add(Map.of("rule", "a"));
        SmellsSection ss = new SmellsSection(input, true);
        input.add(Map.of("rule", "b"));
        assertThat(ss.findings()).hasSize(1);
        assertThatThrownBy(() -> ss.findings().clear())
                .isInstanceOf(UnsupportedOperationException.class);
    }
}
