package io.effective.retrieval.core.api.model;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SearchCursorCodecTest {
    @Test
    void roundTripsUrlSafeOpaqueCursorWithoutRawSearchContent() {
        SearchCursor cursor = new SearchCursor(1, "generation-17", "fingerprint-abc", 42);

        String encoded = SearchCursorCodec.encode(cursor);

        assertThat(encoded).matches("[A-Za-z0-9_-]+");
        assertThat(encoded.length()).isLessThan(256);
        assertThat(encoded).doesNotContain("order service", "src/main/java/Order.java", "java.class:Order");
        assertThat(SearchCursorCodec.decode(encoded)).contains(cursor);
    }

    @Test
    void rejectsMalformedTamperedAndNegativeOffsetPayloads() {
        SearchCursor cursor = new SearchCursor(1, "generation-17", "fingerprint-abc", 42);
        String encoded = SearchCursorCodec.encode(cursor);
        String tampered = encoded.substring(0, encoded.length() - 1)
                + (encoded.endsWith("A") ? "B" : "A");
        String negativeOffset = Base64.getUrlEncoder().withoutPadding()
                .encodeToString("1\tgeneration-17\tfingerprint-abc\t-1\tbad".getBytes(StandardCharsets.UTF_8));

        assertThat(SearchCursorCodec.decode("not a cursor")).isEmpty();
        assertThat(SearchCursorCodec.decode(tampered)).isEmpty();
        assertThat(SearchCursorCodec.decode(negativeOffset)).isEmpty();
    }

    @Test
    void canonicalFingerprintCoversResultSetDefiningInputsOnly() {
        // Feature 131: the cursor parameter fingerprint MUST cover only the inputs that determine the
        // ordered candidate list the offset indexes into (query/kind/module + minScore + bm25MaxCandidates
        // + QueryFilters), and MUST EXCLUDE the page-window controls maxResults + maxResponseSize, which
        // only bound the downstream slice. RetrievalControls positional order is:
        // (minScore, maxResults, maxResponseSize, maxHops, maxDepth, bm25MaxCandidates, includeLowConfidence,
        //  allowedLinkTypes, intermediateKinds).
        RetrievalControls controls = new RetrievalControls(0.25, 20, 32768, 8, 8, 200,
                true, Set.of(), Set.of());

        String first = SearchCursorCodec.fingerprint(" Order Service ", " java.class ", " orders ", controls);
        String same = SearchCursorCodec.fingerprint("order service", "java.class", "orders", controls);
        // Page-window controls EXCLUDED — a different per-call response budget or page size keeps the
        // fingerprint identical, so a cursor minted under one budget replays under another (FR-001/002).
        String differentResponseBound = SearchCursorCodec.fingerprint("order service", "java.class", "orders",
                new RetrievalControls(0.25, 20, 65536, 8, 8, 200, true, Set.of(), Set.of()));
        String differentMaxResults = SearchCursorCodec.fingerprint("order service", "java.class", "orders",
                new RetrievalControls(0.25, 5, 32768, 8, 8, 200, true, Set.of(), Set.of()));
        // Result-set-defining controls INCLUDED — changing them legitimately changes the ordered list,
        // so the fingerprint differs (FR-003: a genuine difference still resets with mismatch).
        String differentCandidateBound = SearchCursorCodec.fingerprint("order service", "java.class", "orders",
                new RetrievalControls(0.25, 20, 32768, 8, 8, 100, true, Set.of(), Set.of()));
        String differentMinScore = SearchCursorCodec.fingerprint("order service", "java.class", "orders",
                new RetrievalControls(0.50, 20, 32768, 8, 8, 200, true, Set.of(), Set.of()));

        assertThat(first).isEqualTo(same);
        assertThat(first).isEqualTo(differentResponseBound);
        assertThat(first).isEqualTo(differentMaxResults);
        assertThat(first).isNotEqualTo(differentCandidateBound);
        assertThat(first).isNotEqualTo(differentMinScore);
    }

    @Test
    void fingerprintFoldsInQueryFiltersOrderIndependently() {
        RetrievalControls noFilters = new RetrievalControls(0.25, 20, 32768, 8, 8, 200,
                true, Set.of(), Set.of());
        RetrievalControls filterA = noFilters.withQueryFilters(new QueryFilters(
                Set.of("java.class", "java.method"), Set.of(), Set.of(), Set.of(), TestScope.PROD, Set.of()));
        RetrievalControls filterAReordered = noFilters.withQueryFilters(new QueryFilters(
                Set.of("java.method", "java.class"), Set.of(), Set.of(), Set.of(), TestScope.PROD, Set.of()));
        RetrievalControls filterB = noFilters.withQueryFilters(new QueryFilters(
                Set.of("java.class"), Set.of(), Set.of(), Set.of(), TestScope.ANY, Set.of()));

        String fpNone = SearchCursorCodec.fingerprint("q", null, null, noFilters);
        String fpA = SearchCursorCodec.fingerprint("q", null, null, filterA);
        String fpAReordered = SearchCursorCodec.fingerprint("q", null, null, filterAReordered);
        String fpB = SearchCursorCodec.fingerprint("q", null, null, filterB);

        // Filters change the fingerprint; reordering the SAME sets does not; different sets differ.
        assertThat(fpA).isNotEqualTo(fpNone);
        assertThat(fpA).isEqualTo(fpAReordered);
        assertThat(fpA).isNotEqualTo(fpB);
        assertThat(fpB).isNotEqualTo(fpNone);
    }

    @Test
    void fingerprintFoldsInIncludeFuzzyMatches() {
        // Feature 133 (INV-6): includeFuzzyMatches is result-set-defining (it decides whether BM25-only
        // low-support rows are suppressed), so a cursor minted under fuzzy/opt-in mode must NOT replay
        // under the default suppression mode.
        RetrievalControls suppress = new RetrievalControls(0.25, 20, 32768, 8, 8, 200,
                true, Set.of(), Set.of());
        RetrievalControls fuzzy = suppress.withIncludeFuzzyMatches(true);

        String fpSuppress = SearchCursorCodec.fingerprint("q", null, null, suppress);
        String fpFuzzy = SearchCursorCodec.fingerprint("q", null, null, fuzzy);

        assertThat(fpFuzzy).isNotEqualTo(fpSuppress);
        // Idempotent: same mode ⇒ same fingerprint.
        assertThat(fpFuzzy).isEqualTo(SearchCursorCodec.fingerprint("q", null, null,
                suppress.withIncludeFuzzyMatches(true)));
    }
}
