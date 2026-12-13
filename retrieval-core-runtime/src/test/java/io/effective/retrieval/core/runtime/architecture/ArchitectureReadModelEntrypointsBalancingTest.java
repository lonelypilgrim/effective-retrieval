package io.effective.retrieval.core.runtime.architecture;

import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.ArchitectureAnchor;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.AnchorList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 150 (T031, FR-018/SC-011) — the bounded entrypoints anchor list is per-kind balanced: when
 * qualifying entrypoints exceed MAX_ANCHORS=25 across multiple kinds, a named high-degree entry of EACH
 * contributing kind survives (no single kind floods all 25 slots); {@code omittedCount} = total − kept;
 * {@code truncated=true}; deterministic across two builds.
 */
class ArchitectureReadModelEntrypointsBalancingTest {

    private final ArchitectureReadModel readModel = new ArchitectureReadModel();

    /**
     * Build a snapshot with 40 {@code web.mapping} entrypoints (the flooding kind), plus a few
     * {@code java.class} servlet types and {@code struts.action}s. Each kind has a designated HIGH-degree
     * member so per-kind degree ordering is observable. web.mapping alone would fill all 25 slots without
     * balancing.
     */
    private GraphSnapshot snapshot() {
        ArchitectureFixtures.Builder b = ArchitectureFixtures.builder();
        // 40 web.mapping entrypoints; m00 is the highest-degree of its kind.
        for (int i = 0; i < 40; i++) {
            String id = "web.mapping:#" + String.format("%02d", i);
            b.add(id, "web.mapping", "map" + i, ArchitecturalRole.ENTRY);
        }
        // 3 java.class servlet types (role.entry); jc-high is highest-degree of its kind.
        b.add("java.class:com.acme.AServlet", "java.class", "AServlet", ArchitecturalRole.ENTRY);
        b.add("java.class:com.acme.BServlet", "java.class", "BServlet", ArchitecturalRole.ENTRY);
        b.add("java.class:com.acme.CServlet", "java.class", "CServlet", ArchitecturalRole.ENTRY);
        // 3 struts.action entrypoints; sa-high is highest-degree of its kind.
        b.add("struts.action:/a", "struts.action", "actionA", ArchitecturalRole.ENTRY);
        b.add("struts.action:/b", "struts.action", "actionB", ArchitecturalRole.ENTRY);
        b.add("struts.action:/c", "struts.action", "actionC", ArchitecturalRole.ENTRY);
        // Give a designated high-degree member of EACH kind many incoming links (degree).
        addDegree(b, "web.mapping:#00", 30);
        addDegree(b, "java.class:com.acme.AServlet", 20);
        addDegree(b, "struts.action:/a", 10);
        return b.buildNoUnboundedScan();
    }

    private static void addDegree(ArchitectureFixtures.Builder b, String targetId, int count) {
        String key = targetId.replaceAll("[^A-Za-z0-9]", "_");
        for (int i = 0; i < count; i++) {
            String src = "java.method:deg." + key + "#m" + i + "()";
            b.add(src, "java.method", "deg" + i, null);
            b.link(src, targetId, "calls");
        }
    }

    @Test
    void keepsAHighDegreeEntryOfEachKindWithoutFloodingAndReportsOmittedCount() {
        AnchorList entrypoints = readModel.overview(snapshot(),
                ArchitectureFixtures.manifest(46, Map.of(), Map.of()), null).entrypoints();

        assertThat(entrypoints.anchors()).hasSize(ArchitectureReadModel.MAX_ANCHORS);
        Set<String> keptKinds = kinds(entrypoints.anchors());
        // No single kind floods all 25 slots: every contributing kind survives.
        assertThat(keptKinds).contains("web.mapping", "java.class", "struts.action");
        // The designated high-degree member of EACH kind survives.
        assertThat(ids(entrypoints.anchors())).contains(
                "web.mapping:#00", "java.class:com.acme.AServlet", "struts.action:/a");
        // gate-4 fix #6 (4b I-2): EXACT per-kind kept distribution. Round-robin in kind-ASC order
        // (java.class, struts.action, web.mapping): the two small kinds (3 each) exhaust after 3 passes
        // contributing 3+3=6; the remaining 25−6=19 slots all go to web.mapping → 19/3/3.
        Map<String, Long> distribution = entrypoints.anchors().stream()
                .collect(java.util.stream.Collectors.groupingBy(ArchitectureAnchor::kind,
                        java.util.stream.Collectors.counting()));
        assertThat(distribution).containsExactlyInAnyOrderEntriesOf(Map.of(
                "web.mapping", 19L, "java.class", 3L, "struts.action", 3L));
        // Total qualifying entrypoints = 40 + 3 + 3 = 46; kept = 25; omittedCount = 21.
        assertThat(entrypoints.truncated()).isTrue();
        assertThat(entrypoints.omittedCount()).isEqualTo(46 - ArchitectureReadModel.MAX_ANCHORS);
    }

