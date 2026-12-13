package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.structural.Cardinality;
import io.effective.retrieval.core.api.model.structural.MatchStyle;
import io.effective.retrieval.core.api.model.structural.StructuralAttribute;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 515 (FR-002, FR-003, FR-004, FR-005, FR-010): the token near-miss read behind
 * {@code resolve_symbol}'s {@code tokenNearMisses}.
 *
 * <p>Each FR-002 clause and each FR-003 ordering leg has a fixture in which only that rule decides
 * the outcome (TQ-001). Rows are asserted as whole records, in order (TQ-003).
 */
class LuceneTokenNearMissReadTest {

    // --- FR-002 qualification -------------------------------------------------------------------

    @Test
    void aNameWhosePiecesAreAStrictSubsetQualifiesWithTheAddedPieces() {
        LuceneArtifactSearch lucene = indexed(
                artifact("sql.table:CUSTODY_TXN", "sql.table", "CUSTODY_TXN"),
                artifact("java.class:a.D1", "java.class", "D1"));

        assertThat(lucene.resolveSymbolTokenNearMisses("CUSTODY_TXN_V2", null, 5))
                .isEqualTo(hits(false, row("CUSTODY_TXN", "sql.table:CUSTODY_TXN", "v", "2")));
    }

    @Test
    void theSamePiecesInAnotherOrderQualifyWithNoAddedPieces() {
        LuceneArtifactSearch lucene = indexed(artifact("sql.table:CUSTODY_TXN", "sql.table", "CUSTODY_TXN"));

        assertThat(lucene.resolveSymbolTokenNearMisses("TxnCustody", null, 5))
                .isEqualTo(hits(false, row("CUSTODY_TXN", "sql.table:CUSTODY_TXN")));
    }

    @Test
    void aNameWithAPieceTheRequestLacksDoesNotQualify() {
        // Superset: CUSTODY_TXN has `txn`, which `CustodyRecord` does not.
        LuceneArtifactSearch lucene = indexed(artifact("sql.table:CUSTODY_TXN", "sql.table", "CUSTODY_TXN"));

        assertThat(lucene.resolveSymbolTokenNearMisses("CustodyRecord", null, 5)).isEqualTo(hits(false));
    }

    @Test
    void aRecognisedKindHintNarrowsTheRows() {
        LuceneArtifactSearch lucene = indexed(
                artifact("sql.table:CUSTODY_TXN", "sql.table", "CUSTODY_TXN"),
                artifact("java.class:a.CustodyTxn", "java.class", "CustodyTxn"));

        assertThat(lucene.resolveSymbolTokenNearMisses("CUSTODY_TXN_V2", null, 5))
                .isEqualTo(hits(false,
                        row("CUSTODY_TXN", "sql.table:CUSTODY_TXN", "v", "2"),
                        row("CustodyTxn", "java.class:a.CustodyTxn", "v", "2")));
        assertThat(lucene.resolveSymbolTokenNearMisses("CUSTODY_TXN_V2", "java.class", 5))
                .isEqualTo(hits(false, row("CustodyTxn", "java.class:a.CustodyTxn", "v", "2")));
    }

    @Test
    void aCandidateNeedsTwoPiecesOfTwoOrMoreCharacters() {
        // Every one of these names has all its pieces inside the request; only the floor refuses them.
        // TxnV and DV2 have two pieces but only one of length 2 or more (a floor counted on all pieces
        // would admit them); V2 and Txn have fewer than two significant pieces.
        LuceneArtifactSearch lucene = indexed(
                artifact("java.class:a.V2", "java.class", "V2"),
                artifact("java.class:a.Txn", "java.class", "Txn"),
                artifact("java.class:a.TxnV", "java.class", "TxnV"),
                artifact("java.class:a.DV2", "java.class", "DV2"),
                artifact("sql.table:CUSTODY_TXN", "sql.table", "CUSTODY_TXN"));

        // Request pieces [custody, txn, dv, 2, v]: every refused name is inside it.
        assertThat(lucene.resolveSymbolTokenNearMisses("CustodyTxnDv2V", null, 5))
                .isEqualTo(hits(false, row("CUSTODY_TXN", "sql.table:CUSTODY_TXN", "dv", "2", "v")));
    }

