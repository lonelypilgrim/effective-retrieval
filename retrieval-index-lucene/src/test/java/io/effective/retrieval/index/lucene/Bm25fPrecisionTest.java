package io.effective.retrieval.index.lucene;

import static io.effective.retrieval.index.lucene.Bm25fFixtures.byId;
import static io.effective.retrieval.index.lucene.Bm25fFixtures.docSection;
import static io.effective.retrieval.index.lucene.Bm25fFixtures.indexOf;
import static io.effective.retrieval.index.lucene.Bm25fFixtures.rankOf;
import static io.effective.retrieval.index.lucene.Bm25fFixtures.search;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 092 — User Story 1 (SC-001): among BM25-tier doc candidates, a heading/codeRefs match
 * outranks a body-only match. Each fixture uses a query token that is in NO artifact name, so it falls
 * through to the BM25 tier (asserted via {@code matchPhase == BM25}, T-A) rather than being resolved at
 * EXACT/PROBE. Heading/codeRefs are deliberately divergent from the artifact name (the heading-as-name
 * case is PROBE-served and out of scope).
 */
class Bm25fPrecisionTest {

    // (a) codeRefs-vs-body: the token "serializewidget" is in one section's codeRefs, the other's body.
    // The corpus carries a NORMAL distribution of codeRefs content (other sections also have refs) so the
    // codeRefsText average field length is realistic — not a single-doc outlier. This is the honest win.
    @Test
    void codeRefsMatchOutranksBodyOnlyMatchAtBm25Tier() {
        LuceneArtifactSearch search = indexOf(
                // name "Alpha" — query token is NOT a name → BM25 tier. codeRefs carries the token.
                // NOTE: StandardAnalyzer keeps a dotted FQN as one token, so codeRefs uses bare
                // backtick-span-style identifiers whose analyzed token equals the query term.
                docSection("a_coderefs", "Alpha", "Alpha Heading", "Top > Alpha",
                        List.of("serializeWidget", "parseConfig", "loadModule"),
                        "alpha body prose without the term"),
                // name "Beta" — body merely mentions the term once amid ordinary prose.
                docSection("b_body", "Beta", "Beta Heading", "Top > Beta",
                        List.of(), "beta section body that mentions serializewidget within ordinary prose here"),
                // Background sections that also carry codeRefs (normal corpus distribution).
                docSection("c_other", "Gamma", "Gamma Heading", "Top > Gamma",
                        List.of("renderView", "buildIndex", "flushCache"), "gamma body other matters"),
                docSection("d_other", "Delta", "Delta Heading", "Top > Delta",
                        List.of("openSocket", "closeSocket"), "delta body other matters too"));

        List<RankedResult> results = search(search, "serializewidget");

        RankedResult codeRefsRow = byId(results, "doc.section:a_coderefs");
        RankedResult bodyRow = byId(results, "doc.section:b_body");
        // T-A: prove these exercise BM25F, not PROBE.
        assertThat(codeRefsRow.matchPhase()).isEqualTo(MatchPhase.BM25);
        assertThat(bodyRow.matchPhase()).isEqualTo(MatchPhase.BM25);
        // SC-001: the codeRefs match ranks strictly above the body-only match.
        assertThat(codeRefsRow.rank()).isLessThan(bodyRow.rank());
        // Normalized scores stay in [0,1].
        assertThat(codeRefsRow.score()).isBetween(0.0, 1.0);
        assertThat(bodyRow.score()).isBetween(0.0, 1.0);
    }

    // (b) heading-vs-body: a multi-token query whose leading token is in no name (so the multi-token
    // short-circuit yields nothing and execution falls through to BM25); the other token is in one
    // section's heading and another's body only.
    @Test
    void headingMatchOutranksBodyOnlyMatchAtBm25Tier() {
        LuceneArtifactSearch search = indexOf(
                docSection("h_heading", "Gamma", "Reconciliation Strategy", "Top > Reconciliation Strategy",
                        List.of(), "gamma section body prose"),
                docSection("h_body", "Delta", "Delta Heading", "Top > Delta",
                        List.of(), "delta section discusses reconciliation once in body"));

        // "zzznotaname reconciliation": leading token matches no artifact name → fall through to BM25.
        List<RankedResult> results = search(search, "zzznotaname reconciliation");

        RankedResult headingRow = byId(results, "doc.section:h_heading");
        RankedResult bodyRow = byId(results, "doc.section:h_body");
        assertThat(headingRow.matchPhase()).isEqualTo(MatchPhase.BM25);
        assertThat(bodyRow.matchPhase()).isEqualTo(MatchPhase.BM25);
        assertThat(headingRow.rank()).isLessThan(bodyRow.rank());
    }

    // T-A standalone: a single-token doc query asserts matchPhase==BM25 (proves the precision tests
    // exercise BM25F, not PROBE).
    @Test
    void singleTokenDocQueryResolvesAtBm25Tier() {
        LuceneArtifactSearch search = indexOf(
                docSection("only", "Epsilon", "Epsilon Heading", "Top > Epsilon",
                        List.of(), "epsilon body discusses idempotency"));

        List<RankedResult> results = search(search, "idempotency");

        assertThat(results).isNotEmpty();
        assertThat(byId(results, "doc.section:only").matchPhase()).isEqualTo(MatchPhase.BM25);
    }

    // T-D: a doc query produces NO MatchPhase.CONTENT row (the new fields never route through the
    // content-token path; weighted content feeds only the BM25 analyzed query).
    @Test
    void docQueryProducesNoContentTierRow() {
        LuceneArtifactSearch search = indexOf(
                docSection("c1", "Zeta", "Zeta Heading", "Top > Zeta",
                        List.of("com.example.Foo"), "zeta body about throttling"),
                docSection("c2", "Eta", "Eta Heading", "Top > Eta",
                        List.of(), "eta body about throttling too"));

        List<RankedResult> results = search(search, "throttling");

        assertThat(results).isNotEmpty();
        assertThat(results).noneMatch(r -> r.matchPhase() == MatchPhase.CONTENT);
        assertThat(results).allMatch(r -> r.matchPhase() == MatchPhase.BM25);
    }

    // T014: cross-field ordering — a token in one doc's codeRefs (1.5) vs another doc's heading (3.0)
    // → heading ranks above codeRefs (proves 3.0 > 1.5 > 1.0).
    @Test
    void headingMatchOutranksCodeRefsMatchProvingWeightOrder() {
        LuceneArtifactSearch search = indexOf(
                docSection("x_heading", "Theta", "Marshalling Protocol", "Top > Marshalling Protocol",
                        List.of(), "theta body prose unrelated"),
                docSection("x_coderefs", "Iota", "Iota Heading", "Top > Iota",
                        List.of("marshalling"), "iota body prose unrelated"));

        // Query token "marshalling" is in one's heading and the other's codeRefs (and neither name).
        List<RankedResult> results = search(search, "marshalling");

        RankedResult headingRow = byId(results, "doc.section:x_heading");
        RankedResult codeRefsRow = byId(results, "doc.section:x_coderefs");
        assertThat(headingRow.matchPhase()).isEqualTo(MatchPhase.BM25);
        assertThat(codeRefsRow.matchPhase()).isEqualTo(MatchPhase.BM25);
        assertThat(rankOf(results, "doc.section:x_heading"))
                .as("heading weight 3.0 must outrank codeRefs weight 1.5")
                .isLessThan(rankOf(results, "doc.section:x_coderefs"));
    }
}
