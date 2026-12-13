package io.effective.retrieval.index.lucene;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 314 (ROADMAP #105) — the multi-token probe must reject on the index, not after fetching.
 *
 * <p><b>What the attribution found.</b> {@code lucene.search} carries 82.9% of the measured
 * between-posture latency delta (the committed artifact's own figure — an earlier draft said 85.1%,
 * which was the same delta over an undeclared denominator) ({@code graph.walk} and {@code graph.coupling} scored zero samples
 * in both postures), and inside it the cost is stored-field materialization: LZ4 decompression 48 →
 * 161 samples, {@code StoredFieldsReader.document} 8 → 28, {@code String.<init>} 18 → 48, analyzer
 * {@code getNextToken} 11 → 25.
 *
 * <p><b>Why the probe is where that lands.</b> {@code multiTokenProbe} runs a {@code numDocs}-capped
 * search per probe term and materializes the COMPLETE stored document for every hit, then calls
 * {@code containsAllNonLeadingTokens}, which reads the {@code searchableText} stored field — the
 * largest in the index — and re-runs the analyzer over it. Most hits fail and are discarded. The
 * graph posture's seed re-search strips the caller's kind narrowing by design (feature 280 FR-002c),
 * so it matches far more documents and pays that on every one of them.
 *
 * <p><b>Why these assertions are COUNTS.</b> Spec FR-007/TQ-004. A sampled share is machine-, load-
 * and JIT-dependent and no test can assert it; a count is the same integer on every host and fails a
 * build when the mechanism regresses. Nothing here asserts a duration.
 *
 * <p>This class pins the MECHANISM. The output-preservation half is not a sibling JUnit class — it
 * is the evaluation-lane comparison in {@code docs/tests/posture_identity.py}, run against feature
 * 313's committed cells and the two envelope captures, because "the output did not change" is a
 * claim about a 42k-artifact corpus and cannot be made from a fixture.
 */
class ProbePredicatePushdownTest {

    private static Artifact artifact(String name, String searchableText) {
        String id = "java.class:" + name;
        return new Artifact(id, "java.class", "module", name, "org.example." + name,
                "summary of " + name, searchableText, "src/" + name + ".java", Map.of(),
                "java-source", "gen-1",
                List.of(new Evidence("java-source", "src/" + name + ".java", 1, 1, "", "fixture",
                        Confidence.EXACT)));
    }

    /**
     * Ten documents whose names all match a {@code *alpha*} wildcard; only two of them carry the
     * non-leading query token in their searchable text. Eight are therefore fetched today purely to
     * be thrown away.
     */
    private static LuceneArtifactSearch fixture() {
        return fixture(TokenizationMode.LEGACY);
    }

    /**
     * Feature 351: the same fixture under a chosen tokenization mode.
     *
     * <p>The document set is UNCHANGED from feature 314's original: the identifier-aware cell below
     * builds its own corpus rather than adding documents here, because every existing assertion in
     * this class is an exact COUNT over these ten and a new document would move them.
     */
    private static LuceneArtifactSearch fixture(TokenizationMode mode) {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.configure(TokenizationFixtures.profileWith(mode), d -> { });
        List<Artifact> artifacts = new ArrayList<>();
        artifacts.add(artifact("AlphaOne", "alpha one beta payload"));
        artifacts.add(artifact("AlphaTwo", "alpha two beta payload"));
        for (int i = 3; i <= 10; i++) {
            artifacts.add(artifact("AlphaFiller" + i, "alpha filler gamma payload " + i));
        }
        search.index(artifacts, "gen-1");
        return search;
    }

    private static Artifact member(String owner, String name, String searchableText) {
        String id = "java.method:" + owner + "#" + name + "()";
        return new Artifact(id, "java.method", "module", name,
                "org.example." + owner + "#" + name + "()", "summary of " + name, searchableText,
                "src/" + owner + ".java", Map.of(), "java-source", "gen-1",
                List.of(new Evidence("java-source", "src/" + owner + ".java", 1, 1, "", "fixture",
                        Confidence.EXACT)));
    }

    private static List<String> ids(List<RankedResult> rows) {
        return rows.stream().map(RankedResult::artifactId).toList();
    }

    @Test
    void the_probe_materializes_only_the_documents_that_satisfy_the_non_leading_token_predicate() {
        LuceneArtifactSearch search = fixture();
        search.resetProbeDocumentsMaterializedForTest();

        search.searchCandidates("Alpha beta", null, null, RetrievalControls.defaults());

        // Two documents carry "beta". Eight do not and must never be fetched: the index already knows
        // they cannot satisfy the predicate, so fetching and re-analyzing them is work whose only
        // possible outcome is `continue`.
        assertEquals(2, search.probeDocumentsMaterializedForTest(),
                "the multi-token probe must reject non-matching documents on the index, not after "
                        + "materializing and re-analyzing their stored searchableText");
    }

    @Test
    void a_more_selective_non_leading_token_materializes_strictly_fewer_documents() {
        // The count must track the PREDICATE, not merely be small: a hard-coded cap would satisfy the
        // test above and measure nothing.
        LuceneArtifactSearch search = fixture();
        search.resetProbeDocumentsMaterializedForTest();
        search.searchCandidates("Alpha gamma", null, null, RetrievalControls.defaults());
        int gammaCount = search.probeDocumentsMaterializedForTest();

        search.resetProbeDocumentsMaterializedForTest();
        search.searchCandidates("Alpha beta", null, null, RetrievalControls.defaults());
        int betaCount = search.probeDocumentsMaterializedForTest();

        assertEquals(8, gammaCount, "eight fixture documents carry 'gamma'");
        assertEquals(2, betaCount, "two fixture documents carry 'beta'");
        assertTrue(betaCount < gammaCount);
    }

    @Test
    void a_token_present_in_no_document_materializes_nothing_at_all() {
        LuceneArtifactSearch search = fixture();
        search.resetProbeDocumentsMaterializedForTest();
        search.searchCandidates("Alpha absentterm", null, null, RetrievalControls.defaults());
        assertEquals(0, search.probeDocumentsMaterializedForTest());
    }

    @Test
    void the_rows_returned_are_exactly_the_documents_carrying_the_non_leading_token() {
        // The count means nothing unless the ANSWER is still right. Pinned here as an exact set so a
        // "fix" that simply stopped fetching would fail rather than look fast.
        LuceneArtifactSearch search = fixture();
        List<RankedResult> rows = search.searchCandidates("Alpha beta", null, null,
                RetrievalControls.defaults());
        assertEquals(List.of("java.class:AlphaOne", "java.class:AlphaTwo"), ids(rows));
    }

    @Test
    void a_single_token_query_is_untouched_because_the_probe_does_not_run() {
        // The multi-token probe requires >= 2 whitespace tokens. With one token there is no
        // non-leading token, no filter to add, and nothing about this path may change.
        LuceneArtifactSearch search = fixture();
        List<RankedResult> rows = search.searchCandidates("AlphaOne", null, null,
                RetrievalControls.defaults());
        assertTrue(ids(rows).contains("java.class:AlphaOne"));
    }

    @Test
    void the_analyzer_equivalence_the_remedy_rests_on_holds_in_both_directions() {
        // Contract O-ARG point 1. The pushdown is exact IFF a term is in the query-time analysis of a
        // document's searchableText exactly when a TermQuery over the indexed field matches it. The
        // writer is configured with the same analyzer instance `tokens()` uses, so this must hold —
        // and "must hold" is worth exactly nothing next to a test that checks it.
        //
        // Asserted on the PROBE rows, not on the returned row list: when the probe yields nothing,
        // `searchCandidates` falls through to BM25, which happily returns fuzzy matches for a term no
        // document contains. An earlier version of this test read the row list and would have passed
        // after the fix for that reason — a vacuous green.
        LuceneArtifactSearch search = fixture();
        search.resetProbeDocumentsMaterializedForTest();
        search.searchCandidates("Alpha beta", null, null, RetrievalControls.defaults());
        int producedByAnalyzer = search.probeDocumentsMaterializedForTest();

        search.resetProbeDocumentsMaterializedForTest();
        search.searchCandidates("Alpha payloadxyz", null, null, RetrievalControls.defaults());
        int neverProducedByAnalyzer = search.probeDocumentsMaterializedForTest();

        assertEquals(2, producedByAnalyzer,
                "a term the analyzer produces from a document's stored text must match that document "
                        + "in the index — otherwise the pushdown would drop a row the predicate keeps");
        assertEquals(0, neverProducedByAnalyzer,
                "a term the analyzer never produces must match nothing — otherwise the pushdown "
                        + "would keep a row the predicate drops");
    }

    /**
     * Feature 351 (FR-005/FR-022, T037): the equivalence above must ALSO hold under
     * {@code identifier-aware} tokenization — it is the single load-bearing design condition of that
     * feature, and it holds only because {@code searchableText} is deliberately excluded from the
     * identifier chain's field set in BOTH directions.
     *
     * <p>The probe uses a SPLIT-SENSITIVE token. {@code betaPayloadRef} is one stock term; if the
     * chain ever reached {@code searchableText}, the index would hold {@code beta} for those two
     * documents while {@code tokens()} still produced only the whole word (or vice versa), and one of
     * the two counts below would move. An unsplittable token could not detect that at all.
     */
    @Test
    void the_analyzer_equivalence_still_holds_under_identifier_aware_tokenization() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.configure(TokenizationFixtures.profileWith(TokenizationMode.IDENTIFIER_AWARE), d -> { });
        List<Artifact> artifacts = new ArrayList<>();
        artifacts.add(artifact("AlphaOne", "alpha one beta payload"));
        artifacts.add(artifact("AlphaTwo", "alpha two beta payload"));
        // Split-sensitive: `betaPayloadRef` is a SINGLE stock term. Under the identifier chain it would
        // also yield `beta`, so if that chain ever reached searchableText these two documents would
        // join the `beta` hits and the first count below would move from 2 to 4.
        artifacts.add(artifact("AlphaSplitOne", "alpha betaPayloadRef delta"));
        artifacts.add(artifact("AlphaSplitTwo", "alpha betaPayloadRef epsilon"));
        search.index(artifacts, "gen-1");

        search.resetProbeDocumentsMaterializedForTest();
        search.searchCandidates("Alpha beta", null, null, RetrievalControls.defaults());
        int producedByAnalyzer = search.probeDocumentsMaterializedForTest();

        search.resetProbeDocumentsMaterializedForTest();
        search.searchCandidates("Alpha betaPayloadRef", null, null, RetrievalControls.defaults());
        int splitSensitive = search.probeDocumentsMaterializedForTest();

        search.resetProbeDocumentsMaterializedForTest();
        search.searchCandidates("Alpha payloadxyz", null, null, RetrievalControls.defaults());
        int neverProducedByAnalyzer = search.probeDocumentsMaterializedForTest();

        assertEquals(2, producedByAnalyzer,
                "`beta` must still match exactly the two documents whose stored text the STOCK analyzer "
                        + "produces it from — if the identifier chain had reached searchableText, the two "
                        + "betaPayloadRef documents would have joined them");
        assertEquals(2, splitSensitive,
                "the whole token `betaPayloadRef` must match its two documents under the stock analyzer "
                        + "on both sides of the equivalence");
        assertEquals(0, neverProducedByAnalyzer,
                "a term the analyzer never produces must still match nothing");
    }

    @Test
    void the_probe_rows_are_exactly_the_predicate_satisfying_documents_and_carry_the_probe_phase() {
        // The set identity that matters, stated over the PROBE phase so BM25 fallback rows cannot
        // stand in for probe rows and make the assertion look satisfied.
        LuceneArtifactSearch search = fixture();
        List<String> probeRows = search.searchCandidates("Alpha beta", null, null,
                        RetrievalControls.defaults()).stream()
                .filter(r -> r.matchPhase() == io.effective.retrieval.core.api.model.MatchPhase.PROBE)
                .map(RankedResult::artifactId)
                .toList();
        assertEquals(List.of("java.class:AlphaOne", "java.class:AlphaTwo"), probeRows);
    }

    @Test
    void the_pushdown_applies_to_the_camel_case_split_probe_terms_too() {
        // The wildcard branch probes {leadingToken} ∪ its camelCase constituents, one search each, so
        // a pushdown reaching only the first would leave the multiplier in place for exactly the
        // multi-word queries this feature is about.
        //
        // The expected 4 is: the exact-name pass (1) plus one materialization of the single carrier
        // document per probe term — "alphacarrier", "alpha", "carrier" (3). The six decoys match the
        // "*alpha*" split wildcard by NAME and are excluded by the token FILTER, so they contribute
        // nothing; without the pushdown they would add six more on that term alone.
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        List<Artifact> artifacts = new ArrayList<>();
        artifacts.add(artifact("AlphaCarrier", "alphacarrier beta payload"));
        for (int i = 1; i <= 6; i++) {
            artifacts.add(artifact("AlphaDecoy" + i, "alphadecoy gamma payload " + i));
        }
        search.index(artifacts, "gen-1");
        search.resetProbeDocumentsMaterializedForTest();

        search.searchCandidates("AlphaCarrier beta", null, null, RetrievalControls.defaults());

        assertEquals(4, search.probeDocumentsMaterializedForTest(),
                "every probe term's search must carry the FILTER, so only the carrier is fetched — "
                        + "once per term, which is a separate inefficiency this feature files rather "
                        + "than fixes");
    }

    @Test
    void the_same_document_is_still_materialized_once_per_probe_term() {
        // Recorded as a TEST rather than as prose, because it is the residual this feature leaves
        // behind (ROADMAP successor): `seenIds` de-duplicates AFTER the fetch, so a document matching
        // three probe terms is decompressed three times. The pushdown does not address it — it is a
        // different mechanism — and pinning it here means the successor row has a failing-on-fix
        // assertion waiting for it.
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(artifact("AlphaCarrier", "alphacarrier beta payload")), "gen-1");
        search.resetProbeDocumentsMaterializedForTest();
        search.searchCandidates("AlphaCarrier beta", null, null, RetrievalControls.defaults());
        assertEquals(4, search.probeDocumentsMaterializedForTest(),
                "one document, four materializations: the exact pass plus one per probe term");
    }

    @Test
    void the_containing_type_join_pushes_its_intermediate_tokens_down_as_well() {
        // Three tokens: leading "alphaholder", intermediate {"beta"}, member "gamma". The join is a
        // third numDocs-capped pass over MEMBER-kind artifacts whose qualifiedName carries the
        // leading token, and it must be gated on the intermediate tokens at the index too.
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        List<Artifact> artifacts = new ArrayList<>();
        artifacts.add(member("AlphaHolder", "gamma", "alphaholder gamma beta payload"));
        for (int i = 1; i <= 6; i++) {
            // Same containing type, same member name, but no "beta": join candidates the intermediate
            // gate must reject, and without the pushdown each would be fetched to find that out.
            artifacts.add(member("AlphaHolder", "gamma" + i, "alphaholder gamma delta payload " + i));
        }
        search.index(artifacts, "gen-1");
        search.resetProbeDocumentsMaterializedForTest();

        search.searchCandidates("AlphaHolder beta gamma", null, null, RetrievalControls.defaults());

        // Exactly 1: the member's own NAME is "gamma", so no name-wildcard pass reaches it and the
        // containing-type join is the only branch that does — which is precisely the branch under
        // test. The six sibling members share the containing type and the member name and differ only
        // in lacking "beta"; each would be fetched here without the pushdown.
        assertEquals(1, search.probeDocumentsMaterializedForTest(),
                "the containing-type join must gate on its intermediate tokens at the index");
    }

    @Test
    void a_kind_narrowed_request_and_its_kind_stripped_twin_differ_only_in_how_many_docs_they_fetch() {
        // The measured mechanism in miniature: the seed re-search strips the caller's kind narrowing
        // by design (feature 280 FR-002c), so it matches more documents. After the pushdown BOTH are
        // gated by the token predicate, which is what closes the gap between them.
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        List<Artifact> artifacts = new ArrayList<>();
        artifacts.add(artifact("AlphaTyped", "alphatyped beta payload"));
        artifacts.add(new Artifact("java.method:AlphaMember#run()", "java.method", "module",
                "AlphaMember", "org.example.AlphaMember#run()", "summary", "alphamember beta payload",
                "src/AlphaMember.java", Map.of(), "java-source", "gen-1",
                List.of(new Evidence("java-source", "src/AlphaMember.java", 1, 1, "", "fixture",
                        Confidence.EXACT))));
        search.index(artifacts, "gen-1");

        search.resetProbeDocumentsMaterializedForTest();
        search.searchCandidates("Alpha beta", "java.class", null, RetrievalControls.defaults());
        int narrowed = search.probeDocumentsMaterializedForTest();

        search.resetProbeDocumentsMaterializedForTest();
        search.searchCandidates("Alpha beta", null, null, RetrievalControls.defaults());
        int stripped = search.probeDocumentsMaterializedForTest();

        // 1 vs 3 is the mechanism in miniature: with the narrowing, one name-wildcard hit and no
        // join candidate (members ∩ java.class = ∅); without it, two name-wildcard hits plus the
        // member reached again through the containing-type join.
        assertEquals(1, narrowed, "the kind narrowing admits only the java.class row");
        assertEquals(3, stripped, "the kind-stripped seed search admits both, and no more");
    }

    @Test
    void the_equivalence_holds_for_tokens_the_analyzer_TRANSFORMS_not_only_ones_it_passes_through() {
        // The previous equivalence test used plain lowercase alphabetic tokens — the case where the
        // analyzer is the identity, and therefore the case that could not have failed. These are the
        // shapes that could actually break the pushdown, because a query token is NOT analyzer output:
        // it comes from whitespace-splitting a normalized query, so it can be a string the analyzer
        // would have split, dropped, or kept whole.
        //
        // The old predicate tested `token ∈ tokens(storedText)` — containment of the RAW token in the
        // analyzer's output. `TermQuery(searchableText, token)` tests exactly the same thing, so a
        // token the analyzer would split is absent from BOTH the old token set and the index, and both
        // arms reject it. That symmetry is the whole argument, and these cases are what check it.
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("AlphaDotted", "alphadotted org.example.thing payload"),
                artifact("AlphaHyphen", "alphahyphen foo-bar payload"),
                artifact("AlphaPlain", "alphaplain plainword payload")), "gen-1");

        // (a) A dotted identifier the StandardTokenizer keeps WHOLE: present on both sides ⇒ admitted.
        search.resetProbeDocumentsMaterializedForTest();
        search.searchCandidates("Alpha org.example.thing", null, null, RetrievalControls.defaults());
        assertEquals(1, search.probeDocumentsMaterializedForTest(),
                "a dotted token survives analysis intact, so it is an indexed term and admits its "
                        + "document");

        // (b) A hyphenated token the tokenizer SPLITS: it is not a term in the index, and it was not
        // in the old predicate's token set either — so both arms reject, and the count is zero rather
        // than "the document that visibly contains the substring".
        search.resetProbeDocumentsMaterializedForTest();
        search.searchCandidates("Alpha foo-bar", null, null, RetrievalControls.defaults());
        assertEquals(0, search.probeDocumentsMaterializedForTest(),
                "a token the analyzer would split is absent from the analyzed token set AND from the "
                        + "index — the pushdown must reject it exactly as the old predicate did");

        // (c) Pure punctuation, which analyzes to nothing at all.
        search.resetProbeDocumentsMaterializedForTest();
        search.searchCandidates("Alpha ...", null, null, RetrievalControls.defaults());
        assertEquals(0, search.probeDocumentsMaterializedForTest());

        // (d) A plain token, as the control: the mechanism still admits when it should.
        search.resetProbeDocumentsMaterializedForTest();
        search.searchCandidates("Alpha plainword", null, null, RetrievalControls.defaults());
        assertEquals(1, search.probeDocumentsMaterializedForTest());
    }

    @Test
    void an_empty_searchable_text_is_rejected_rather_than_admitted() {
        // Contract O-ARG point 2: the pre-change predicate returns false for empty text, and a
        // document with no indexed term matches no TermQuery. The two arms must agree.
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(artifact("AlphaEmpty", ""), artifact("AlphaFull", "alpha beta")), "gen-1");
        assertEquals(List.of("java.class:AlphaFull"),
                ids(search.searchCandidates("Alpha beta", null, null, RetrievalControls.defaults())));
    }
}
