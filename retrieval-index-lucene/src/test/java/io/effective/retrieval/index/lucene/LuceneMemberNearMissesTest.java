package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 521 (FR-002, FR-003): for a member name with a written owner, near-misses at one distance are ordered by the
 * trailing and then leading segments their owner (the stored qualified name before {@code #}, else before the last
 * {@code .}) shares with the written owner. Every artifact carrying the simple name is collected, as in 520.
 *
 * <p>Each fixture is built so that 317's order really does lose the owner's member (TQ-002): the decoys' ids sort
 * before it. The 3-argument read on the same index is asserted to keep 317's order.
 */
class LuceneMemberNearMissesTest {

    private static final String OUTER_BUILD = "java.method:com.acme.ledger.Outer#build()";
    private static final String OUTER_BUILD_INT = "java.method:com.acme.ledger.Outer#build(int)";
    private static final String A_BUILD = "java.method:a.A#build()";
    private static final String B_BUILDER = "java.method:a.B#builder()";
    private static final String OTHER_BUILDX = "java.method:com.other.Outer#buildX()";

    /** The owner's {@code build()} and three decoys, all within distance 2 of {@code build} and {@code buildr}. */
    private static List<Artifact> buildFixture() {
        return new ArrayList<>(List.of(
                method(OUTER_BUILD, "build"),
                method(A_BUILD, "build"),
                method(B_BUILDER, "builder"),
                method(OTHER_BUILDX, "buildX")));
    }

    private static LuceneArtifactSearch index(List<Artifact> artifacts) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.index(artifacts, "gen-1");
        return lucene;
    }

    private static List<String> ids(List<NearMissCandidate> rows) {
        return rows.stream().map(NearMissCandidate::artifactId).toList();
    }

    // --- US1-1..3, US1-6: the owner's member leads ----------------------------------------------------------------

    @Test
    void aMemberTypoUnderTheFullOwnerListsTheOwnersMemberFirst() {
        LuceneArtifactSearch lucene = index(buildFixture());

        assertThat(ids(lucene.resolveSymbolMemberNearMisses("buildr", null, 5, "com.acme.ledger.Outer")))
                .containsExactly(OUTER_BUILD, OTHER_BUILDX, A_BUILD, B_BUILDER);
        assertThat(ids(lucene.resolveSymbolNearMisses("buildr", null, 5)))
                .as("317 on the same index: a.A's id sorts first")
                .containsExactly(A_BUILD, OUTER_BUILD, B_BUILDER, OTHER_BUILDX);
    }

    @Test
    void aShortOwnerCreditsEveryOwnerEndingInIt() {
        LuceneArtifactSearch lucene = index(buildFixture());

        assertThat(ids(lucene.resolveSymbolMemberNearMisses("buildr", null, 5, "Outer")))
                .containsExactly(OUTER_BUILD, OTHER_BUILDX, A_BUILD, B_BUILDER);
    }

    @Test
    void aWrongOwnerPackageListsTheOwnersMemberFirstAndKeepsDistanceFirst() {
        LuceneArtifactSearch lucene = index(buildFixture());

        List<NearMissCandidate> rows = lucene.resolveSymbolMemberNearMisses("build", null, 5, "com.acme.zz.Outer");

        assertThat(ids(rows)).containsExactly(OUTER_BUILD, A_BUILD, OTHER_BUILDX, B_BUILDER);
        assertThat(rows.getFirst()).isEqualTo(new NearMissCandidate("build", 0, OUTER_BUILD));
        assertThat(rows).extracting(NearMissCandidate::distance).containsExactly(0, 0, 1, 2);
    }

    @Test
    void overloadsOfTheWrittenOwnerTieOnOverlapAndKeep317sOrder() {
        List<Artifact> artifacts = buildFixture();
        artifacts.add(method(OUTER_BUILD_INT, "build"));
        LuceneArtifactSearch lucene = index(artifacts);

        assertThat(ids(lucene.resolveSymbolMemberNearMisses("build", null, 5, "com.acme.ledger.Outer")))
                .containsExactly(OUTER_BUILD, OUTER_BUILD_INT, A_BUILD, OTHER_BUILDX, B_BUILDER);
    }

    @Test
    void aFieldUnderAWrongOwnerPackageLeads() {
        String ledgerTotal = "java.field:com.acme.ledger.Outer#total";
        String aTotal = "java.field:a.A#total";
        LuceneArtifactSearch lucene = index(List.of(
                artifact(ledgerTotal, "java.field", "total", "com.acme.ledger.Outer#total"),
                artifact(aTotal, "java.field", "total", "a.A#total")));

        assertThat(ids(lucene.resolveSymbolMemberNearMisses("total", null, 5, "com.acme.zz.Outer")))
                .containsExactly(ledgerTotal, aTotal);
        assertThat(ids(lucene.resolveSymbolNearMisses("total", null, 5))).containsExactly(aTotal, ledgerTotal);
    }

    // --- US1-4: the 200-hit cut ------------------------------------------------------------------------------------

    @Test
    void anOwnersMemberBehindTwoHundredSameNameMembersIsStillCollected() {
        String panelLink = "java.method:com.acme.view.Panel#link()";
        List<Artifact> artifacts = new ArrayList<>(sameNameMethods("link", 205));
        artifacts.add(method(panelLink, "link"));
        LuceneArtifactSearch lucene = index(artifacts);

        assertThat(ids(lucene.resolveSymbolNearMisses("link", null, 5)))
                .as("precondition: the fuzzy read's 200-hit collection drops the last-indexed member")
                .doesNotContain(panelLink)
                .hasSize(5);
        List<NearMissCandidate> rows = lucene.resolveSymbolMemberNearMisses("link", null, 5, "com.acme.zz.Panel");
        assertThat(ids(rows).getFirst()).isEqualTo(panelLink);
        assertThat(rows).hasSize(5);
    }

    @Test
    void theMemberReadIsBoundedByTheExactReadsCeiling() {
        String panelLink = "java.method:com.acme.view.Panel#link()";
        List<Artifact> artifacts = new ArrayList<>(sameNameMethods("link", 205));
        artifacts.add(method(panelLink, "link"));
        LuceneArtifactSearch lucene = index(artifacts);
        lucene.setResolveCollectorCapForTests(204);

        assertThat(ids(lucene.resolveSymbolMemberNearMisses("link", null, 5, "com.acme.zz.Panel")))
                .doesNotContain(panelLink)
                .hasSize(5);
    }

    // --- the keys --------------------------------------------------------------------------------------------------

    @Test
    void aDistanceZeroRowWhoseOwnerSharesNothingPrecedesADistanceOneRowUnderTheWrittenOwner() {
        String exact = "java.method:z.Q#buildr()";
        LuceneArtifactSearch lucene = index(List.of(method(exact, "buildr"), method(OUTER_BUILD, "build")));

        assertThat(lucene.resolveSymbolMemberNearMisses("buildr", null, 5, "com.acme.ledger.Outer"))
                .containsExactly(new NearMissCandidate("buildr", 0, exact), new NearMissCandidate("build", 1, OUTER_BUILD));
    }

    @Test
    void theOwnersTailOutranksItsHead() {
        // For written owner com.acme.zz.Outer: org.x.Outer shares the tail (1, 0), com.acme.Inner the head (0, 2).
        // 317 would put com.acme.Inner first by id.
        String tail = "java.method:org.x.Outer#build()";
        String head = "java.method:com.acme.Inner#build()";
        LuceneArtifactSearch lucene = index(List.of(method(tail, "build"), method(head, "build")));

        assertThat(ids(lucene.resolveSymbolMemberNearMisses("build", null, 5, "com.acme.zz.Outer")))
                .containsExactly(tail, head);
        assertThat(ids(lucene.resolveSymbolNearMisses("build", null, 5))).containsExactly(head, tail);
    }

    @Test
    void theOwnerIsComparedNotTheWholeQualifiedName() {
        // Compared whole, both stored names end in "...#build()": no shared tail, three shared head segments each, and
        // Alpha's id would lead. Compared by owner, Outer shares all four segments and Alpha none at the tail.
        String alpha = "java.method:com.acme.ledger.Alpha#build()";
        LuceneArtifactSearch lucene = index(List.of(method(OUTER_BUILD, "build"), method(alpha, "build")));

        assertThat(ids(lucene.resolveSymbolMemberNearMisses("buildr", null, 5, "com.acme.ledger.Outer")))
                .containsExactly(OUTER_BUILD, alpha);
    }

    @Test
    void aDottedParameterTypeIsNotTakenForTheOwner() {
        // Cut at the last dot instead of the hash, the decoy's "owner" would end ...acme.ledger.Outer (three shared
        // trailing segments) and the real row's would be com.acme.ledger (none), so the decoy would lead.
        String decoy = "java.method:a.X#build(com.acme.ledger.Outer.Inner)";
        LuceneArtifactSearch lucene = index(List.of(method(OUTER_BUILD, "build"), method(decoy, "build")));

        assertThat(ids(lucene.resolveSymbolMemberNearMisses("build", null, 5, "com.acme.ledger.Outer")))
                .containsExactly(OUTER_BUILD, decoy);
    }

    @Test
    void anEmptyOwnerSortsAfterARowThatSharesOneSegment() {
        // The sharing row shares exactly one trailing segment, and the empty-owner row's id sorts before it, so an
        // empty owner credited with even one segment would tie on overlap and lead by id.
        String bare = "doc.section:build";
        String shares = "java.method:x.Outer#build()";
        LuceneArtifactSearch lucene = index(List.of(
                artifact(bare, "doc.section", "build", "build"), method(shares, "build")));

        assertThat(ids(lucene.resolveSymbolMemberNearMisses("build", null, 5, "com.acme.zz.Outer")))
                .containsExactly(shares, bare);
    }

    // --- kind, dedup, guards ---------------------------------------------------------------------------------------

    @Test
    void aKindHintNarrowsTheSameNameReadAsItNarrowsTheFuzzyRead() {
        List<Artifact> artifacts = new ArrayList<>(sameNameMethods("link", 205));
        String panelLink = "java.field:com.acme.view.Panel#link";
        artifacts.add(artifact(panelLink, "java.field", "link", "com.acme.view.Panel#link"));
        LuceneArtifactSearch lucene = index(artifacts);

        assertThat(ids(lucene.resolveSymbolMemberNearMisses("link", "java.field", 5, "com.acme.zz.Panel")))
                .containsExactly(panelLink);
    }

    @Test
    void aRowFoundByBothReadsAppearsOnce() {
        LuceneArtifactSearch lucene = index(List.of(method(A_BUILD, "build")));

        assertThat(lucene.resolveSymbolMemberNearMisses("build", null, 5, "a.A"))
                .containsExactly(new NearMissCandidate("build", 0, A_BUILD));
    }

    @Test
    void aNullOrBlankOwnerIs317sReadAndTheEmptyGuardsHold() {
        LuceneArtifactSearch lucene = index(buildFixture());
        List<NearMissCandidate> legacy = lucene.resolveSymbolNearMisses("buildr", null, 5);

        assertThat(lucene.resolveSymbolMemberNearMisses("buildr", null, 5, null)).isEqualTo(legacy);
        assertThat(lucene.resolveSymbolMemberNearMisses("buildr", null, 5, "  ")).isEqualTo(legacy);
        assertThat(lucene.resolveSymbolMemberNearMisses("  ", null, 5, "a.A")).isEmpty();
        assertThat(lucene.resolveSymbolMemberNearMisses("buildr", null, 0, "a.A")).isEmpty();
        assertThat(new LuceneArtifactSearch().resolveSymbolMemberNearMisses("buildr", null, 5, "a.A")).isEmpty();
    }

    // --- fixtures --------------------------------------------------------------------------------------------------

    private static List<Artifact> sameNameMethods(String name, int count) {
        List<Artifact> methods = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            methods.add(method("java.method:" + String.format("a.M%03d", i) + "#" + name + "()", name));
        }
        return methods;
    }

    /** A method whose qualified name is its id without the kind prefix. */
    private static Artifact method(String id, String name) {
        return artifact(id, "java.method", name, id.substring("java.method:".length()));
    }

    private static Artifact artifact(String id, String kind, String name, String qn) {
        Evidence evidence = new Evidence("p", "F.java", 1, 1, name, "x", Confidence.EXACT);
        return new Artifact(id, kind, "root", name, qn, "s", "t", "F.java:L1", Map.of(), "p", "gen-1",
                List.of(evidence));
    }
}