    @Test
    void aNameRepeatingOnePieceHasOneDistinctPieceAndNeverQualifies() {
        // The floor counts DISTINCT pieces: OrderOrder is the set {order}, so it is refused even though every
        // piece is inside the request (pre-impl gate r1). OrderLine has two and qualifies.
        LuceneArtifactSearch lucene = indexed(
                artifact("java.class:a.OrderOrder", "java.class", "OrderOrder"),
                artifact("java.class:a.OrderLine", "java.class", "OrderLine"));

        assertThat(lucene.resolveSymbolTokenNearMisses("OrderOrderV2", null, 5)).isEqualTo(hits(false));
        assertThat(lucene.resolveSymbolTokenNearMisses("OrderOrderLineV2", null, 5))
                .isEqualTo(hits(false, row("OrderLine", "java.class:a.OrderLine", "v", "2")));
    }

    @Test
    void aStoredNameContainingWhitespaceNeverQualifies() {
        LuceneArtifactSearch lucene = indexed(
                artifact("doc.section:README#custody-txn", "doc.section", "Custody Txn"),
                artifact("sql.table:CUSTODY_TXN", "sql.table", "CUSTODY_TXN"));

        assertThat(lucene.resolveSymbolTokenNearMisses("CUSTODY_TXN_V2", null, 5))
                .isEqualTo(hits(false, row("CUSTODY_TXN", "sql.table:CUSTODY_TXN", "v", "2")));
    }

    @Test
    void piecesCompareCaseInsensitively() {
        LuceneArtifactSearch lucene = indexed(artifact("sql.table:CUSTODY_TXN", "sql.table", "CUSTODY_TXN"));

        assertThat(lucene.resolveSymbolTokenNearMisses("custodyTxnV2", null, 5))
                .isEqualTo(hits(false, row("CUSTODY_TXN", "sql.table:CUSTODY_TXN", "v", "2")));
    }

    @Test
    void theRequestKeepsOneCharacterAndDigitPiecesSoAVersionSuffixIsAnAddedPiece() {
        LuceneArtifactSearch lucene = indexed(
                artifact("java.class:com.acme.storage.MybatisStorageDao", "java.class", "MybatisStorageDao"));

        assertThat(lucene.resolveSymbolTokenNearMisses("MybatisStorageDaoV2", null, 5))
                .isEqualTo(hits(false,
                        row("MybatisStorageDao", "java.class:com.acme.storage.MybatisStorageDao", "v", "2")));
    }

    // --- FR-003 order and cap ---------------------------------------------------------------------

    @Test
    void fewerAddedPiecesSortFirst() {
        // By name alone OrderLine would lead ("orderline" < "orderlineitem").
        LuceneArtifactSearch lucene = indexed(
                artifact("java.class:a.OrderLine", "java.class", "OrderLine"),
                artifact("java.class:a.OrderLineItem", "java.class", "OrderLineItem"));

        assertThat(lucene.resolveSymbolTokenNearMisses("OrderLineItemV2", null, 5))
                .isEqualTo(hits(false,
                        row("OrderLineItem", "java.class:a.OrderLineItem", "v", "2"),
                        row("OrderLine", "java.class:a.OrderLine", "item", "v", "2")));
    }

    @Test
    void aContiguousNameSortsBeforeANonContiguousOneWithEqualAddedPieces() {
        // Both add one piece. By name OrderLine would lead; PaymentLine is contiguous in the request.
        LuceneArtifactSearch lucene = indexed(
                artifact("java.class:a.OrderLine", "java.class", "OrderLine"),
                artifact("java.class:a.PaymentLine", "java.class", "PaymentLine"));

        assertThat(lucene.resolveSymbolTokenNearMisses("OrderPaymentLine", null, 5))
                .isEqualTo(hits(false,
                        row("PaymentLine", "java.class:a.PaymentLine", "order"),
                        row("OrderLine", "java.class:a.OrderLine", "payment")));
    }

