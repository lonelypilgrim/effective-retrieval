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
 * Feature 520 (FR-002, FR-003): for a dotted type name, near-misses at one distance are ordered by the trailing and
 * then leading qualified-name segments they share with the written name, and every artifact carrying the simple name
 * is collected, so neither 317's name-and-id tie-break nor the 200-hit fuzzy collection can drop the class.
 *
 * <p>Each fixture is built so that 317's order really does lose the class (TQ-002): the decoys carry the same simple
 * name, and their ids sort before the class's. The 3-argument read on the same index is asserted to keep 317's
 * order, so the dotted behaviour is shown to be new rather than accidental.
 */
class LuceneDottedNearMissesTest {

    private static final String RECORD = "java.record:com.acme.ledger.Outer.Builder";
    private static final String CLASS_AX = "java.class:a.x.Builder";
    private static final String CLASS_OTHER = "java.class:org.other.Builder";
    private static final String CTOR = "java.constructor:com.acme.ledger.Outer.Builder#<init>()";
    private static final String DOC = "doc.section:docs/guide.md#builder";
    private static final String FIELD = "java.field:a.Config#BUILDER";
    private static final String METHOD = "java.method:a.Factory#builder()";

    /** Six decoys sorting before the record under 317's (distance, lowercase name, id) order. */
    private static List<Artifact> builderFixture() {
        return List.of(
                artifact(RECORD, "java.record", "Builder", "com.acme.ledger.Outer.Builder"),
                artifact(CLASS_AX, "java.class", "Builder", "a.x.Builder"),
                artifact(CLASS_OTHER, "java.class", "Builder", "org.other.Builder"),
                artifact(CTOR, "java.constructor", "Builder", "com.acme.ledger.Outer.Builder#<init>()"),
                artifact(DOC, "doc.section", "builder", "docs/guide.md#builder"),
                artifact(FIELD, "java.field", "BUILDER", "a.Config#BUILDER"),
                artifact(METHOD, "java.method", "builder", "a.Factory#builder()"));
    }

