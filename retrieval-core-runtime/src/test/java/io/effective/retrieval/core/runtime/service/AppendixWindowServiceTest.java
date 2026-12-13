package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RefinementHint;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SearchCursor;
import io.effective.retrieval.core.api.model.SearchCursorCodec;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.search.AppendixPlacementStrategy;
import io.effective.retrieval.core.runtime.service.search.AppendixPlacements;
import io.effective.retrieval.core.runtime.service.search.AppendixWindow;
import io.effective.retrieval.core.runtime.service.search.AppendixWindows;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 364 (ROADMAP #90) — the SERVED contract for the appendix window.
 *
 * <p>The unit tests in {@code AppendixWindowCutTest} prove the cut rule over synthetic merges. This
 * suite proves the rule reaches a real response: that turning expansion on under {@code additive}
 * cannot evict a row the expansion-off posture served, that the first {@code maxResults} rows are
 * unchanged, that the response says which window ran, and that a size ceiling degrades honestly.
 *
 * <p>The fixture is deliberately the same shape feature 310 uses — a wide lexical block plus a
 * subject whose callers only the graph knows — because the displacement this feature fixes is
 * precisely what that shape produces.
 */
class AppendixWindowServiceTest {

    @TempDir
    Path projectRoot;

    private static final String GEN = "gen-364";
    private static final String SUBJECT = "java.class:Dispatcher";
    private static final String QUERY = "Dispatcher";
    /**
     * Feature 365 (T061) — a query whose page carries NO appendix row: the {@code Widget} block below
     * has no link of any kind, so expansion runs and comes back empty. That is the only shape under
     * which {@code reserved} and {@code additive} cut identically at every offset, which is exactly
     * what the negative control needs. It shares no token with {@link #QUERY} or {@code "orphan"}, so
     * no other case's page moves.
     */
    private static final String NO_APPENDIX_QUERY = "Widget";

    // ───────────────────────────── US1 / FR-002: the property itself

    @Test
    @DisplayName("additive serves every row the expansion-off posture served, plus the appendix")
    void additiveIsASupersetOfTheExpansionOffPage() {
        RetrievalService service = wired();

        List<String> off = ids(service.searchArtifactsForAgent(QUERY, null, null, windowed(8)));
        AgentNavigationResponse<RankedResult> additive = service.searchArtifactsForAgent(
                QUERY, null, null, expanded(8).withAppendixWindow("additive"));

        assertThat(ids(additive)).containsAll(off);
        // And the appendix is all there too — this is not monotonicity bought by dropping graph rows.
        assertThat(graphIds(additive)).containsExactly(
                "java.class:Caller1", "java.class:Caller2", "java.class:Caller3",
                "java.class:Caller4", "java.class:Caller5", "java.class:Caller6");
    }

    @Test
    @DisplayName("reserved EVICTS rows additive keeps — the defect, demonstrated rather than asserted")
    void reservedEvictsRowsThatAdditiveKeeps() {
        // Without this contrast the previous test restates the fixture: if reserved lost nothing,
        // additive would have nothing to fix.
        RetrievalService service = wired();

        List<String> off = ids(service.searchArtifactsForAgent(QUERY, null, null, windowed(8)));
        List<String> reserved = ids(service.searchArtifactsForAgent(
                QUERY, null, null, expanded(8).withAppendixWindow("reserved")));
        List<String> additive = ids(service.searchArtifactsForAgent(
                QUERY, null, null, expanded(8).withAppendixWindow("additive")));

        List<String> evictedByReserved = new ArrayList<>(off);
        evictedByReserved.removeAll(reserved);
        assertThat(evictedByReserved)
                .as("the fixture must actually displace rows, or this feature fixes nothing")
                .isNotEmpty();
        assertThat(additive).containsAll(evictedByReserved);
    }

    // ───────────────────────────── US1 / FR-003: the prefix is untouched

    @Test
    @DisplayName("the first maxResults rows are IDENTICAL, in order, to what reserved serves")
    void theFirstMaxResultsRowsAreIdenticalToReserved() {
        RetrievalService service = wired();

        List<String> reserved = ids(service.searchArtifactsForAgent(
                QUERY, null, null, expanded(8).withAppendixWindow("reserved")));
        List<String> additive = ids(service.searchArtifactsForAgent(
                QUERY, null, null, expanded(8).withAppendixWindow("additive")));

        assertThat(reserved).hasSize(8);
        assertThat(additive.subList(0, 8)).isEqualTo(reserved);
        assertThat(additive).hasSizeGreaterThan(8);
    }

    @Test
    @DisplayName("ranks stay contiguous 1..n across the extended page")
    void ranksStayContiguousAcrossTheExtension() {
        RetrievalService service = wired();

        AgentNavigationResponse<RankedResult> additive = service.searchArtifactsForAgent(
                QUERY, null, null, expanded(8).withAppendixWindow("additive"));

        List<Integer> ranks = additive.data().stream().map(RankedResult::rank).toList();
        for (int i = 0; i < ranks.size(); i++) {
            assertThat(ranks.get(i)).isEqualTo(i + 1);
        }
    }

    // ───────────────────────────── FR-003a: the lexical-prefix pin monotonicity rests on

    @Test
    @DisplayName("expansion never reorders or drops lexical rows — the prefix property FR-002 rests on")
    void theExpansionOnLexicalBlockIsAPrefixOfTheExpansionOffOne() {
        // Monotonicity is free ONLY while this holds. It was an observation about one corpus (76 of 76
        // roster queries) until FR-003a promoted it to a requirement; this is the test that fails if a
        // future change starts re-ranking the lexical block under expansion.
        RetrievalService service = wired();

        List<String> offLexical = lexicalIds(service.searchArtifactsForAgent(QUERY, null, null, deep()));
        List<String> onLexical = lexicalIds(service.searchArtifactsForAgent(
                QUERY, null, null, deep().withGraphExpand(true).withSubjectSeed(true)));

        assertThat(onLexical).isEqualTo(offLexical.subList(0, onLexical.size()));
    }

    // ───────────────────────────── FR-009 / FR-009a: inertness

    @Test
    @DisplayName("with expansion OFF the whole envelope is byte-identical for every window value")
    void expansionOffIsByteIdenticalForEveryWindowValue() {
        RetrievalService service = wired();

        AgentNavigationResponse<RankedResult> off =
                service.searchArtifactsForAgent(QUERY, null, null, windowed(8));
        AgentNavigationResponse<RankedResult> additiveRequested = service.searchArtifactsForAgent(
                QUERY, null, null, windowed(8).withAppendixWindow("additive"));

        assertThat(ids(additiveRequested)).isEqualTo(ids(off));
        assertThat(additiveRequested.pageInfo().cursor()).isEqualTo(off.pageInfo().cursor());
        assertThat(additiveRequested.diagnostics()).isEqualTo(off.diagnostics());
        assertThat(additiveRequested.diagnostics())
                .doesNotContain(SearchDiagnosticCodes.APPENDIX_WINDOW_APPLIED);
        assertThat(windowHint(additiveRequested)).isEmpty();
    }

    @Test
    @DisplayName("expansion on with no appendix row on the page: same rows, same cursor, hint still speaks")
    void anEmptyExtensionServesTheReservedPageAndStillNamesTheWindow() {
        // FR-009's exact split: rows/order/cursor identical, self-description may differ. Emission
        // gated on "an appendix was produced" would drop the hint here and fail this test.
        RetrievalService service = wired();
        RetrievalControls base = deep().withGraphExpand(true);

        AgentNavigationResponse<RankedResult> reserved = service.searchArtifactsForAgent(
                "orphan", null, null, base.withAppendixWindow("reserved"));
        AgentNavigationResponse<RankedResult> additive = service.searchArtifactsForAgent(
                "orphan", null, null, base.withAppendixWindow("additive"));

        assertThat(ids(additive)).isEqualTo(ids(reserved));
        assertThat(additive.pageInfo().cursor()).isEqualTo(reserved.pageInfo().cursor());
        Map<String, Object> data = windowHint(additive).orElseThrow().suggestedPatch();
        assertThat(data).containsEntry("window", "additive")
                .containsEntry("rowsBeyondRequested", 0)
                .containsEntry("monotonicityAffirmed", true);
    }

    @Test
    @DisplayName("no window diagnostic when expansion was SKIPPED for want of a snapshot")
    void noWindowDiagnosticWhenExpansionIsSkipped() {
        RetrievalService unwired = new RetrievalService(null, new LuceneArtifactSearch(),
                new GraphTraversalService(), new GraphSnapshotStore(), new IndexingManifestStore(),
                projectRoot);

        AgentNavigationResponse<RankedResult> served = unwired.searchArtifactsForAgent(
                QUERY, null, null, expanded(8).withAppendixWindow("additive"));

        assertThat(served.diagnostics()).doesNotContain(SearchDiagnosticCodes.APPENDIX_WINDOW_APPLIED);
        assertThat(windowHint(served)).isEmpty();
    }

    @Test
    @DisplayName("phaseFilter=[GRAPH] makes additive inert — the cut runs AFTER the filter")
    void aGraphPhaseFilterMakesTheWindowInert() {
        // The ordering that makes this safe is not obvious and is worth pinning: placement merges the
        // blocks, THEN phaseFilter/minConfidence remove rows, THEN the window cuts. Were the cut to
        // run first, a filter that stripped the appendix would leave a page longer than maxResults
        // with no appendix row on it — a non-zero rowsBeyondRequested that nothing in the response
        // could explain.
        //
        // Because the cut runs last, a GRAPH filter leaves it nothing to count and `additive`
        // degenerates to `reserved` exactly.
        RetrievalService service = wired();
        RetrievalControls filtered = expanded(8).withPhaseFilter(Set.of(MatchPhase.GRAPH));

        AgentNavigationResponse<RankedResult> reserved = service.searchArtifactsForAgent(
                QUERY, null, null, filtered.withAppendixWindow("reserved"));
        AgentNavigationResponse<RankedResult> additive = service.searchArtifactsForAgent(
                QUERY, null, null, filtered.withAppendixWindow("additive"));

        assertThat(additive.data()).noneMatch(row -> row.matchPhase() == MatchPhase.GRAPH);
        assertThat(ids(additive)).isEqualTo(ids(reserved)).hasSize(8);
        assertThat(additive.pageInfo().cursor()).isEqualTo(reserved.pageInfo().cursor());
        // Explicitly requested, so it still answers — with nothing added, which is the truth.
        assertThat(windowHint(additive).orElseThrow().suggestedPatch())
                .containsEntry("window", "additive")
                .containsEntry("rowsBeyondRequested", 0)
                .containsEntry("monotonicityAffirmed", true);
    }

    // ───────────────────────────── FR-004 / FR-005 / FR-007: what the response says

    @Test
    @DisplayName("a non-degraded additive page reports the EXACT extension length and affirms")
    void aNonDegradedAdditivePageReportsTheExactExtension() {
        // The case a constant-zero rowsBeyondRequested cannot survive: the inert page and the
        // degraded-to-first-K page both legitimately report 0, so neither of those can catch it.
        RetrievalService service = wired();

        AgentNavigationResponse<RankedResult> served = service.searchArtifactsForAgent(
                QUERY, null, null, expanded(8).withAppendixWindow("additive"));

        Map<String, Object> data = windowHint(served).orElseThrow().suggestedPatch();
        assertThat(data).containsEntry("window", "additive")
                .containsEntry("monotonicityAffirmed", true)
                .doesNotContainKeys("withheldCount", "recovery");
        // W2 as a served claim: the extension length IS the number of appendix rows on the page.
        // Asserted against the page rather than a hand-computed constant, so the case states the
        // contract instead of restating the fixture -- and it is non-zero, which is what a
        // constant-zero implementation cannot satisfy.
        assertThat(data).containsEntry("rowsBeyondRequested", served.data().size() - 8);
        assertThat(data).containsEntry("rowsBeyondRequested", graphIds(served).size());
        assertThat((Integer) data.get("rowsBeyondRequested")).isPositive();
    }

    @Test
    @DisplayName("reserved names the window and OMITS the affirmation — no honest value exists for it")
    void reservedNamesTheWindowAndOmitsTheAffirmation() {
        // A `true` here would be a false claim (reserved evicts base-arm rows by design) and a
        // `false` would violate C3, which reserves that value for the response-size path alone.
        RetrievalService service = wired();

        AgentNavigationResponse<RankedResult> served = service.searchArtifactsForAgent(
                QUERY, null, null, expanded(8).withAppendixWindow("reserved"));

        assertThat(served.diagnostics()).contains(SearchDiagnosticCodes.APPENDIX_WINDOW_APPLIED);
        assertThat(windowHint(served).orElseThrow().suggestedPatch())
                .containsEntry("window", "reserved")
                .containsEntry("rowsBeyondRequested", 0)
                .doesNotContainKey("monotonicityAffirmed");
    }

    @Test
    @DisplayName("365 T066 / FR-014: an UNRECOGNISED value runs as the shipped default and says so, not the typo")
    void anUnrecognisedValueRunsAsTheShippedDefaultAndSaysSo() {
        // Feature 365 (T066), oracled from evidence/decision.md's FR-014 section, which was recorded at
        // a64182ede -- BEFORE AppendixWindows.java:26 moved. That decision is "the unknown-name fallback
        // FOLLOWS the served default", so the expected name here is `additive`. This is one of TWO
        // independent assertions: `AppendixWindows.get` resolves an OMITTED name (:82) and an
        // UNRECOGNISED one (:84) at two different lines, and a single DEFAULT_NAME check could not tell
        // the two answers apart. The other half is anOmittedWindowRunsAsTheShippedDefaultAndSaysSo.
        RetrievalService service = wired();

        AgentNavigationResponse<RankedResult> served = service.searchArtifactsForAgent(
                QUERY, null, null, expanded(8).withAppendixWindow("aditive"));
        AgentNavigationResponse<RankedResult> explicitDefault = service.searchArtifactsForAgent(
                QUERY, null, null, expanded(8).withAppendixWindow("additive"));
        AgentNavigationResponse<RankedResult> theOtherWindow = service.searchArtifactsForAgent(
                QUERY, null, null, expanded(8).withAppendixWindow("reserved"));

        assertThat(served.data()).isNotEmpty();
        // The response names the window that RAN, never the typo the caller sent.
        assertThat(windowHint(served).orElseThrow().suggestedPatch())
                .containsEntry("window", "additive");
        // ...and the name is not a mislabel: the page is the one that window serves.
        assertThat(ids(served)).isEqualTo(ids(explicitDefault));
        assertThat(ids(served))
                .as("the two windows must actually differ here, or the assertion above is vacuous")
                .isNotEqualTo(ids(theOtherWindow));
    }

    @Test
    @DisplayName("365 T066 / FR-014: an OMITTED window runs as the shipped default and the response says which")
    void anOmittedWindowRunsAsTheShippedDefaultAndSaysSo() {
        // The other, INDEPENDENT half of FR-014. `AppendixWindows.get` reads the default at :82 for an
        // omitted name and at :84 for an unrecognised one; asserting only one of them would leave the
        // other free to answer differently. Same oracle, same source: the T067 record.
        RetrievalService service = wired();

        AgentNavigationResponse<RankedResult> served =
                service.searchArtifactsForAgent(QUERY, null, null, expanded(8));
        AgentNavigationResponse<RankedResult> explicitDefault = service.searchArtifactsForAgent(
                QUERY, null, null, expanded(8).withAppendixWindow("additive"));
        AgentNavigationResponse<RankedResult> theOtherWindow = service.searchArtifactsForAgent(
                QUERY, null, null, expanded(8).withAppendixWindow("reserved"));

        assertThat(served.data()).isNotEmpty();
        assertThat(windowHint(served).orElseThrow().suggestedPatch())
                .containsEntry("window", "additive");
        assertThat(ids(served)).isEqualTo(ids(explicitDefault));
        assertThat(ids(served))
                .as("the two windows must actually differ here, or the assertion above is vacuous")
                .isNotEqualTo(ids(theOtherWindow));
    }

    @Test
    @DisplayName("the DEFAULT path stays quiet on a page the window could not have affected")
    void theDefaultPathIsQuietWhereTheWindowCouldNotHaveMattered() {
        // graphExpand's served default is true, so a hint emitted on every expansion-on response
        // would ride essentially every search this project serves — including the many carrying no
        // appendix row, where `reserved` and `additive` cut identically and the sentence would
        // describe the posture rather than the page. Nothing is said there.
        RetrievalService service = wired();

        AgentNavigationResponse<RankedResult> implicit =
                service.searchArtifactsForAgent("orphan", null, null, deep().withGraphExpand(true));

        // Feature 365 (T062): the gate is a THREE-conjunct predicate (AgentSearchReadModel:693-709), so
        // the silence claim needs all three of its conditions pinned, not one. Drop the withheldCount
        // pin and the SECOND disjunct fires, and this case asserts silence about a different response
        // than the one it names.
        assertThat(implicit.data()).as("conjunct 2: the page is NON-EMPTY").isNotEmpty();
        assertThat(graphIds(implicit)).as("the premise: this page carries no appendix row").isEmpty();
        // conjunct 2's other half: nothing was withheld. Observable as this page being exactly the page
        // a far larger budget serves -- a withheld row is a row missing from this list.
        assertThat(ids(implicit))
                .as("conjunct 2: withheldCount == 0, so a far larger budget adds nothing")
                .isEqualTo(ids(service.searchArtifactsForAgent("orphan", null, null,
                        new RetrievalControls(0.0, 100, 1 << 24, 8, 8, 200, true, Set.of(), Set.of())
                                .withGraphExpand(true))));
        assertThat(implicit.diagnostics())
                .doesNotContain(SearchDiagnosticCodes.APPENDIX_WINDOW_APPLIED);
        assertThat(windowHint(implicit)).isEmpty();
    }

    @Test
    @DisplayName("an EXPLICIT request is answered even when the window could not have mattered")
    void anExplicitRequestIsAlwaysAnswered() {
        // The other side of the same gate. A caller who named a window is asking whether it was
        // honoured, and "nothing to add" answers that. A caller who named nothing is not asking.
        RetrievalService service = wired();
        RetrievalControls base = deep().withGraphExpand(true);

        for (String window : List.of("reserved", "additive")) {
            AgentNavigationResponse<RankedResult> served = service.searchArtifactsForAgent(
                    "orphan", null, null, base.withAppendixWindow(window));

            assertThat(graphIds(served)).isEmpty();
            assertThat(windowHint(served).orElseThrow().suggestedPatch())
                    .as("explicit request for '%s'", window)
                    .containsEntry("window", window)
                    .containsEntry("rowsBeyondRequested", 0);
        }
    }

    // ───────────────────────────── US2 / FR-006: the size ceiling

    @Test
    @DisplayName("a byte ceiling withholds from the EXTENSION only, and says exactly how much")
    void aByteCeilingWithholdsFromTheExtensionAndDiscloses() {
        RetrievalService service = wired();
        // A budget that fits the reserved page but not the extension.
        RetrievalControls tight = ceilingThatFitsReservedButNotTheExtension(service);

        AgentNavigationResponse<RankedResult> served =
                service.searchArtifactsForAgent(QUERY, null, null, tight);
        List<String> reserved = ids(service.searchArtifactsForAgent(QUERY, null, null,
                tight.withAppendixWindow("reserved")));

        // The retained rows are exactly the reserved page — never a row short of it.
        assertThat(ids(served)).isEqualTo(reserved);
        // EXACT, not positive: a constant-1 or page-length disclosure passes `isPositive()`.
        // The expected value is derived from the two unconstrained pages, so it states the contract
        // (everything past the reserved cut was withheld) rather than a fixture constant.
        int fullAdditive = service.searchArtifactsForAgent(QUERY, null, null,
                capped(1 << 20).withAppendixWindow("additive")).data().size();
        Map<String, Object> data = windowHint(served).orElseThrow().suggestedPatch();
        assertThat(data).containsEntry("window", "additive")
                .containsEntry("monotonicityAffirmed", false)
                .containsEntry("withheldCount", fullAdditive - reserved.size())
                .containsEntry("rowsBeyondRequested", 0);
        assertThat((String) data.get("recovery"))
                .contains("maxResponseSize").contains("continuation").contains("reserved");
    }

    @Test
    @DisplayName("a budget that fits PART of the extension keeps that part — longest prefix, not snap-to-K")
    void aPartialExtensionIsKeptRatherThanSnappedBackToK() {
        // The case a snap-to-K implementation passes every other ceiling test on: when the budget
        // admits some but not all of the extension, the served page must be the LONGEST PREFIX that
        // fits, never the reserved page. Both behaviours withhold rows and affirm false; only this
        // one keeps the rows it could afford.
        RetrievalService service = wired();
        int reservedRows = service.searchArtifactsForAgent(QUERY, null, null,
                capped(1 << 20).withAppendixWindow("reserved")).data().size();
        int additiveRows = service.searchArtifactsForAgent(QUERY, null, null,
                capped(1 << 20).withAppendixWindow("additive")).data().size();
        assertThat(additiveRows).isGreaterThan(reservedRows + 1);

        // Walk the budget up until a page STRICTLY between the two lengths appears.
        Integer partialBudget = null;
        for (int budget = 200; budget <= 20000; budget += 25) {
            int rows = service.searchArtifactsForAgent(QUERY, null, null,
                    capped(budget).withAppendixWindow("additive")).data().size();
            if (rows > reservedRows && rows < additiveRows) {
                partialBudget = budget;
                break;
            }
        }
        assertThat(partialBudget)
                .as("the fixture must admit a partially-served extension for this case to bite")
                .isNotNull();

        AgentNavigationResponse<RankedResult> partial = service.searchArtifactsForAgent(
                QUERY, null, null, capped(partialBudget).withAppendixWindow("additive"));
        List<String> full = ids(service.searchArtifactsForAgent(QUERY, null, null,
                capped(1 << 20).withAppendixWindow("additive")));

        assertThat(partial.data()).hasSizeBetween(reservedRows + 1, additiveRows - 1);
        assertThat(ids(partial))
                .as("the longest prefix of the full additive page that fits")
                .isEqualTo(full.subList(0, partial.data().size()));
        Map<String, Object> data = windowHint(partial).orElseThrow().suggestedPatch();
        assertThat(data).containsEntry("monotonicityAffirmed", false)
                .containsEntry("withheldCount", additiveRows - partial.data().size());
    }

    @Test
    @DisplayName("rows withheld by the ceiling are served on the NEXT page, not lost")
    void withheldRowsRemainReachableThroughContinuation() {
        RetrievalService service = wired();
        RetrievalControls tight = ceilingThatFitsReservedButNotTheExtension(service);

        List<String> collected = new ArrayList<>();
        String cursor = null;
        for (int page = 0; page < 30; page++) {
            AgentNavigationResponse<RankedResult> response =
                    service.searchArtifactsForAgent(QUERY, null, null, tight, cursor);
            response.data().forEach(row -> collected.add(row.artifactId()));
            if (!response.pageInfo().hasMore()) {
                break;
            }
            cursor = response.pageInfo().cursor();
        }

        assertThat(collected).doesNotHaveDuplicates();
        // Everything the expansion-off posture would have served is reachable across the pages.
        assertThat(collected).containsAll(ids(service.searchArtifactsForAgent(
                QUERY, null, null, windowed(4))));
    }

    @Test
    @DisplayName("when not even the first maxResults rows fit, the response DENIES the guarantee")
    void theFirstKOversizePathDeniesTheGuaranteeRatherThanAffirmingOrGoingSilent() {
        // FR-006a: the PRE-EXISTING oversize path, which this feature neither improves nor worsens in
        // what it SERVES. What it must not do is affirm a guarantee it did not keep. Silence would
        // technically satisfy "must not affirm" and would be the wrong answer anyway: the ceiling
        // withheld real rows, and the caller most needs to be told that raising the budget returns
        // them. So the response denies the guarantee and says how many rows went missing.
        RetrievalService service = wired();
        RetrievalControls unservable = new RetrievalControls(0.0, 4, 1, 8, 8, 200, true, Set.of(), Set.of())
                .withGraphExpand(true).withSubjectSeed(true).withAppendixWindow("additive");

        AgentNavigationResponse<RankedResult> served =
                service.searchArtifactsForAgent(QUERY, null, null, unservable);

        assertThat(served.data()).isEmpty();
        assertThat(served.diagnostics()).contains(SearchDiagnosticCodes.APPENDIX_WINDOW_APPLIED);
        int fullAdditive = service.searchArtifactsForAgent(QUERY, null, null,
                capped(1 << 20).withAppendixWindow("additive")).data().size();
        Map<String, Object> data = windowHint(served).orElseThrow().suggestedPatch();
        assertThat(data).containsEntry("monotonicityAffirmed", false)
                .containsEntry("rowsBeyondRequested", 0)
                // EXACT: the whole page was withheld, so the count is the whole page.
                .containsEntry("withheldCount", fullAdditive);
    }

    @Test
    @DisplayName("an empty page with NOTHING withheld says nothing — root cause and nothing else")
    void anEmptyPageWithNothingWithheldIsSilent() {
        // The other side of the same gate, and the reason it is not simply "page is non-empty".
        // A query that matches nothing has an empty page for reasons unrelated to the window, and
        // two existing suites pin that such a response carries its own root cause and no other code.
        RetrievalService service = wired();

        AgentNavigationResponse<RankedResult> served = service.searchArtifactsForAgent(
                "zzzznomatchzzzz", null, null, expanded(8).withAppendixWindow("additive"));

        assertThat(served.data()).isEmpty();
        assertThat(served.diagnostics()).doesNotContain(SearchDiagnosticCodes.APPENDIX_WINDOW_APPLIED);
        assertThat(windowHint(served)).isEmpty();
    }

    // ───────────────────────────── US3 / FR-008: cursor identity

    @Test
    @DisplayName("tokens DIFFER when the extension is non-empty and MATCH when it is empty")
    void tokenIdentityFollowsTheExtensionNotTheRequest() {
        RetrievalService service = wired();

        AgentNavigationResponse<RankedResult> reservedPaged = service.searchArtifactsForAgent(
                QUERY, null, null, expanded(3).withAppendixWindow("reserved"));
        AgentNavigationResponse<RankedResult> additivePaged = service.searchArtifactsForAgent(
                QUERY, null, null, expanded(3).withAppendixWindow("additive"));
        assertThat(additivePaged.pageInfo().cursor())
                .as("a page that actually extended indexes differently and must not share a token")
                .isNotEqualTo(reservedPaged.pageInfo().cursor());

        // Empty extension: same page, so the token must be byte-identical or FR-009 fails.
        RetrievalControls noAppendix = deep().withGraphExpand(true);
        assertThat(service.searchArtifactsForAgent("orphan", null, null,
                        noAppendix.withAppendixWindow("additive")).pageInfo().cursor())
                .isEqualTo(service.searchArtifactsForAgent("orphan", null, null,
                        noAppendix.withAppendixWindow("reserved")).pageInfo().cursor());
    }

    @Test
    @DisplayName("a cursor minted under one window is REJECTED by the other, not silently re-windowed")
    void aCursorMintedUnderOneWindowIsRejectedByTheOther() {
        RetrievalService service = wired();

        String cursor = service.searchArtifactsForAgent(
                QUERY, null, null, expanded(3).withAppendixWindow("additive")).pageInfo().cursor();
        assertThat(cursor).as("the fixture must paginate for this to mean anything").isNotBlank();

        AgentNavigationResponse<RankedResult> replayed = service.searchArtifactsForAgent(
                QUERY, null, null, expanded(3).withAppendixWindow("reserved"), cursor);

        assertThat(replayed.diagnostics())
                .contains(SearchDiagnosticCodes.CURSOR_PARAMETER_MISMATCH);

        // And the OTHER direction. The token is minted from the window that RAN, so a reserved
        // cursor carries no window token at all while an additive one does — the two directions are
        // not symmetric in the code and asserting only one would leave half the seam unpinned.
        String reservedCursor = service.searchArtifactsForAgent(
                QUERY, null, null, expanded(3).withAppendixWindow("reserved")).pageInfo().cursor();
        assertThat(reservedCursor).isNotBlank();

        AgentNavigationResponse<RankedResult> reverse = service.searchArtifactsForAgent(
                QUERY, null, null, expanded(3).withAppendixWindow("additive"), reservedCursor);

        assertThat(reverse.diagnostics())
                .contains(SearchDiagnosticCodes.CURSOR_PARAMETER_MISMATCH);
    }

    @Test
    @DisplayName("trailing + additive: later pages diverge, so the tokens must differ from page ONE")
    void trailingAndAdditiveDivergeOnALaterPageAndTheTokenSaysSoUpFront() {
        // The diff gate's finding. Under `trailing` the merged list is lexical ++ appendix, so page
        // one carries no appendix row and the two windows cut identically — an offset-zero predicate
        // suppresses the token as a no-effect request. Page on into the appendix suffix and they stop
        // agreeing: `additive` finds no non-appendix rows left and serves the whole remainder, while
        // `reserved` serves a maxResults slice. Same token, different pages, and FR-008b could never
        // fire.
        //
        // The token is a per-QUERY constant, so the divergence has to be visible on page one or not
        // at all — which is why the predicate compares the whole paging sequence rather than one cut.
        RetrievalService service = wired();
        RetrievalControls trailing = expanded(3).withAppendixPlacement("trailing");

        AgentNavigationResponse<RankedResult> reservedPage1 = service.searchArtifactsForAgent(
                QUERY, null, null, trailing.withAppendixWindow("reserved"));
        AgentNavigationResponse<RankedResult> additivePage1 = service.searchArtifactsForAgent(
                QUERY, null, null, trailing.withAppendixWindow("additive"));

        // Page one really is inert — the rows are identical, which is what made the old predicate
        // suppress the token and is exactly why this case is needed.
        assertThat(ids(additivePage1)).isEqualTo(ids(reservedPage1));
        assertThat(additivePage1.pageInfo().cursor())
                .as("the pages diverge LATER, so the token must diverge NOW")
                .isNotEqualTo(reservedPage1.pageInfo().cursor());

        // And the two postures genuinely serve different totals across their pages.
        List<String> reservedAll = allPages(service, trailing.withAppendixWindow("reserved"));
        List<String> additiveAll = allPages(service, trailing.withAppendixWindow("additive"));
        assertThat(additiveAll).doesNotHaveDuplicates();
        assertThat(reservedAll).doesNotHaveDuplicates();
        assertThat(additiveAll).containsExactlyInAnyOrderElementsOf(reservedAll);

        // FR-008b can now fire on this combination.
        AgentNavigationResponse<RankedResult> replayed = service.searchArtifactsForAgent(
                QUERY, null, null, trailing.withAppendixWindow("reserved"),
                additivePage1.pageInfo().cursor());
        assertThat(replayed.diagnostics()).contains(SearchDiagnosticCodes.CURSOR_PARAMETER_MISMATCH);
    }

    @Test
    @DisplayName("paging under additive yields every row exactly once, with no gap and no duplicate")
    void pagingUnderAdditiveIsExact() {
        RetrievalService service = wired();
        RetrievalControls paged = expanded(3).withAppendixWindow("additive");

        List<String> collected = new ArrayList<>();
        String cursor = null;
        for (int page = 0; page < 30; page++) {
            AgentNavigationResponse<RankedResult> response =
                    service.searchArtifactsForAgent(QUERY, null, null, paged, cursor);
            assertThat(response.diagnostics())
                    .doesNotContain(SearchDiagnosticCodes.CURSOR_PARAMETER_MISMATCH);
            response.data().forEach(row -> collected.add(row.artifactId()));
            if (!response.pageInfo().hasMore()) {
                break;
            }
            cursor = response.pageInfo().cursor();
        }

        assertThat(collected).doesNotHaveDuplicates();
        // The concatenation equals the full ordered list the reserved arm reaches by paging.
        assertThat(collected).isEqualTo(allPages(service, expanded(3).withAppendixWindow("reserved")));
    }

    @Test
    @DisplayName("identical page-boundary chains, different cuts mid-list — the token must still diverge")
    void theTokenDivergesWhereOnlyANonBoundaryOffsetDiffers() {
        // This is the test that pins the FIX, not merely the counterexample.
        //
        // `AppendixWindowCutTest` shows the two cut functions differ at offset 1 of [L, L, A, L] —
        // true before the fix and after it, since the cut functions did not change. What the fix
        // changed is `windowChangesAnyPage`, which used to compare page-BOUNDARY CHAINS from zero.
        // Here both chains are [2, 4], so the old predicate suppressed the token; the offset-complete
        // one does not. The fresh-Opus review caught that the earlier test could not tell them apart.
        //
        // Reaching the shape needs a THIRD placement, because neither shipped one can produce it —
        // which is exactly the situation the registry seam exists for, and the reason this hole was
        // latent rather than theoretical.
        AppendixPlacements placements = AppendixPlacements.copyOfDefaults();
        placements.register(new AppendixPlacementStrategy() {
            @Override
            public String name() {
                return "test-two-lexical-first";
            }

            @Override
            public List<RankedResult> place(List<RankedResult> lexical, List<RankedResult> appendix,
                    int maxResults) {
                List<RankedResult> lex = AppendixPlacementStrategy.orEmpty(lexical);
                List<RankedResult> app = AppendixPlacementStrategy.orEmpty(appendix);
                int cut = Math.min(2, lex.size());
                List<RankedResult> merged = new ArrayList<>(lex.size() + app.size());
                merged.addAll(lex.subList(0, cut));
                merged.addAll(app);
                merged.addAll(lex.subList(cut, lex.size()));
                return AppendixPlacementStrategy.reAnchor(merged);
            }
        });
        RetrievalService service = wiredTiny(placements);
        RetrievalControls base = new RetrievalControls(0.0, 2, 1 << 20, 8, 8, 200, true, Set.of(), Set.of())
                .withGraphExpand(true).withSubjectSeed(true)
                .withAppendixPlacement("test-two-lexical-first");

        AgentNavigationResponse<RankedResult> reserved = service.searchArtifactsForAgent(
                "Widget", null, null, base.withAppendixWindow("reserved"));
        AgentNavigationResponse<RankedResult> additive = service.searchArtifactsForAgent(
                "Widget", null, null, base.withAppendixWindow("additive"));

        // The fixture's SHAPE is the whole point, so it is asserted rather than assumed. The merged
        // list must be exactly [lexical, lexical, APPENDIX, lexical]: at maxResults=2 that is the
        // only arrangement whose two page-boundary chains are both [2, 4] while offset 1 cuts to 4
        // under `additive` and 3 under `reserved`. A corpus change that added a fourth lexical row or
        // a second caller would separate the chains, and this test would then pass for the wrong
        // reason — pinning nothing, silently.
        List<RankedResult> merged = service.searchArtifactsForAgent("Widget", null, null,
                base.withMaxResults(50).withAppendixWindow("reserved")).data();
        // Asserted as non-appendix / appendix rather than as a specific lexical phase: the cut counts
        // `matchPhase != GRAPH`, and which of EXACT/PROBE/CONTENT/BM25 an identity match earns is the
        // lexical ranker's business, not this test's. (It is PROBE here — an earlier version of this
        // assertion said BM25 and failed for a reason that had nothing to do with the property.)
        assertThat(merged).hasSize(4)
                .extracting(AppendixWindow::isAppendix)
                .containsExactly(false, false, true, false);

        // Page ONE is identical — which is why a page-local predicate could not see this either.
        assertThat(ids(additive)).isEqualTo(ids(reserved)).hasSize(2);
        assertThat(additive.pageInfo().cursor())
                .as("the cuts differ at a non-boundary offset, so the token must diverge")
                .isNotEqualTo(reserved.pageInfo().cursor());
    }

    // ───────────────────────────── the seam is not decoration

    @Test
    @DisplayName("a test-only window governs the order SERVED by the service")
    void aTestOnlyWindowGovernsAServedPage() {
        // The property feature 310's first diff gate found missing in its sibling seam. If this test
        // needed an edit to RetrievalService or AppendixWindows, the seam would be decoration.
        AppendixWindows registry = AppendixWindows.copyOfDefaults();
        registry.register(new AppendixWindow() {
            @Override
            public String name() {
                return "everything";
            }

            @Override
            public int cut(List<RankedResult> merged, int offset, int maxResults) {
                return merged == null ? 0 : merged.size();
            }
        });
        RetrievalService service = wired(registry);

        AgentNavigationResponse<RankedResult> served = service.searchArtifactsForAgent(
                QUERY, null, null, expanded(3).withAppendixWindow("everything"));

        assertThat(served.data()).hasSizeGreaterThan(3);
        assertThat(windowHint(served).orElseThrow().suggestedPatch())
                .containsEntry("window", "everything")
                // Not `additive`, so no affirmation is claimed on its behalf.
                .doesNotContainKey("monotonicityAffirmed");
    }

    // ───────────────────────────── the discriminator the cut depends on

    @Test
    @DisplayName("GRAPH phase means appendix origin — no lexical row carries it, every appendix row does")
    void graphPhaseMeansAppendixOrigin() {
        // The cut and the FR-003a prefix pin read the SAME discriminator, so if it were ever wrong
        // they would go wrong together and neither would notice. This is the executable form of that
        // assumption, on a fixture that actually contains appendix rows.
        RetrievalService service = wired();

        AgentNavigationResponse<RankedResult> served = service.searchArtifactsForAgent(
                QUERY, null, null, expanded(20).withAppendixWindow("additive"));
        List<String> offIds = ids(service.searchArtifactsForAgent(QUERY, null, null, windowed(20)));

        assertThat(graphIds(served)).as("the fixture must produce appendix rows").isNotEmpty();
        // Every GRAPH-phased row is one the lexical-only arm never returned.
        assertThat(graphIds(served)).doesNotContainAnyElementsOf(offIds);
        // And every lexically-served row keeps a non-GRAPH phase under expansion.
        assertThat(served.data().stream()
                .filter(row -> offIds.contains(row.artifactId()))
                .map(RankedResult::matchPhase))
                .isNotEmpty()
                .allSatisfy(phase -> assertThat(phase).isNotEqualTo(MatchPhase.GRAPH));
    }

    // ═════════════════════════ Feature 365 (ROADMAP #243): the DEFAULT flip ═════════════════════════
    //
    // Everything above names its window. These cases exercise the path where the caller names NOTHING,
    // which is the only path a default change can move. `evidence/decision.md` records the SC-012
    // outcome (ADOPT_DEFAULT) and the FR-014 unknown-name-fallback decision these are oracled from.

    // ───────────────────────────── T060 / RC-005a.6 leg (a), contract F5 — the reject leg

    @Test
    @DisplayName("365 T060: a token minted under the pre-flip default is REJECTED where the cuts differ")
    void aPreFlipTokenIsRejectedWhereTheTwoWindowsCutDifferently() {
        // `appendixWindow=reserved` IS the pre-flip default, byte for byte (FR-017, and ReservedWindow's
        // own javadoc: it reproduces the pre-364 inline expression). Under BOTH the pre-flip default
        // path and an explicit `reserved` request, windowChangesAnyPage compares reserved's cut against
        // RESERVED_WINDOW's, finds no offset where they differ, and suppresses the discriminator
        // (AgentSearchReadModel:184-196, :620-623) — so the two mint the same token and this one stands
        // in for a pre-flip default token exactly.
        RetrievalService service = wired();
        RetrievalControls preFlipDefault = expanded(3).withAppendixWindow("reserved");
        RetrievalControls postFlipDefault = expanded(3);

        AgentNavigationResponse<RankedResult> minted =
                service.searchArtifactsForAgent(QUERY, null, null, preFlipDefault);
        String preFlipToken = minted.pageInfo().cursor();
        assertThat(preFlipToken)
                .as("the fixture must actually paginate for this leg to mean anything")
                .isNotBlank();

        AgentNavigationResponse<RankedResult> pageOne =
                service.searchArtifactsForAgent(QUERY, null, null, postFlipDefault);
        AgentNavigationResponse<RankedResult> replayed =
                service.searchArtifactsForAgent(QUERY, null, null, postFlipDefault, preFlipToken);

        // The premise, asserted rather than assumed: the two windows really do cut differently here.
        assertThat(ids(pageOne)).isNotEqualTo(ids(minted));

        assertThat(replayed.diagnostics())
                .as("a token minted under one window must not silently re-window")
                .contains(SearchDiagnosticCodes.CURSOR_PARAMETER_MISMATCH);
        // The offset is NOT honoured: the rejection resets to offset 0 (AgentSearchReadModel:1209-1211).
        assertThat(ids(replayed)).isEqualTo(ids(pageOne));

        // ...and it is the FINGERPRINT that differs, not the generation id and not the offset. Without
        // this the leg would pass on a stale-index or invalid-token rejection instead.
        SearchCursor decodedPreFlip = SearchCursorCodec.decode(preFlipToken).orElseThrow();
        SearchCursor decodedPostFlip =
                SearchCursorCodec.decode(pageOne.pageInfo().cursor()).orElseThrow();
        assertThat(decodedPreFlip.generationId()).isEqualTo(decodedPostFlip.generationId());
        assertThat(decodedPreFlip.parameterFingerprint())
                .isNotEqualTo(decodedPostFlip.parameterFingerprint());
        assertThat(replayed.diagnostics())
                .doesNotContain(SearchDiagnosticCodes.STALE_CURSOR, SearchDiagnosticCodes.INVALID_CURSOR);
    }

    // ───────────────────────────── T061 / RC-005a.6 leg (b) — the negative control

    @Test
    @DisplayName("365 T061: where the two windows serve the SAME rows, the pre-flip token is ACCEPTED")
    void aPreFlipTokenIsAcceptedWhereTheTwoWindowsServeTheSameRows() {
        // The anti-vacuity half of the pair. The discriminator enters the fingerprint ONLY where some
        // offset's cut differs (AgentSearchReadModel:620-623; SearchCursorCodec:172), so a REJECT is
        // impossible on a query with no appendix row — demanding one would give a test that can never
        // go green. What is pinnable, and what a future change putting the window into the fingerprint
        // unconditionally would break, is the SUPPRESSION.
        RetrievalService service = wired();
        RetrievalControls preFlipDefault = expanded(3).withAppendixWindow("reserved");
        RetrievalControls postFlipDefault = expanded(3);

        // The premise, in both of its parts.
        assertThat(graphIds(service.searchArtifactsForAgent(NO_APPENDIX_QUERY, null, null, postFlipDefault)))
                .as("the premise: this query carries no appendix row, so the two cuts coincide")
                .isEmpty();
        assertThat(allPages(service, NO_APPENDIX_QUERY, postFlipDefault))
                .as("the premise: the two windows serve the same rows at every offset")
                .isEqualTo(allPages(service, NO_APPENDIX_QUERY, preFlipDefault))
                .hasSizeGreaterThan(3);

        AgentNavigationResponse<RankedResult> minted =
                service.searchArtifactsForAgent(NO_APPENDIX_QUERY, null, null, preFlipDefault);
        String preFlipToken = minted.pageInfo().cursor();
        assertThat(preFlipToken).isNotBlank();
        List<String> pageTwoUnderPreFlip = ids(service.searchArtifactsForAgent(
                NO_APPENDIX_QUERY, null, null, preFlipDefault, preFlipToken));

        AgentNavigationResponse<RankedResult> replayed = service.searchArtifactsForAgent(
                NO_APPENDIX_QUERY, null, null, postFlipDefault, preFlipToken);

        assertThat(replayed.diagnostics())
                .as("the discriminator is suppressed where it would change nothing, so this is no mismatch")
                .doesNotContain(SearchDiagnosticCodes.CURSOR_PARAMETER_MISMATCH);
        // The served page is the one the token ADDRESSED — not page one, which is what a silent
        // rejection would have produced.
        assertThat(ids(replayed)).isEqualTo(pageTwoUnderPreFlip);
        assertThat(ids(replayed))
                .isNotEqualTo(ids(service.searchArtifactsForAgent(NO_APPENDIX_QUERY, null, null, postFlipDefault)));
        // The suppression itself, at the level it happens: identical fingerprints.
        assertThat(SearchCursorCodec.decode(preFlipToken).orElseThrow().parameterFingerprint())
                .isEqualTo(SearchCursorCodec.decode(
                        service.searchArtifactsForAgent(NO_APPENDIX_QUERY, null, null, postFlipDefault)
                                .pageInfo().cursor()).orElseThrow().parameterFingerprint());
    }

    // ───────────────────────────── T062 / contract F6 — the disclosure payload on the DEFAULT path

    @Test
    @DisplayName("365 T062: the default path discloses window=additive, the affirmation and a non-zero extension")
    void theDefaultPathDisclosesTheAdditivePayload() {
        // Distinct from `additiveNamesTheWindowAndAffirmsMonotonicity`, which names the window: here the
        // caller names NOTHING, so `effective.appendixWindow()` is null and the gate's third disjunct
        // (AgentSearchReadModel:709) is satisfied by `appendixRowOnThePage` ALONE. That is the conjunct
        // the pre-impl gate read as the whole gate.
        RetrievalService service = wired();

        AgentNavigationResponse<RankedResult> served =
                service.searchArtifactsForAgent(QUERY, null, null, expanded(8));

        assertThat(served.diagnostics()).contains(SearchDiagnosticCodes.APPENDIX_WINDOW_APPLIED);
        Map<String, Object> data = windowHint(served).orElseThrow().suggestedPatch();
        assertThat(data).containsEntry("window", "additive")
                .containsEntry("monotonicityAffirmed", true)
                .doesNotContainKeys("withheldCount", "recovery");
        // Stated against the page, not against a fixture constant: the extension IS the appendix rows.
        assertThat(data).containsEntry("rowsBeyondRequested", served.data().size() - 8);
        assertThat(data).containsEntry("rowsBeyondRequested", graphIds(served).size());
        assertThat((Integer) data.get("rowsBeyondRequested")).isPositive();
    }

    // ───────────────────────────── T064 / FR-017 — the prior behaviour stays requestable

    @Test
    @DisplayName("365 T064: appendixWindow=reserved still serves exactly today's page, and it is no longer the default")
    void reservedStaysRequestableAndStillServesTodaysPage() {
        // A default whose prior behaviour becomes unrequestable is not a default change. Both halves
        // are asserted: `reserved` still serves the pre-flip page, AND it now differs from the default,
        // so the second half cannot pass by the flip having silently not happened.
        RetrievalService service = wired();

        AgentNavigationResponse<RankedResult> reserved = service.searchArtifactsForAgent(
                QUERY, null, null, expanded(8).withAppendixWindow("reserved"));
        AgentNavigationResponse<RankedResult> byDefault =
                service.searchArtifactsForAgent(QUERY, null, null, expanded(8));

        // Today's page: the reserved cut is min(size, offset + maxResults), so exactly 8 rows.
        assertThat(ids(reserved)).hasSize(8);
        assertThat(ids(byDefault)).hasSizeGreaterThan(8);
        assertThat(ids(byDefault).subList(0, 8)).isEqualTo(ids(reserved));
        assertThat(windowHint(reserved).orElseThrow().suggestedPatch())
                .containsEntry("window", "reserved")
                .containsEntry("rowsBeyondRequested", 0)
                .doesNotContainKey("monotonicityAffirmed");
    }

    // ───────────────────────────── helpers

    /**
     * A byte budget that admits the reserved page and not the additive extension.
     *
     * <p>DERIVED, not guessed: a hard-coded byte count is a fixture constant that silently stops
     * exercising the ceiling the moment a row grows a field, and the case would then pass while
     * testing nothing. This measures the reserved page's actual size and sets the budget there.
     */
    private RetrievalControls ceilingThatFitsReservedButNotTheExtension(RetrievalService service) {
        int reservedRows = service.searchArtifactsForAgent(QUERY, null, null,
                capped(1 << 20).withAppendixWindow("reserved")).data().size();
        int additiveRows = service.searchArtifactsForAgent(QUERY, null, null,
                capped(1 << 20).withAppendixWindow("additive")).data().size();
        assertThat(additiveRows)
                .as("the ceiling case is meaningless unless the additive page is actually longer")
                .isGreaterThan(reservedRows);
        // Binary-search the smallest budget that still serves the whole reserved page: the largest
        // budget strictly below the additive page's needs.
        int lo = 1;
        int hi = 1 << 20;
        while (lo < hi) {
            int mid = lo + (hi - lo) / 2;
            int served = service.searchArtifactsForAgent(QUERY, null, null,
                    capped(mid).withAppendixWindow("additive")).data().size();
            if (served >= reservedRows) {
                hi = mid;
            } else {
                lo = mid + 1;
            }
        }
        return capped(lo).withAppendixWindow("additive");
    }

    /** Expansion-on controls at a 4-row window and the given byte budget. */
    private RetrievalControls capped(int maxResponseSize) {
        return new RetrievalControls(0.0, 4, maxResponseSize, 8, 8, 200, true, Set.of(), Set.of())
                .withGraphExpand(true).withSubjectSeed(true);
    }

    private List<String> allPages(RetrievalService service, RetrievalControls controls) {
        return allPages(service, QUERY, controls);
    }

    private List<String> allPages(RetrievalService service, String query, RetrievalControls controls) {
        List<String> collected = new ArrayList<>();
        String cursor = null;
        for (int page = 0; page < 30; page++) {
            AgentNavigationResponse<RankedResult> response =
                    service.searchArtifactsForAgent(query, null, null, controls, cursor);
            response.data().forEach(row -> collected.add(row.artifactId()));
            if (!response.pageInfo().hasMore()) {
                break;
            }
            cursor = response.pageInfo().cursor();
        }
        return collected;
    }

    /**
     * A deliberately tiny corpus: the query "Widget" matches exactly THREE lexical rows, and the
     * subject has exactly ONE caller. That gives a four-row merged list, the only size at which the
     * boundary chains of the two windows can coincide while a mid-list offset separates them.
     */
    private RetrievalService wiredTiny(AppendixPlacements placements) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        List<Artifact> artifacts = List.of(
                artifact("java.class:Widget", "java.class", "Widget", "Widget subject"),
                artifact("java.class:WidgetA", "java.class", "WidgetA", "Widget helper a"),
                artifact("java.class:WidgetB", "java.class", "WidgetB", "Widget helper b"),
                artifact("java.class:LoneCaller", "java.class", "LoneCaller", "unrelated body"));
        List<Link> links = List.of(link("java.class:LoneCaller", "java.class:Widget", "calls"));
        lucene.index(artifacts, GEN);
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build(GEN, GEN, artifacts, links));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest(GEN, artifacts.size(), Map.of(), List.of(), List.of(),
                        "2026-08-31T00:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore, manifestStore,
                projectRoot, placements, null, null);
    }

    private RetrievalService wired() {
        return wired(null);
    }

    private RetrievalService wired(AppendixWindows windows) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        List<Artifact> artifacts = corpus();
        List<Link> links = links();
        lucene.index(artifacts, GEN);
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build(GEN, GEN, artifacts, links));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest(GEN, artifacts.size(), Map.of(), List.of(), List.of(),
                        "2026-08-30T00:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore, manifestStore,
                projectRoot, null, null, windows);
    }

    private RetrievalControls windowed(int maxResults) {
        return new RetrievalControls(0.0, maxResults, 1 << 20, 8, 8, 200, true, Set.of(), Set.of());
    }

    private RetrievalControls expanded(int maxResults) {
        return windowed(maxResults).withGraphExpand(true).withSubjectSeed(true);
    }

    private RetrievalControls deep() {
        return windowed(100);
    }

    private static List<Artifact> corpus() {
        List<Artifact> artifacts = new ArrayList<>();
        artifacts.add(artifact(SUBJECT, "java.class", "Dispatcher", "Dispatcher dispatch entry"));
        artifacts.add(artifact("java.method:Dispatcher#dispatch()", "java.method", "dispatch",
                "dispatch Dispatcher body"));
        // Genuine name matches, so suppression keeps them: without a lexical block LONGER than the
        // window there is nothing for the appendix to displace, and every case below would pass
        // vacuously against `additive` correctly returning the reserved page.
        for (int i = 1; i <= 12; i++) {
            artifacts.add(artifact("java.class:DispatcherAux" + i, "java.class", "DispatcherAux" + i,
                    "Dispatcher auxiliary helper " + i));
        }
        for (int i = 1; i <= 6; i++) {
            artifacts.add(artifact("java.class:Caller" + i, "java.class", "Caller" + i,
                    "unrelated caller body " + i));
        }
        artifacts.add(artifact("java.class:Orphan", "java.class", "Orphan", "orphan no neighbours"));
        // Feature 365 (T061): a second, DISJOINT lexical block, linked to nothing. See
        // NO_APPENDIX_QUERY.
        for (int i = 1; i <= 8; i++) {
            artifacts.add(artifact("java.class:Widget" + i, "java.class", "Widget" + i,
                    "Widget standalone body " + i));
        }
        return artifacts;
    }

    private static List<Link> links() {
        List<Link> links = new ArrayList<>();
        links.add(link(SUBJECT, "java.method:Dispatcher#dispatch()", "declares"));
        for (int i = 1; i <= 6; i++) {
            links.add(link("java.class:Caller" + i, SUBJECT, "calls"));
        }
        return links;
    }

    private static Artifact artifact(String id, String kind, String name, String text) {
        return new Artifact(id, kind, "root", name, "com.example." + name, "summary", text,
                "src/" + name + ".java", Map.of(), "test", GEN,
                List.of(new Evidence("test", "src/" + name + ".java", 1, 1, id, "fixture",
                        Confidence.EXACT)));
    }

    private static Link link(String source, String target, String type) {
        return new Link(source + "|" + type + "|" + target, source, target, type, Confidence.EXACT,
                "fixture", Map.of(), "test", GEN,
                List.of(new Evidence("test", "src/Graph.java", 1, 1, "x", "fixture", Confidence.EXACT)));
    }

    private static List<String> ids(AgentNavigationResponse<RankedResult> response) {
        return response.data().stream().map(RankedResult::artifactId).toList();
    }

    private static List<String> graphIds(AgentNavigationResponse<RankedResult> response) {
        return response.data().stream()
                .filter(row -> row.matchPhase() == MatchPhase.GRAPH)
                .map(RankedResult::artifactId).toList();
    }

    private static List<String> lexicalIds(AgentNavigationResponse<RankedResult> response) {
        return response.data().stream()
                .filter(row -> row.matchPhase() != MatchPhase.GRAPH)
                .map(RankedResult::artifactId).toList();
    }

    private static Optional<RefinementHint> windowHint(AgentNavigationResponse<RankedResult> response) {
        return response.refinementHints().stream()
                .filter(hint -> SearchDiagnosticCodes.APPENDIX_WINDOW_APPLIED.equals(hint.reason()))
                .findFirst();
    }
}