    @Test
    void contiguityIsComparedPieceByPieceNotOnJoinedStrings() {
        // Request pieces [orderline, order, xy, line]. OrderLine's pieces [order, line] are NOT adjacent
        // in it, although "orderline" occurs in the joined string. XyLine's [xy, line] are adjacent.
        // Both add two pieces; by name OrderLine would lead.
        LuceneArtifactSearch lucene = indexed(
                artifact("java.class:a.OrderLine", "java.class", "OrderLine"),
                artifact("java.class:a.XyLine", "java.class", "XyLine"));

        assertThat(lucene.resolveSymbolTokenNearMisses("Orderline_Order_Xy_Line", null, 5))
                .isEqualTo(hits(false,
                        row("XyLine", "java.class:a.XyLine", "orderline", "order"),
                        row("OrderLine", "java.class:a.OrderLine", "orderline", "xy")));
    }

    @Test
    void aDeclarationSortsBeforeAMemberOfTheSameName() {
        // The member's id sorts first ("db.column:" < "java.class:"), so without the declarations-first
        // leg it would lead on the id leg.
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.setStructuralAttributeProjection(Map.of("db.column", List.of(new StructuralAttribute(
                "db.column", "containingType", Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT))));
        lucene.index(List.of(
                artifact("db.column:ROLES.roleClassifier", "db.column", "roleClassifier",
                        Map.of("containingType", "ROLES")),
                artifact("java.class:a.RoleClassifier", "java.class", "RoleClassifier")), "gen-1");

        assertThat(lucene.resolveSymbolTokenNearMisses("RoleClassifierV2", null, 5))
                .isEqualTo(hits(false,
                        row("RoleClassifier", "java.class:a.RoleClassifier", "v", "2"),
                        row("roleClassifier", "db.column:ROLES.roleClassifier", "v", "2")));
    }

    @Test
    void namesCompareCaseInsensitivelyAfterTheStructuralLegs() {
        // Both contiguous, one added piece each. Case-insensitively alphaOrder leads; a case-sensitive
        // compare, or the id leg alone, would put OrderBeta first ('O' < 'a').
        LuceneArtifactSearch lucene = indexed(
                artifact("java.class:a.OrderBeta", "java.class", "OrderBeta"),
                artifact("java.class:a.alphaOrder", "java.class", "alphaOrder"));

        assertThat(lucene.resolveSymbolTokenNearMisses("AlphaOrderBeta", null, 5))
                .isEqualTo(hits(false,
                        row("alphaOrder", "java.class:a.alphaOrder", "beta"),
                        row("OrderBeta", "java.class:a.OrderBeta", "alpha")));
    }

    @Test
    void theArtifactIdBreaksTheLastTie() {
        // Indexed b before a, so Lucene's doc order disagrees with the id leg.
        LuceneArtifactSearch lucene = indexed(
                artifact("java.class:b.OrderLine", "java.class", "OrderLine"),
                artifact("java.class:a.OrderLine", "java.class", "OrderLine"));

        assertThat(lucene.resolveSymbolTokenNearMisses("OrderLineV2", null, 5))
                .isEqualTo(hits(false,
                        row("OrderLine", "java.class:a.OrderLine", "v", "2"),
                        row("OrderLine", "java.class:b.OrderLine", "v", "2")));
    }

    @Test
    void atMostTheRequestedNumberOfRowsIsReturned() {
        List<Artifact> artifacts = new ArrayList<>();
        for (String name : List.of("AlphaBeta", "AlphaGamma", "AlphaDelta", "BetaGamma", "BetaDelta",
                "GammaDelta", "AlphaEpsilon")) {
            artifacts.add(artifact("java.class:a." + name, "java.class", name));
        }
        LuceneArtifactSearch lucene = indexed(artifacts.toArray(Artifact[]::new));

        TokenNearMissHits hits = lucene.resolveSymbolTokenNearMisses("AlphaBetaGammaDeltaEpsilon", null, 5);

        assertThat(hits.rows()).extracting(TokenNearMissCandidate::name)
                .containsExactly("AlphaBeta", "BetaGamma", "GammaDelta", "AlphaDelta", "AlphaEpsilon");
        assertThat(hits.truncated()).isFalse();
    }