    private static LuceneArtifactSearch index(List<Artifact> artifacts) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.index(artifacts, "gen-1");
        return lucene;
    }

    private static List<String> ids(List<NearMissCandidate> rows) {
        return rows.stream().map(NearMissCandidate::artifactId).toList();
    }

    // --- US1-1: the class leads, and every other row keeps a deterministic place ----------------------------------

    @Test
    void aWrongPackageNameListsTheClassItNamedFirst() {
        LuceneArtifactSearch lucene = index(builderFixture());

        List<NearMissCandidate> rows = lucene.resolveSymbolNearMisses("Builder", null, 5,
                "com.acme.zz514.Outer.Builder");

        // record: suffix 2, prefix 2 | a.x / org.other: suffix 1 | ctor: suffix 0, prefix 2 | then 317 by id.
        assertThat(ids(rows)).containsExactly(RECORD, CLASS_AX, CLASS_OTHER, CTOR, DOC);
        assertThat(rows).allSatisfy(row -> assertThat(row.distance()).isZero());
        assertThat(rows.getFirst()).isEqualTo(new NearMissCandidate("Builder", 0, RECORD));
    }

    @Test
    void theUndottedReadOnTheSameIndexStillLosesTheClassUnder317sOrder() {
        LuceneArtifactSearch lucene = index(builderFixture());

        assertThat(ids(lucene.resolveSymbolNearMisses("Builder", null, 5)))
                .containsExactly(DOC, CLASS_AX, CLASS_OTHER, CTOR, FIELD);
        assertThat(ids(lucene.resolveSymbolNearMisses("Builder", null, 5, null)))
                .as("a null dotted name is the 3-argument read")
                .containsExactly(DOC, CLASS_AX, CLASS_OTHER, CTOR, FIELD);
        assertThat(ids(lucene.resolveSymbolNearMisses("Builder", null, 5, "  ")))
                .as("a blank dotted name is the 3-argument read")
                .containsExactly(DOC, CLASS_AX, CLASS_OTHER, CTOR, FIELD);
    }

    // --- US1-2: shared leading segments break a suffix tie ------------------------------------------------------

    @Test
    void theSharedPackageHeadBreaksATieOnTheSimpleName() {
        String acme = "java.class:com.acme.ledger.Invoice";
        String other = "java.class:a.other.Invoice";
        LuceneArtifactSearch lucene = index(List.of(
                artifact(acme, "java.class", "Invoice", "com.acme.ledger.Invoice"),
                artifact(other, "java.class", "Invoice", "a.other.Invoice")));

        assertThat(ids(lucene.resolveSymbolNearMisses("Invoice", null, 5, "com.acme.billing.Invoice")))
                .containsExactly(acme, other);
        assertThat(ids(lucene.resolveSymbolNearMisses("Invoice", null, 5)))
                .as("317's id order puts a.other first")
                .containsExactly(other, acme);
    }

    @Test
    void theTailOutranksTheHead() {
        // The nested class shares the tail Outer.Builder but no head; the top-level one shares the head com.acme.
        String nested = "java.class:org.x.Outer.Builder";
        String sameHead = "java.class:com.acme.Builder";
        LuceneArtifactSearch lucene = index(List.of(
                artifact(nested, "java.class", "Builder", "org.x.Outer.Builder"),
                artifact(sameHead, "java.class", "Builder", "com.acme.Builder")));

        assertThat(ids(lucene.resolveSymbolNearMisses("Builder", null, 5, "com.acme.zz.Outer.Builder")))
                .containsExactly(nested, sameHead);
    }

    // --- US1-3: the 200-hit fuzzy collection can no longer drop the class ----------------------------------------

    @Test
    void aClassBehindTwoHundredSameNameRowsIsStillCollected() {
        String panelLink = "java.class:com.acme.view.Panel.Link";
        List<Artifact> artifacts = new ArrayList<>(sameNameMethods("link", 205));
        artifacts.add(artifact(panelLink, "java.class", "Link", "com.acme.view.Panel.Link"));
        LuceneArtifactSearch lucene = index(artifacts);

        assertThat(ids(lucene.resolveSymbolNearMisses("Link", null, 5)))
                .as("precondition: the fuzzy read's 200-hit collection drops the last-indexed class")
                .doesNotContain(panelLink)
                .hasSize(5);
        List<NearMissCandidate> rows = lucene.resolveSymbolNearMisses("Link", null, 5, "com.acme.zz.Panel.Link");
        assertThat(ids(rows).getFirst()).isEqualTo(panelLink);
        assertThat(rows).hasSize(5);
    }

    @Test
    void theSameNameReadIsBoundedByTheExactReadsCeilingNotUnbounded() {
        // The same 206 same-name rows with the exact read's ceiling lowered below them: the last-indexed class falls
        // outside both collections, so the same-name read honours the instance's ceiling (the test above is the
        // positive control at the default ceiling).
        String panelLink = "java.class:com.acme.view.Panel.Link";
        List<Artifact> artifacts = new ArrayList<>(sameNameMethods("link", 205));
        artifacts.add(artifact(panelLink, "java.class", "Link", "com.acme.view.Panel.Link"));
        LuceneArtifactSearch lucene = index(artifacts);
        lucene.setResolveCollectorCapForTests(204);

        List<NearMissCandidate> rows = lucene.resolveSymbolNearMisses("Link", null, 5, "com.acme.zz.Panel.Link");
        assertThat(ids(rows)).doesNotContain(panelLink).hasSize(5);
    }

    // --- US1-4: the class comes before its own constructor -------------------------------------------------------

    @Test
    void theClassComesBeforeItsConstructor() {
        String type = "java.record:com.acme.ledger.Invoice";
        String ctor = "java.constructor:com.acme.ledger.Invoice#<init>()";
        LuceneArtifactSearch lucene = index(List.of(
                artifact(type, "java.record", "Invoice", "com.acme.ledger.Invoice"),
                artifact(ctor, "java.constructor", "Invoice", "com.acme.ledger.Invoice#<init>()")));

        assertThat(ids(lucene.resolveSymbolNearMisses("Invoice", null, 5, "com.acme.zz.Invoice")))
                .containsExactly(type, ctor);
        assertThat(ids(lucene.resolveSymbolNearMisses("Invoice", null, 5)))
                .as("317: java.constructor sorts before java.record by id")
                .containsExactly(ctor, type);
    }

    // --- edge cases ------------------------------------------------------------------------------------------------

    @Test
    void aBlankStoredQualifiedNameSortsAfterEveryRowThatSharesASegment() {
        String blank = "java.class:a.Blank";
        // The sharing row shares exactly one segment and its id sorts after the blank row's, so a blank name
        // credited with even one segment would tie on overlap and lead by id (sabotage plant 8).
        String shares = "java.class:z.Builder";
        LuceneArtifactSearch lucene = index(List.of(
                artifact(blank, "java.class", "Builder", ""),
                artifact(shares, "java.class", "Builder", "z.Builder")));

        assertThat(ids(lucene.resolveSymbolNearMisses("Builder", null, 5, "com.acme.zz.Outer.Builder")))
                .containsExactly(shares, blank);
    }

    @Test
    void distanceStaysTheFirstKey() {
        // "Buildr" is one edit from "Builder" and from nothing else here. The distance-1 row with the best overlap
        // still sorts after a distance-0 row that shares nothing.
        String exactTail = "java.class:com.acme.ledger.Outer.Builder";
        String sameName = "java.class:zz.Buildr";
        LuceneArtifactSearch lucene = index(List.of(
                artifact(exactTail, "java.class", "Builder", "com.acme.ledger.Outer.Builder"),
                artifact(sameName, "java.class", "Buildr", "zz.Buildr")));

        List<NearMissCandidate> rows = lucene.resolveSymbolNearMisses("Buildr", null, 5, "com.acme.zz.Outer.Buildr");

        assertThat(rows).containsExactly(
                new NearMissCandidate("Buildr", 0, sameName),
                new NearMissCandidate("Builder", 1, exactTail));
    }

    @Test
    void aDistanceZeroRowThatSharesNothingStillPrecedesADistanceOneRowThatSharesTheWholeHead() {
        // Both rows share no trailing segment (a member ends in "#buildr()", a typo'd type in "builder"), so only
        // the distance can put the member first: an order that consulted the shared head before the distance
        // would put the type, which shares com.acme.zz.Outer, ahead of it.
        String member = "java.method:a.F#buildr()";
        String type = "java.class:com.acme.zz.Outer.Builder";
        LuceneArtifactSearch lucene = index(List.of(
                artifact(member, "java.method", "buildr", "a.F#buildr()"),
                artifact(type, "java.class", "Builder", "com.acme.zz.Outer.Builder")));

        assertThat(lucene.resolveSymbolNearMisses("Buildr", null, 5, "com.acme.zz.Outer.Buildr"))
                .containsExactly(new NearMissCandidate("buildr", 0, member), new NearMissCandidate("Builder", 1, type));
    }

    @Test
    void rowsAtOneTypoDistanceAreOrderedByOverlapToo() {
        // Both rows are one edit from "Buildr", and neither can share the written last segment "buildr". The shared
        // head com.acme puts com.acme.y.Builder first, where 317's id order puts a.Builder first.
        String sameHead = "java.class:com.acme.y.Builder";
        String plain = "java.class:a.Builder";
        LuceneArtifactSearch lucene = index(List.of(
                artifact(sameHead, "java.class", "Builder", "com.acme.y.Builder"),
                artifact(plain, "java.class", "Builder", "a.Builder")));

        assertThat(lucene.resolveSymbolNearMisses("Buildr", null, 5, "com.acme.zz.Outer.Buildr"))
                .containsExactly(new NearMissCandidate("Builder", 1, sameHead), new NearMissCandidate("Builder", 1, plain));
        assertThat(ids(lucene.resolveSymbolNearMisses("Buildr", null, 5))).containsExactly(plain, sameHead);
    }

    @Test
    void aKindHintNarrowsTheSameNameReadAsItNarrowsTheFuzzyRead() {
        List<Artifact> artifacts = new ArrayList<>(sameNameMethods("link", 205));
        String panelLink = "java.class:com.acme.view.Panel.Link";
        artifacts.add(artifact(panelLink, "java.class", "Link", "com.acme.view.Panel.Link"));
        LuceneArtifactSearch lucene = index(artifacts);

        List<NearMissCandidate> rows = lucene.resolveSymbolNearMisses("Link", "java.class", 5,
                "com.acme.zz.Panel.Link");

        assertThat(ids(rows)).containsExactly(panelLink);
    }

    @Test
    void anArtifactFoundByBothReadsAppearsOnce() {
        LuceneArtifactSearch lucene = index(builderFixture());

        List<String> all = ids(lucene.resolveSymbolNearMisses("Builder", null, 50, "com.acme.zz514.Outer.Builder"));

        assertThat(all).doesNotHaveDuplicates().hasSize(7);
    }

    @Test
    void aBlankSimpleNameOrANonPositiveCapScansNothing() {
        LuceneArtifactSearch lucene = index(builderFixture());

        assertThat(lucene.resolveSymbolNearMisses(" ", null, 5, "com.acme.zz.Builder")).isEmpty();
        assertThat(lucene.resolveSymbolNearMisses("Builder", null, 0, "com.acme.zz.Builder")).isEmpty();
        assertThat(new LuceneArtifactSearch().resolveSymbolNearMisses("Builder", null, 5, "com.acme.zz.Builder"))
                .as("no index")
                .isEmpty();
    }

    // --- fixtures --------------------------------------------------------------------------------------------------

    private static List<Artifact> sameNameMethods(String name, int count) {
        List<Artifact> methods = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            String owner = String.format("a.M%03d", i);
            methods.add(artifact("java.method:" + owner + "#" + name + "()", "java.method", name,
                    owner + "#" + name + "()"));
        }
        return methods;
    }

    private static Artifact artifact(String id, String kind, String name, String qn) {
        Evidence evidence = new Evidence("p", "F.java", 1, 1, name, "x", Confidence.EXACT);
        return new Artifact(id, kind, "root", name, qn, "s", "t", "F.java:L1", Map.of(), "p", "gen-1",
                List.of(evidence));
    }
}
