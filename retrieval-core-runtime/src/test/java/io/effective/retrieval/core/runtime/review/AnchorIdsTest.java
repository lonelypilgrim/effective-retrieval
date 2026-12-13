package io.effective.retrieval.core.runtime.review;

import io.effective.retrieval.core.api.model.review.CalleeRef;
import io.effective.retrieval.core.api.model.review.CoverageSection;
import io.effective.retrieval.core.api.model.review.MemberRef;
import io.effective.retrieval.core.api.model.review.SmellsSection;
import io.effective.retrieval.core.api.model.review.StructureRef;
import io.effective.retrieval.core.api.model.review.TargetReview;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 218 (RC3.1) + Feature 224: the anchor-ID derivation — own members → uncoveredCallees →
 * smell-flagged, category-major across targets. Feature 224 adds the truncated-member fallback: when a
 * target's structure is truncated, own-member anchors are RE-DERIVED from the graph via the injected
 * resolver (sorted, capped at {@link AssembleReviewContextService#FRAGMENT_ANCHOR_MEMBER_CAP}); when NOT
 * truncated the shown members are used verbatim and the resolver is NOT consulted. The smell branch is tested
 * here with a stub {@link SmellsSection} because the assembler always emits an empty (dormant) smells
 * section. De-duplication is the selector's job (not anchorIds), so this asserts the raw concatenation.
 */
class AnchorIdsTest {

    /** A resolver that MUST NOT be consulted on the not-truncated path (proves AC3/AC7). */
    private static final Function<String, List<String>> THROWING =
            id -> { throw new AssertionError("resolver must not be consulted: " + id); };

    @Test
    void ordersOwnMembersThenUncoveredCalleesThenSmellFindings() {
        TargetReview target = new TargetReview("T",
                structure("M1", "M2"),
                null, null,
                coverage("C1"),
                smells("S1"));

        assertThat(AssembleReviewContextService.anchorIds(List.of(target), THROWING))
                .containsExactly("M1", "M2", "C1", "S1");
    }

    @Test
    void isCategoryMajorAcrossMultipleTargets() {
        TargetReview a = new TargetReview("A", structure("A1"), null, null, coverage("B1"), null);
        TargetReview b = new TargetReview("B", structure("A2"), null, null, coverage("B2"), null);

        // All members (both targets) come before all uncoveredCallees (both targets).
        assertThat(AssembleReviewContextService.anchorIds(List.of(a, b), THROWING))
                .containsExactly("A1", "A2", "B1", "B2");
    }

    @Test
    void ignoresSmellFindingsWithoutANonBlankStringArtifactId() {
        Map<String, Object> numeric = new LinkedHashMap<>();
        numeric.put("artifactId", 123);
        Map<String, Object> missing = new LinkedHashMap<>();
        missing.put("other", "x");
        Map<String, Object> blank = new LinkedHashMap<>();
        blank.put("artifactId", "");
        Map<String, Object> good = new LinkedHashMap<>();
        good.put("artifactId", "S1");
        TargetReview target = new TargetReview("T", null, null, null, null,
                new SmellsSection(List.of(numeric, missing, blank, good), true));

        assertThat(AssembleReviewContextService.anchorIds(List.of(target), THROWING))
                .containsExactly("S1");
    }

    @Test
    void skipsNullSections() {
        TargetReview bare = new TargetReview("T", null, null, null, null, null);
        assertThat(AssembleReviewContextService.anchorIds(List.of(bare), THROWING)).isEmpty();
    }

    // ===== Feature 224 =====

    /** AC1: truncated + EMPTY shown members → the resolver's full sorted list becomes the own-member anchors. */
    @Test
    void truncatedEmptyMembersUsesResolverDerivedMembers() {
        TargetReview target = new TargetReview("T", truncatedStructure(), null, null, null, null);
        Function<String, List<String>> resolver = classId -> List.of("M1", "M2", "M3");

        assertThat(AssembleReviewContextService.anchorIds(List.of(target), resolver))
                .containsExactly("M1", "M2", "M3");
    }

    /** AC2: truncated + a capped SUBSET shown → the resolver's FULL set replaces the shown subset. */
    @Test
    void truncatedSubsetMembersUsesFullResolverDerivedSetNotShownSubset() {
        TargetReview target = new TargetReview("T", truncatedStructure("A", "B"), null, null, null, null);
        Function<String, List<String>> resolver = classId -> List.of("A", "B", "C", "D", "E");

        assertThat(AssembleReviewContextService.anchorIds(List.of(target), resolver))
                .containsExactly("A", "B", "C", "D", "E");
    }

    /** AC3/AC7: not truncated → shown members used verbatim, resolver NOT consulted (throwing stub). */
    @Test
    void notTruncatedUsesShownMembersAndDoesNotConsultResolver() {
        TargetReview target = new TargetReview("T", structure("A", "B"), null, null, null, null);

        assertThat(AssembleReviewContextService.anchorIds(List.of(target), THROWING))
                .containsExactly("A", "B");
    }

    /** AC4: a class declaring more than the cap → exactly the first {@code cap} ids (sorted prefix). */
    @Test
    void truncatedMembersAreCappedAtFragmentAnchorMemberCap() {
        int cap = AssembleReviewContextService.FRAGMENT_ANCHOR_MEMBER_CAP;
        // Build cap+10 already-sorted ids (zero-padded so lexicographic order == numeric order).
        java.util.List<String> full = new java.util.ArrayList<>();
        for (int i = 0; i < cap + 10; i++) {
            full.add(String.format("M%04d", i));
        }
        TargetReview target = new TargetReview("T", truncatedStructure(), null, null, null, null);
        Function<String, List<String>> resolver = classId -> full;

        List<String> result = AssembleReviewContextService.anchorIds(List.of(target), resolver);

        assertThat(result).hasSize(cap);
        assertThat(result).containsExactlyElementsOf(full.subList(0, cap));
    }

    /** AC5: truncated members + uncoveredCallees + smells → exact category-major concatenation. */
    @Test
    void truncatedMembersThenUncoveredCalleesThenSmells() {
        TargetReview target = new TargetReview("T", truncatedStructure(), null, null,
                coverage("C1"), smells("S1"));
        Function<String, List<String>> resolver = classId -> List.of("M1", "M2");

        assertThat(AssembleReviewContextService.anchorIds(List.of(target), resolver))
                .containsExactly("M1", "M2", "C1", "S1");
    }

    /** AC6: determinism — two calls with the same inputs yield equal lists. */
    @Test
    void isDeterministicAcrossRepeatedCalls() {
        TargetReview target = new TargetReview("T", truncatedStructure("A"), null, null,
                coverage("C1"), smells("S1"));
        Function<String, List<String>> resolver = classId -> List.of("A", "B", "C");

        List<String> first = AssembleReviewContextService.anchorIds(List.of(target), resolver);
        List<String> second = AssembleReviewContextService.anchorIds(List.of(target), resolver);

        assertThat(first).isEqualTo(second);
        assertThat(first).containsExactly("A", "B", "C", "C1", "S1");
    }

    private static StructureRef structure(String... memberIds) {
        return structureRef(false, memberIds);
    }

    private static StructureRef truncatedStructure(String... shownMemberIds) {
        return structureRef(true, shownMemberIds);
    }

    private static StructureRef structureRef(boolean truncated, String... memberIds) {
        java.util.List<MemberRef> members = new java.util.ArrayList<>();
        for (String id : memberIds) {
            members.add(new MemberRef(id, id, "java.method", 1));
        }
        return new StructureRef("class:T", "java.class", "T", "T.java", 1, members, truncated, 0);
    }

    private static CoverageSection coverage(String... uncoveredCalleeIds) {
        java.util.List<CalleeRef> callees = new java.util.ArrayList<>();
        for (String id : uncoveredCalleeIds) {
            callees.add(new CalleeRef(id, "java.method", List.of()));
        }
        return new CoverageSection("ok", "covered_by", List.of(), callees, 0, 0, true, false, 0, "");
    }

    private static SmellsSection smells(String... artifactIds) {
        java.util.List<Map<String, Object>> findings = new java.util.ArrayList<>();
        for (String id : artifactIds) {
            Map<String, Object> f = new LinkedHashMap<>();
            f.put("artifactId", id);
            findings.add(f);
        }
        return new SmellsSection(findings, true);
    }
}