    @Test
    void addedPiecesKeepTheirWrittenOrderAndAppearOnce() {
        // Sorted would be [2, acme, v]; duplicated would repeat v and 2.
        LuceneArtifactSearch lucene = indexed(artifact("java.class:a.OrderLine", "java.class", "OrderLine"));

        assertThat(lucene.resolveSymbolTokenNearMisses("V2AcmeOrderLineV2", null, 5))
                .isEqualTo(hits(false, row("OrderLine", "java.class:a.OrderLine", "v", "2", "acme")));
    }

    @Test
    void artifactsSharingANameAcrossKindsAreEachTheirOwnRow() {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.setStructuralAttributeProjection(Map.of("java.method", List.of(new StructuralAttribute(
                "java.method", "containingType", Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT))));
        lucene.index(List.of(
                artifact("java.method:a.OrderLine#OrderLine()", "java.method", "OrderLine",
                        Map.of("containingType", "a.OrderLine")),
                artifact("java.class:a.OrderLine", "java.class", "OrderLine")), "gen-1");

        assertThat(lucene.resolveSymbolTokenNearMisses("OrderLineV2", null, 5))
                .isEqualTo(hits(false,
                        row("OrderLine", "java.class:a.OrderLine", "v", "2"),
                        row("OrderLine", "java.method:a.OrderLine#OrderLine()", "v", "2")));
    }

    @Test
    void repeatedReadsAreIdentical() {
        LuceneArtifactSearch lucene = indexed(
                artifact("java.class:a.OrderLine", "java.class", "OrderLine"),
                artifact("java.class:a.PaymentLine", "java.class", "PaymentLine"));
        TokenNearMissHits first = lucene.resolveSymbolTokenNearMisses("OrderPaymentLine", null, 5);

        for (int run = 0; run < 3; run++) {
            assertThat(lucene.resolveSymbolTokenNearMisses("OrderPaymentLine", null, 5)).isEqualTo(first);
        }
        assertThat(first.rows()).hasSize(2);
    }

    // --- FR-005 bounds and edges --------------------------------------------------------------------

    @Test
    void aBlankNameANonPositiveCapAndAnAbsentIndexScanNothing() {
        LuceneArtifactSearch lucene = indexed(artifact("java.class:a.OrderLine", "java.class", "OrderLine"));

        assertThat(lucene.resolveSymbolTokenNearMisses("  ", null, 5)).isEqualTo(hits(false));
        assertThat(lucene.resolveSymbolTokenNearMisses("___", null, 5)).isEqualTo(hits(false));
        assertThat(lucene.resolveSymbolTokenNearMisses("OrderLineV2", null, 0)).isEqualTo(hits(false));
        assertThat(new LuceneArtifactSearch().resolveSymbolTokenNearMisses("OrderLineV2", null, 5))
                .isEqualTo(hits(false));
        assertThat(lucene.tokenNearMissReadsForTests()).isEqualTo(3);
    }

    @Test
    void theNameScanBoundMarksTheReadTruncated() {
        // Term order is byte order: "AlphaBeta" < "GammaDelta". With room for one term only the first
        // is in the map.
        LuceneArtifactSearch lucene = indexed(
                artifact("java.class:a.GammaDelta", "java.class", "GammaDelta"),
                artifact("java.class:a.AlphaBeta", "java.class", "AlphaBeta"));
        lucene.setTokenNearMissCapsForTests(1, LuceneArtifactSearch.TOKEN_NEAR_MISS_NAME_CAP,
                LuceneArtifactSearch.TOKEN_NEAR_MISS_COLLECTOR_CAP);

        assertThat(lucene.resolveSymbolTokenNearMisses("AlphaBetaGammaDelta", null, 5))
                .isEqualTo(hits(true, row("AlphaBeta", "java.class:a.AlphaBeta", "gamma", "delta")));
    }

    @Test
    void theQualifyingNameBoundKeepsTheBestNamesAndMarksTheReadTruncated() {
        LuceneArtifactSearch lucene = indexed(
                artifact("java.class:a.OrderLine", "java.class", "OrderLine"),
                artifact("java.class:a.OrderLineItem", "java.class", "OrderLineItem"));
        lucene.setTokenNearMissCapsForTests(LuceneArtifactSearch.TOKEN_INDEX_MAX_NAMES, 1,
                LuceneArtifactSearch.TOKEN_NEAR_MISS_COLLECTOR_CAP);

        assertThat(lucene.resolveSymbolTokenNearMisses("OrderLineItemV2", null, 5))
                .isEqualTo(hits(true, row("OrderLineItem", "java.class:a.OrderLineItem", "v", "2")));
    }