    @Test
    void exactlyMaxAnchorsEntrypointsAreAllKeptWithNoTruncation() {
        // gate-4 fix #6 (4b I-3): the no-truncation boundary — exactly MAX_ANCHORS qualifying entrypoints
        // are ALL kept, omittedCount=0, truncated=false (the balancing path is bypassed at the cap).
        AnchorList entrypoints = readModel.overview(entrypointFixture(ArchitectureReadModel.MAX_ANCHORS),
                ArchitectureFixtures.manifest(ArchitectureReadModel.MAX_ANCHORS, Map.of(), Map.of()), null)
                .entrypoints();

        assertThat(entrypoints.anchors()).hasSize(ArchitectureReadModel.MAX_ANCHORS);
        assertThat(entrypoints.truncated()).isFalse();
        assertThat(entrypoints.omittedCount()).isZero();
    }

    @Test
    void oneOverMaxAnchorsTruncatesByExactlyOne() {
        // gate-4 fix #6 (4b I-3): the just-over boundary — MAX_ANCHORS+1 qualifying entrypoints keep
        // MAX_ANCHORS and report omittedCount=1, truncated=true.
        AnchorList entrypoints = readModel.overview(entrypointFixture(ArchitectureReadModel.MAX_ANCHORS + 1),
                ArchitectureFixtures.manifest(ArchitectureReadModel.MAX_ANCHORS + 1, Map.of(), Map.of()), null)
                .entrypoints();

        assertThat(entrypoints.anchors()).hasSize(ArchitectureReadModel.MAX_ANCHORS);
        assertThat(entrypoints.truncated()).isTrue();
        assertThat(entrypoints.omittedCount()).isEqualTo(1);
    }

    @Test
    void underMaxAnchorsKeepsLegacyDegreeRankedOrderUntouched() {
        // gate-4 fix #7 (4a #4): when qualifying entrypoints are ≤ MAX_ANCHORS the balancing path is a no-op —
        // the list is the legacy degree-desc/id-asc order with NO truncation, regardless of kind mix. Build a
        // 6-entry mixed-kind fixture (web.mapping + java.class + struts.action) with distinct degrees and
        // assert the exact degree-ranked order.
        ArchitectureFixtures.Builder b = ArchitectureFixtures.builder();
        b.add("web.mapping:#hi", "web.mapping", "mhi", ArchitecturalRole.ENTRY);
        b.add("java.class:com.acme.MidServlet", "java.class", "MidServlet", ArchitecturalRole.ENTRY);
        b.add("struts.action:/lo", "struts.action", "actionLo", ArchitecturalRole.ENTRY);
        b.add("web.mapping:#lo", "web.mapping", "mlo", ArchitecturalRole.ENTRY);
        addDegree(b, "web.mapping:#hi", 9);
        addDegree(b, "java.class:com.acme.MidServlet", 5);
        addDegree(b, "struts.action:/lo", 2);
        addDegree(b, "web.mapping:#lo", 2);
        GraphSnapshot snapshot = b.buildNoUnboundedScan();

        AnchorList entrypoints = readModel.overview(snapshot,
                ArchitectureFixtures.manifest(4, Map.of(), Map.of()), null).entrypoints();

        assertThat(entrypoints.truncated()).isFalse();
        assertThat(entrypoints.omittedCount()).isZero();
        // Pure degree-desc, then id-asc tie-break (struts.action:/lo < web.mapping:#lo): no per-kind reshuffle.
        assertThat(ids(entrypoints.anchors())).containsExactly(
                "web.mapping:#hi", "java.class:com.acme.MidServlet", "struts.action:/lo", "web.mapping:#lo");
    }

    /** A single-kind fixture of exactly {@code n} {@code web.mapping} entrypoints (degree-distinct ids). */
    private GraphSnapshot entrypointFixture(int n) {
        ArchitectureFixtures.Builder b = ArchitectureFixtures.builder();
        for (int i = 0; i < n; i++) {
            b.add("web.mapping:#" + String.format("%03d", i), "web.mapping", "map" + i,
                    ArchitecturalRole.ENTRY);
        }
        return b.buildNoUnboundedScan();
    }

    @Test
    void isByteDeterministicAcrossTwoIndependentBuilds() {
        AnchorList first = readModel.overview(snapshot(),
                ArchitectureFixtures.manifest(46, Map.of(), Map.of()), null).entrypoints();
        AnchorList second = readModel.overview(snapshot(),
                ArchitectureFixtures.manifest(46, Map.of(), Map.of()), null).entrypoints();

        assertThat(ids(second.anchors())).isEqualTo(ids(first.anchors()));
        assertThat(second.omittedCount()).isEqualTo(first.omittedCount());
    }

    private static List<String> ids(List<ArchitectureAnchor> anchors) {
        return anchors.stream().map(ArchitectureAnchor::id).toList();
    }

    private static Set<String> kinds(List<ArchitectureAnchor> anchors) {
        return anchors.stream().map(ArchitectureAnchor::kind).collect(java.util.stream.Collectors.toSet());
    }
}