    @Test
    void theDocumentBoundMarksTheReadTruncated() {
        LuceneArtifactSearch lucene = indexed(
                artifact("java.class:a.OrderLine", "java.class", "OrderLine"),
                artifact("java.class:b.OrderLine", "java.class", "OrderLine"));
        lucene.setTokenNearMissCapsForTests(LuceneArtifactSearch.TOKEN_INDEX_MAX_NAMES,
                LuceneArtifactSearch.TOKEN_NEAR_MISS_NAME_CAP, 1);

        TokenNearMissHits hits = lucene.resolveSymbolTokenNearMisses("OrderLineV2", null, 5);

        assertThat(hits.truncated()).isTrue();
        assertThat(hits.rows()).hasSize(1);
        assertThat(hits.rows().getFirst().name()).isEqualTo("OrderLine");
    }

    @Test
    void theDocumentBoundIsSpentOnNamesInOrderNotOnDocumentsInIndexOrder() {
        // Diff gate (Opus I1): one fetch over every kept name, cut at the collector bound, kept the lowest
        // Lucene doc ids. The member is indexed first, so that cut kept it; reading names in order reads
        // RoleClassifier ('R' < 'r' on the last name leg) before the bound is spent.
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.setStructuralAttributeProjection(Map.of("db.column", List.of(new StructuralAttribute(
                "db.column", "containingType", Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT))));
        lucene.index(List.of(
                artifact("db.column:ROLES.roleClassifier", "db.column", "roleClassifier",
                        Map.of("containingType", "ROLES")),
                artifact("java.class:a.RoleClassifier", "java.class", "RoleClassifier")), "gen-1");
        lucene.setTokenNearMissCapsForTests(LuceneArtifactSearch.TOKEN_INDEX_MAX_NAMES,
                LuceneArtifactSearch.TOKEN_NEAR_MISS_NAME_CAP, 1);

        assertThat(lucene.resolveSymbolTokenNearMisses("RoleClassifierV2", null, 5))
                .isEqualTo(hits(true, row("RoleClassifier", "java.class:a.RoleClassifier", "v", "2")));
    }

    @Test
    void aFullPageStopsBeforeAWorseGroupWithoutMarkingTheReadTruncated() {
        // OrderLineItem adds two pieces, LineItem three: once the page is full after OrderLineItem's group,
        // no row of a later group can enter it, so not reading LineItem loses nothing and is no cut.
        LuceneArtifactSearch lucene = indexed(
                artifact("java.class:a.LineItem", "java.class", "LineItem"),
                artifact("java.class:a.OrderLineItem", "java.class", "OrderLineItem"));
        lucene.setTokenNearMissCapsForTests(LuceneArtifactSearch.TOKEN_INDEX_MAX_NAMES,
                LuceneArtifactSearch.TOKEN_NEAR_MISS_NAME_CAP, 1);

        assertThat(lucene.resolveSymbolTokenNearMisses("OrderLineItemV2", null, 1))
                .isEqualTo(hits(false, row("OrderLineItem", "java.class:a.OrderLineItem", "v", "2")));
    }

    @Test
    void aFullPageStillReadsTheRestOfItsGroupSoADeclarationCanDisplaceAMember() {
        // Same group (two added pieces, contiguous); the member's name sorts first on the last name leg
        // ('R' < 'r'), so stopping at the first full page would return the member. The declaration leg ranks
        // the later name's declaration above it.
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.setStructuralAttributeProjection(Map.of("db.column", List.of(new StructuralAttribute(
                "db.column", "containingType", Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT))));
        lucene.index(List.of(
                artifact("db.column:ROLES.RoleClassifier", "db.column", "RoleClassifier",
                        Map.of("containingType", "ROLES")),
                artifact("java.class:a.roleClassifier", "java.class", "roleClassifier")), "gen-1");

        assertThat(lucene.resolveSymbolTokenNearMisses("RoleClassifierV2", null, 1))
                .isEqualTo(hits(false, row("roleClassifier", "java.class:a.roleClassifier", "v", "2")));
    }

    @Test
    void theNameMapIsBuiltOncePerReaderAndRebuiltAfterAReindex() {
        LuceneArtifactSearch lucene = indexed(artifact("java.class:a.OrderLine", "java.class", "OrderLine"));
        lucene.resolveSymbolTokenNearMisses("OrderLineV2", null, 5);
        lucene.resolveSymbolTokenNearMisses("OrderLineV3", null, 5);
        assertThat(lucene.tokenIndexBuildsForTests()).isEqualTo(1);

        lucene.index(List.of(
                artifact("java.class:a.OrderLine", "java.class", "OrderLine"),
                artifact("java.class:a.PaymentLine", "java.class", "PaymentLine")), "gen-2");

        assertThat(lucene.resolveSymbolTokenNearMisses("OrderPaymentLine", null, 5))
                .isEqualTo(hits(false,
                        row("PaymentLine", "java.class:a.PaymentLine", "order"),
                        row("OrderLine", "java.class:a.OrderLine", "payment")));
        assertThat(lucene.tokenIndexBuildsForTests()).isEqualTo(2);
    }

    @Test
    void aReindexReleasesTheHeldMapBeforeAnyFurtherRead() {
        // Plan gate r1: the map pins the superseded searcher, so it must go with the reader, not at the
        // next token read.
        LuceneArtifactSearch lucene = indexed(artifact("java.class:a.OrderLine", "java.class", "OrderLine"));
        lucene.resolveSymbolTokenNearMisses("OrderLineV2", null, 5);
        assertThat(lucene.tokenIndexHeldForTests()).isTrue();

        lucene.index(List.of(artifact("java.class:a.PaymentLine", "java.class", "PaymentLine")), "gen-2");
        lucene.getById("java.class:a.PaymentLine");

        assertThat(lucene.tokenIndexHeldForTests()).isFalse();
    }

    @Test
    void oneArtifactIdIsOneRowEvenWhenTheIndexHoldsItTwice(@TempDir Path workspace) throws Exception {
        // Plan gate r1: two docs may carry one id; the row is keyed by id. index() replaces by id, so only
        // the full-rebuild path, which appends, can hold the duplicate (as in LuceneArtifactSearchLiteralTextsTest).
        Artifact line = artifact("java.class:a.OrderLine", "java.class", "OrderLine");
        new LuceneArtifactSearch().indexFullRebuildToWorkspace(workspace, List.of(line, line), "gen-1");
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.load(workspace);
        try (org.apache.lucene.index.DirectoryReader reader = org.apache.lucene.index.DirectoryReader.open(
                org.apache.lucene.store.FSDirectory.open(workspace.resolve("lucene").resolve("artifacts")))) {
            assertThat(new org.apache.lucene.search.IndexSearcher(reader).count(new org.apache.lucene.search.TermQuery(
                    new org.apache.lucene.index.Term(LuceneIndexSchema.ID, line.id()))))
                    .as("the fixture must really hold two documents for the one id").isEqualTo(2);
        }

        assertThat(lucene.resolveSymbolTokenNearMisses("OrderLineV2", null, 5))
                .isEqualTo(hits(false, row("OrderLine", "java.class:a.OrderLine", "v", "2")));
    }

    // --- helpers ------------------------------------------------------------------------------------

    private static LuceneArtifactSearch indexed(Artifact... artifacts) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.index(List.of(artifacts), "gen-1");
        return lucene;
    }

    private static TokenNearMissHits hits(boolean truncated, TokenNearMissCandidate... rows) {
        return new TokenNearMissHits(List.of(rows), truncated);
    }

    private static TokenNearMissCandidate row(String name, String id, String... extraTokens) {
        return new TokenNearMissCandidate(name, id, List.of(extraTokens));
    }

    private static Artifact artifact(String id, String kind, String name) {
        return artifact(id, kind, name, Map.of());
    }

    private static Artifact artifact(String id, String kind, String name, Map<String, Object> fields) {
        Evidence evidence = new Evidence("p", "F.java", 1, 1, name, "x", Confidence.EXACT);
        return new Artifact(id, kind, "root", name, name, "s", "t", "F.java:L1", fields, "p", "gen-1",
                List.of(evidence));
    }
}
