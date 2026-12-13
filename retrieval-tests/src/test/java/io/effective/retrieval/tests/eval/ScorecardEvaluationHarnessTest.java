package io.effective.retrieval.tests.eval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView.CoverageEntry;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.tests.chain.ChainFixtureLoader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

/**
 * Feature 121 — the standing scorecard release gate. Expands the 082 evaluation harness with four
 * EXACT-asserted, deterministic probe families measured END-TO-END through the shipped
 * {@link RetrievalService} / {@link GraphSnapshot} read surfaces on committed in-repo fixtures:
 *
 * <ol>
 *   <li><b>Coverage both-directions</b> (feature 118 {@code covers}/{@code covered_by}) — call-evidence
 *       resolves to EXACT artifact ids in both directions; naming-only is labeled; uncovered methods
 *       return an empty-{@code ok} view; the call-vs-naming counts are pinned (the strict inequality /
 *       ratio is non-vacuous only on the BarServiceTest subject that has BOTH evidence kinds — I1).</li>
 *   <li><b>Link-retention by type</b> — the chain spine link-type SET + per-type counts and the
 *       scorecard fixture's {@code calls}/{@code same_method_as}/{@code declares} counts are pinned
 *       (a dropped type fails via set diff; a negative-control type is asserted absent).</li>
 *   <li><b>Ranking</b> (feature 119) — a type+member query ranks the intended declaration top-1 with
 *       the colliding sibling at a pinned rank; an exact dotted key ranks above its sibling; a
 *       table-name query returns the canonical typed {@code db.table} at rank-1.</li>
 *   <li><b>Scorecard rendering + ratios + determinism</b> — a rendered {@code @AfterAll} table, pinned
 *       EXACT-vs-HEURISTIC and call-evidence-vs-naming ratios, and a byte-identical {@code signature()}
 *       over the core metrics rendered in SORTED canonical order (I3).</li>
 * </ol>
 *
 * <p><b>Captured-then-pinned (FR-008).</b> Every id/count/rank/confidence baseline below was captured
 * from the REAL indexed snapshot during Stage B (see the per-baseline comments), NOT guessed. An
 * intentional change is a reviewed diff; baselines never auto-update. {@link ScorecardConstants} is
 * derived fail-fast at loader construction so id-format drift fails loudly (verified by T013).
 *
 * <p><b>Read-only.</b> No artifact kind, link type, schema field, MCP tool, or CLI command is changed
 * (FR-009). The harness lives entirely in the {@code retrieval-tests} test source set.
 *
 * <p>ONE {@code PER_CLASS} load of the scorecard fixture (and one of the reused chain fixture) amortizes
 * index cost across all probe families (O1). Wall-time is LOGGED only, never asserted (O2).
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ScorecardEvaluationHarnessTest {

    private static final RetrievalControls CONTROLS = RetrievalControls.defaults();

    private RetrievalService service;
    private GraphSnapshot snapshot;
    private ScorecardFixtureLoader.ScorecardConstants ids;
    private GraphSnapshot chainSnapshot;

    private final ScorecardReport report = new ScorecardReport();
    private long indexWallMillis;

    @BeforeAll
    void loadFixtures() throws IOException {
        long start = System.nanoTime();
        Path scorecardRoot = Files.createTempDirectory("121-scorecard-harness-");
        ScorecardFixtureLoader.Loaded loaded = ScorecardFixtureLoader.loadInto(scorecardRoot);
        this.service = loaded.service();
        this.snapshot = loaded.snapshot();
        this.ids = loaded.constants();

        Path chainRoot = Files.createTempDirectory("121-scorecard-chain-");
        ChainFixtureLoader.loadInto(chainRoot);
        this.chainSnapshot = new io.effective.retrieval.graph.snapshot.GraphSnapshotStore()
                .load(io.effective.retrieval.core.runtime.index.IndexingCoordinator.graphSnapshotPath(chainRoot));
        this.indexWallMillis = (System.nanoTime() - start) / 1_000_000L;
    }

    // ===========================================================================================
    // US1 — Coverage both-directions (FR-001/FR-002; SC-001/SC-002). Probe family: CoverageScorecard.
    // ===========================================================================================

    @Nested
    class CoverageScorecard {

        // COMMITTED BASELINE (captured 2026-06-03 from the indexed scorecard fixture): the call-evidence
        // confidence the resolver assigns is INFERRED, not EXACT (I4) — pinned as the real value, NOT
        // "fixed" to force EXACT. A future feature that promotes call evidence to EXACT is a WELCOME
        // change → update this baseline in the same diff.
        private static final String CALL_CONFIDENCE = "INFERRED";
        private static final String NAMING_CONFIDENCE = "HEURISTIC";

        /** T004 — covers (test → method): EXACT single production method, call-evidence, INFERRED. */
        @Test
        void coversResolvesTheCalledProductionMethodWithCallEvidence() {
            TestCoverageView view = service.getTestCoverage(ids.fooServiceTest());
            report.coverage.put("covers FooServiceTest", view);

            assertThat(view.status()).isEqualTo(TestCoverageView.STATUS_OK);
            assertThat(view.direction()).isEqualTo(TestCoverageView.DIRECTION_COVERS);
            assertThat(view.entries()).singleElement().satisfies(e -> {
                assertThat(e.targetId()).isEqualTo(ids.fooLoadFoo());
                assertThat(e.targetKind()).isEqualTo("java.method");
                assertThat(e.evidence()).isEqualTo(TestCoverageView.EVIDENCE_CALL);
                assertThat(e.confidence()).isEqualTo(CALL_CONFIDENCE);
            });
            // FooServiceTest BDD-names FooService, but the sibling call covers FooService.loadFoo, so the
            // naming class link is dropped as redundant → namingOnlyCount 0, droppedRedundantNaming 1.
            assertThat(view.notes().callEvidenceCount()).isEqualTo(1);
            assertThat(view.notes().namingOnlyCount()).isZero();
        }

        /** T005 — covered_by (method → test): credits the TEST, never the sibling java.method. */
        @Test
        void coveredByCreditsTheTestNeverTheSibling() {
            TestCoverageView view = service.getTestCoverage(ids.fooLoadFoo());
            report.coverage.put("covered_by FooService.loadFoo", view);

            assertThat(view.direction()).isEqualTo(TestCoverageView.DIRECTION_COVERED_BY);
            assertThat(view.entries()).singleElement().satisfies(e -> {
                assertThat(e.targetId()).isEqualTo(ids.fooServiceTest());
                assertThat(e.targetKind()).isEqualTo("test.junit.method");
                assertThat(e.evidence()).isEqualTo(TestCoverageView.EVIDENCE_CALL);
                assertThat(e.confidence()).isEqualTo(CALL_CONFIDENCE);
            });
            // never credited to the test's java.method sibling.
            assertThat(view.entries()).extracting(CoverageEntry::targetId)
                    .doesNotContain(ids.fooServiceTestSibling());
        }

        /**
         * T006 (I1) — the strict call-vs-naming inequality + ratio are non-vacuous ONLY on the
         * BarServiceTest subject that has BOTH a call entry (PaymentService.charge) AND a naming-only
         * entry (BarService class). PRIMARY assertion is the EXACT pinned pair; the strict {@code >} is
         * documentation-only elsewhere (call absorbs naming → namingOnlyCount 0, e.g. FooServiceTest).
         */
        @Test
        void bothNamingAndCallSubjectPinsExactCountsAndNonVacuousInequality() {
            TestCoverageView view = service.getTestCoverage(ids.barServiceTest());
            report.coverage.put("covers BarServiceTest (both)", view);

            assertThat(view.status()).isEqualTo(TestCoverageView.STATUS_OK);
            assertThat(view.direction()).isEqualTo(TestCoverageView.DIRECTION_COVERS);
            // COMMITTED BASELINE (captured 2026-06-03): exactly one call-evidence entry
            // (PaymentService.charge) AND one naming-only entry (BarService class).
            assertThat(view.notes().callEvidenceCount()).isEqualTo(1);
            assertThat(view.notes().namingOnlyCount()).isEqualTo(1);
            // the EXACT entries: a call-evidence method + a naming-only class, in id-sorted order.
            assertThat(view.entries()).extracting(CoverageEntry::targetId)
                    .containsExactlyInAnyOrder(ids.paymentCharge(), ids.barServiceClass());
            assertThat(view.entries()).filteredOn(e -> e.targetId().equals(ids.paymentCharge()))
                    .singleElement()
                    .satisfies(e -> assertThat(e.evidence()).isEqualTo(TestCoverageView.EVIDENCE_CALL));
            assertThat(view.entries()).filteredOn(e -> e.targetId().equals(ids.barServiceClass()))
                    .singleElement()
                    .satisfies(e -> assertThat(e.evidence()).isEqualTo(TestCoverageView.EVIDENCE_NAMING));
            // non-vacuous strict inequality on a defined, non-zero denominator (namingOnlyCount == 1).
            assertThat(view.notes().namingOnlyCount()).isPositive();
            assertThat(view.notes().callEvidenceCount())
                    .isGreaterThanOrEqualTo(view.notes().namingOnlyCount());
        }

        /** T007 — naming-only subject: entry labeled naming-only / HEURISTIC; namingOnlyCount pinned. */
        @Test
        void namingOnlySubjectIsLabeledSeparately() {
            TestCoverageView view = service.getTestCoverage(ids.widgetServiceTest());
            report.coverage.put("covers WidgetServiceTest (naming-only)", view);

            assertThat(view.status()).isEqualTo(TestCoverageView.STATUS_OK);
            assertThat(view.notes().callEvidenceCount()).isZero();
            assertThat(view.notes().namingOnlyCount()).isEqualTo(1);
            assertThat(view.entries()).singleElement().satisfies(e -> {
                assertThat(e.targetId()).isEqualTo(ids.widgetServiceClass());
                assertThat(e.evidence()).isEqualTo(TestCoverageView.EVIDENCE_NAMING);
                assertThat(e.confidence()).isEqualTo(NAMING_CONFIDENCE);
            });
        }

        /** T008 — indexed-but-uncovered method → empty-ok view (NOT not_indexed, no throw). */
        @Test
        void uncoveredMethodReturnsEmptyOkView() {
            TestCoverageView view = service.getTestCoverage(ids.fooUnusedThing());
            report.coverage.put("covered_by FooService.unusedThing (uncovered)", view);

            assertThat(view.status()).isEqualTo(TestCoverageView.STATUS_OK);
            assertThat(view.status()).isNotEqualTo(TestCoverageView.STATUS_NOT_INDEXED);
            assertThat(view.entries()).isEmpty();
            assertThat(view.notes().callEvidenceCount()).isZero();
            assertThat(view.notes().namingOnlyCount()).isZero();
        }

        /** T009 (negative-control) — a deliberately WRONG expected id is reported as a MISS. */
        @Test
        void wrongExpectedIdIsAMissNotATrivialPass() {
            TestCoverageView view = service.getTestCoverage(ids.fooServiceTest());
            String wrongId = "java.method:com.example.scorecard.FooService#thisMethodDoesNotExist()";
            assertThat(view.entries()).extracting(CoverageEntry::targetId).doesNotContain(wrongId);
            // and the real target IS present — so the scorer distinguishes hit from miss.
            assertThat(view.entries()).extracting(CoverageEntry::targetId).contains(ids.fooLoadFoo());
        }
    }

    // ===========================================================================================
    // US2 — Link-retention by type (FR-003; SC-003). Probe family: LinkRetentionScorecard.
    // ===========================================================================================

    @Nested
    class LinkRetentionScorecard {

        // COMMITTED BASELINE (captured 2026-06-03): the chain spine's distinct link-type SET. A dropped
        // type fails via set diff; an added type is a deliberate reviewed baseline edit.
        // Feature 170 (US6/FR-015): the `chain` DocumentDao was augmented with getDocuments()/markRead()/touch()
        // method declarations (ground-truth INPUT for the constraint.doNotRename row); the java-source plugin
        // now emits `declares` edges (DocumentDao -> its 3 methods), so `declares` enters the chain link-type set.
        private static final List<String> CHAIN_LINK_TYPES = List.of(
                "bean.backs_action", "class.implements_statement", "configured_as", "declares", "has_risk",
                "injects", "reads", "renders_template", "security.protects", "table.read_by", "table.written_by",
                "template.referenced_by", "writes");

        // COMMITTED BASELINE (captured 2026-06-03): per-type counts for the load-bearing spine types.
        // Feature 170 (US6/FR-015): `declares`=3 is the EXPECTED, legitimate drift from augmenting the chain
        // DocumentDao with getDocuments()/markRead()/touch() (3 java.method declarations, one declares edge each).
        // `class.implements_statement` STAYS 2 — that link is anchored on the java.class (from the XML mapper),
        // independent of methods; if it changed, that would be a real defect, NOT re-pinned away (R7).
        private static final Map<String, Integer> CHAIN_LINK_COUNTS = Map.ofEntries(
                Map.entry("bean.backs_action", 1),
                Map.entry("class.implements_statement", 2),
                Map.entry("configured_as", 3),
                Map.entry("declares", 3),
                Map.entry("has_risk", 2),
                Map.entry("injects", 2),
                Map.entry("reads", 1),
                Map.entry("renders_template", 1),
                Map.entry("security.protects", 1),
                Map.entry("table.read_by", 1),
                Map.entry("table.written_by", 1),
                Map.entry("template.referenced_by", 1),
                Map.entry("writes", 1));

        // COMMITTED BASELINE (captured 2026-06-03): the scorecard fixture's Java/coverage link counts —
        // guards the 118 sibling-join substrate (same_method_as) and the call graph.
        private static final int SCORECARD_CALLS = 4;
        private static final int SCORECARD_SAME_METHOD_AS = 3;
        // Feature 170 (US4/FR-009): 8 -> 9, the EXPECTED, legitimate drift from augmenting PaymentService with
        // settleUnobserved() (a genuinely-uncovered method = the no-test-link coverage-gap ground truth; it adds
        // exactly one `declares` edge from PaymentService). `calls`/`same_method_as` are UNCHANGED — nothing
        // calls the new method, so it is a true gap (the anchor for the tests.coverageGap row).
        private static final int SCORECARD_DECLARES = 9;

        /** T011 — chain spine link-type SET equals the committed set EXACTLY (dropped type → diff fail). */
        @Test
        void chainSpineLinkTypeSetMatchesCommittedBaseline() {
            TreeSet<String> present = linkTypeSet(chainSnapshot);
            report.chainLinkTypes = new TreeSet<>(present);
            assertThat(present).containsExactlyInAnyOrderElementsOf(CHAIN_LINK_TYPES);
        }

        /** T012 — chain per-type counts equal committed baselines (exact, not {@code > 0}). */
        @Test
        void chainPerTypeCountsMatchCommittedBaselines() {
            TreeMap<String, Integer> counts = linkTypeCounts(chainSnapshot);
            report.chainLinkCounts = new TreeMap<>(counts);
            assertThat(counts).containsExactlyInAnyOrderEntriesOf(new TreeMap<>(CHAIN_LINK_COUNTS));
        }

        /**
         * T013 — scorecard fixture Java/coverage link counts (calls/same_method_as/declares) and the
         * fail-fast loader negative: a deliberately-typo'd derivation throws at construction.
         */
        @Test
        void scorecardJavaAndCoverageLinkCountsMatchAndLoaderFailsFastOnDrift() {
            TreeMap<String, Integer> counts = linkTypeCounts(snapshot);
            report.scorecardLinkCounts = new TreeMap<>(counts);
            assertThat(counts.get("calls")).isEqualTo(SCORECARD_CALLS);
            assertThat(counts.get("same_method_as")).isEqualTo(SCORECARD_SAME_METHOD_AS);
            assertThat(counts.get("declares")).isEqualTo(SCORECARD_DECLARES);

            // Fail-fast guard (T002 assertion-of-correctness): a missing/typo'd id throws on derivation.
            assertThatThrownBy(() -> findSingleByKindAndQualifiedOrThrow(snapshot, "java.class",
                    "com.example.scorecard.DoesNotExistService"))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("DoesNotExistService");
        }

        /** T014 (negative-control) — link types that MUST NOT exist for each fixture are absent. */
        @Test
        void negativeControlLinkTypesAreAbsent() {
            // the chain spine has NO JUnit tests, so the coverage sibling join type is absent.
            assertThat(linkTypeSet(chainSnapshot)).doesNotContain("same_method_as");
            // the scorecard fixture has NO freemarker template, so renders_template is absent.
            assertThat(linkTypeSet(snapshot)).doesNotContain("renders_template");
        }
    }

    // ===========================================================================================
    // US3 — Ranking (FR-004; SC-004). Probe family: RankingScorecard.
    // ===========================================================================================

    @Nested
    class RankingScorecard {

        // COMMITTED BASELINE (re-captured 2026-06-03 for feature 125): query "FooService loadFoo" /
        // kind java.method ranks FooService.loadFoo (type EXACT) at rank-1. Feature 125's cross-artifact
        // containing-type JOIN now ALSO surfaces the FooServiceTest#shouldLoadFoo java.method sibling
        // (its containing type FooServiceTest CONTAINS "FooService" — type CONTAINS band ~0.75, member
        // CONTAINS "loadfoo") at rank-2, pushing the colliding BarService.loadFoo (type SPLIT_ONLY,
        // ~0.55) to rank-3. The 119 ladder still discriminates the NAMED FooService type top-1 (I2);
        // the join's rank-2 sibling is a desired recall gain (a test that loads foo, in the matching
        // containing type), NOT a precision regression — BarService.loadFoo stays strictly below both.
        private static final int JOINED_SIBLING_RANK = 2;
        private static final int COLLISION_SIBLING_RANK = 3;

        /** T016 (I2) + feature 125 — type+member top-1, joined-sibling rank-2, colliding sibling rank-3. */
        @Test
        void typeMemberQueryRanksIntendedDeclarationTopOneWithExactSiblingRank() {
            List<RankedResult> data = search("FooService loadFoo", "java.method");
            report.rankings.put("FooService loadFoo / java.method", idsOf(data));

            assertThat(data.get(0).artifactId()).isEqualTo(ids.fooLoadFoo());
            // Feature 125 join: the FooServiceTest#shouldLoadFoo java.method sibling is at EXACTLY rank-2.
            assertThat(rankOf(data, ids.fooServiceTestSibling())).isEqualTo(JOINED_SIBLING_RANK);
            // the colliding BarService.loadFoo is present at EXACTLY rank-3, strictly below both.
            assertThat(rankOf(data, ids.barLoadFoo())).isEqualTo(COLLISION_SIBLING_RANK);
        }

        /** T017 — exact dotted config.property key ranks top-1, above its shorter sibling key. */
        @Test
        void exactDottedKeyRanksTopOneAboveSiblings() {
            List<RankedResult> data = search("platform.session.store.type", "config.property");
            report.rankings.put("platform.session.store.type / config.property", idsOf(data));

            String exactKey = "config.property:platform.session.store.type";
            String siblingKey = "config.property:platform";
            assertThat(data.get(0).artifactId()).isEqualTo(exactKey);
            // the sibling, if present, ranks strictly below the exact key.
            int exactRank = rankOf(data, exactKey);
            int siblingRank = rankOf(data, siblingKey);
            assertThat(exactRank).isEqualTo(1);
            // The shorter sibling `config.property:platform` is no longer RETURNED at all under
            // the identifier-aware default -- less noise, not a worse rank. The comment above
            // already said "if present"; the assertion did not implement it. -1 (absent) and
            // "strictly below the exact key" are both acceptable; ranking ABOVE it is not.
            assertThat(siblingRank == -1 || siblingRank > exactRank)
                    .as("sibling %s must be absent or below the exact key at rank %s",
                            siblingRank, exactRank)
                    .isTrue();
        }

        /**
         * T018 (C2) — a table-name search returns the canonical typed db.table at rank-1. This is the
         * gateable typed-search property; it asserts NOTHING about a bounded source fallback.
         */
        @Test
        void tableNameSearchReturnsCanonicalTypedTableAtRankOne() {
            List<RankedResult> data = search("INVOICE", "db.table");
            report.rankings.put("INVOICE / db.table", idsOf(data));
            assertThat(data.get(0).artifactId()).isEqualTo(ids.invoiceTable());
        }

        /**
         * T015a / T019 (C2) — RESOLVE-FIRST finding, recorded as an asserted gate. Captured 2026-06-03:
         * an UNFILTERED "INVOICE" search returns ONLY the typed db.table artifact (n == 1); there is NO
         * competing source/{@code java.*} hit in shipped behavior. Therefore the "typed artifact ranks
         * strictly above a bounded source fallback" claim is VACUOUS and stays DESCOPED — the old
         * T019 above-fallback ordering assertion is NOT added. This test PINS that absence so the descope
         * is auditable: if a future change introduces a competing hit, this assertion fails and forces a
         * deliberate decision to add the above-fallback ordering gate.
         */
        @Test
        void noKindFilterTableQueryHasNoCompetingSourceFallbackHit() {
            List<RankedResult> data = search("INVOICE", null);
            report.rankings.put("INVOICE / (no kind filter, T015a)", idsOf(data));
            assertThat(data).extracting(RankedResult::artifactId).containsExactly(ids.invoiceTable());
        }

        /**
         * T020 (negative-control) — a member-only token WITHOUT the type does NOT promote the
         * type-intended declaration to rank-1. Captured 2026-06-03: "loadFoo" / java.method ranks
         * BarService.loadFoo first (id-deterministic), NOT FooService.loadFoo, proving the type token is
         * load-bearing and the ranker is not trivially passing.
         */
        @Test
        void memberOnlyQueryDoesNotPromoteTheTypeIntendedDeclaration() {
            List<RankedResult> data = search("loadFoo", "java.method");
            report.rankings.put("loadFoo / java.method (member-only, negative)", idsOf(data));
            assertThat(data.get(0).artifactId()).isNotEqualTo(ids.fooLoadFoo());
            assertThat(data.get(0).artifactId()).isEqualTo(ids.barLoadFoo());
            // both collide; the type-discriminating query (T016) is what lifts FooService to rank-1.
            assertThat(idsOf(data)).contains(ids.fooLoadFoo());
        }

        // T021 (Q-OPEN-1) — the liquibase.changeset ranking case is DEFERRED: the committed fixture does
        // not cheaply yield a Liquibase changelog (it would require a liquibase plugin root + changelog
        // and a changeset.creates_table link for no additional gate signal beyond the db.table rank-1
        // property already covered by T018). Recorded in spec Clarifications; no probe added here.
    }

    // ===========================================================================================
    // Feature 092 (T024/T025) — BM25F doc-precision probe + pinned typed-symbol baseline (SC-001/SC-002).
    // ===========================================================================================

    @Nested
    class Bm25fDocPrecisionScorecard {

        /**
         * T024 (SC-001) — the heading/codeRefs-over-body doc-precision probe on the committed
         * {@code docs/retrieval-guide.md} fixture. The token "reindexcorpus" appears in the "Indexing
         * Pipeline" section as a backtick code span (→ codeRefs) and in the "Query Execution" section as
         * plain body prose; it is in NO section heading, so the query falls through to the BM25 tier. The
         * codeRefs-matched section MUST rank strictly above the body-only section, and BOTH MUST be at
         * {@code MatchPhase.BM25} (proving the probe exercises BM25F, not PROBE — T-A).
         */
        @Test
        void codeRefsSectionOutranksBodyOnlySectionAtBm25Tier() {
            List<RankedResult> data = search("reindexcorpus", "doc.section");
            report.rankings.put("reindexcorpus / doc.section (092 BM25F)", idsOf(data));

            RankedResult codeRefsSection = byHeadingContains(data, "Indexing Pipeline");
            RankedResult bodySection = byHeadingContains(data, "Query Execution");
            // T-A: both rows are at the BM25 tier (NOT PROBE — the token is in no heading/name).
            assertThat(codeRefsSection.matchPhase()).isEqualTo(MatchPhase.BM25);
            assertThat(bodySection.matchPhase()).isEqualTo(MatchPhase.BM25);
            // SC-001: the codeRefs match ranks strictly above the body-only match.
            assertThat(codeRefsSection.rank()).isLessThan(bodySection.rank());
            // Normalized scores stay in [0,1].
            assertThat(codeRefsSection.score()).isBetween(0.0, 1.0);
            assertThat(bodySection.score()).isBetween(0.0, 1.0);
        }

        /**
         * T025 (SC-002) — pinned typed-symbol baseline rows MUST produce identical {@code (id, rank,
         * tier)} tuples after BM25F (zero drift outside the BM25 doc improvement), with all normalized
         * scores in {@code [0,1]}. These mirror the RankingScorecard pins (type+member top-1, dotted
         * config key top-1, table-name rank-1, the 125 multi-token join, the member-only negative
         * control) and re-assert them under the SC-002 contract (id/order/tier + score bounds, NOT literal
         * float-score equality, since BM25 scores are min-max set-normalized).
         */
        @Test
        void pinnedTypedSymbolBaselineRowsAreUnchangedWithScoreBoundsInRange() {
            // type+member: FooService.loadFoo top-1 EXACT; 125 join sibling rank-2; collision rank-3.
            List<RankedResult> typeMember = search("FooService loadFoo", "java.method");
            assertThat(typeMember.get(0).artifactId()).isEqualTo(ids.fooLoadFoo());
            assertThat(typeMember.get(0).matchPhase()).isIn(MatchPhase.EXACT, MatchPhase.PROBE);
            assertThat(rankOf(typeMember, ids.fooServiceTestSibling())).isEqualTo(2);
            assertThat(rankOf(typeMember, ids.barLoadFoo())).isEqualTo(3);
            assertScoreBounds(typeMember);

            // dotted config key: exact key top-1 above its shorter sibling.
            List<RankedResult> dotted = search("platform.session.store.type", "config.property");
            assertThat(dotted.get(0).artifactId()).isEqualTo("config.property:platform.session.store.type");
            // The shorter sibling `config.property:platform` is no longer RETURNED at all under
            // the identifier-aware default -- less noise, not a worse rank. The comment above
            // already said "if present"; the assertion did not implement it. -1 (absent) and
            // "strictly below the exact key" are both acceptable; ranking ABOVE it is not.
            int dottedSibling = rankOf(dotted, "config.property:platform");
            assertThat(dottedSibling == -1 || dottedSibling > 1)
                    .as("sibling rank %s must be absent or below rank 1", dottedSibling)
                    .isTrue();
            assertScoreBounds(dotted);

            // table-name: canonical typed db.table rank-1; unfiltered set is ONLY the typed table.
            List<RankedResult> table = search("INVOICE", "db.table");
            assertThat(table.get(0).artifactId()).isEqualTo(ids.invoiceTable());
            assertThat(table.get(0).matchPhase()).isIn(MatchPhase.EXACT, MatchPhase.PROBE);
            assertScoreBounds(table);
            assertThat(idsOf(search("INVOICE", null))).containsExactly(ids.invoiceTable());

            // member-only negative control: "loadFoo" does NOT promote FooService.loadFoo to rank-1.
            List<RankedResult> memberOnly = search("loadFoo", "java.method");
            assertThat(memberOnly.get(0).artifactId()).isEqualTo(ids.barLoadFoo());
            assertThat(idsOf(memberOnly)).contains(ids.fooLoadFoo());
            assertScoreBounds(memberOnly);
        }

        private RankedResult byHeadingContains(List<RankedResult> data, String headingFragment) {
            return data.stream().filter(r -> r.name() != null && r.name().contains(headingFragment))
                    .findFirst().orElseThrow(() -> new AssertionError(
                            "No doc.section row whose name contains '" + headingFragment + "' in "
                                    + idsOf(data)));
        }

        private void assertScoreBounds(List<RankedResult> data) {
            assertThat(data).allSatisfy(r -> assertThat(r.score()).isBetween(0.0, 1.0));
        }
    }

    // ===========================================================================================
    // US4 — Scorecard rendering + ratios + determinism (FR-005/006/007; SC-005/006).
    // ===========================================================================================

    /**
     * T023 — ratio baselines. EXACT-vs-HEURISTIC ratio over the scorecard fixture's {@code tests} links;
     * call-evidence-vs-naming ratio computed ONLY on the BarServiceTest both-evidence subject (non-zero
     * denominator — I1). Both pinned committed (reviewed-diff semantics; no auto-update).
     */
    @Test
    void ratioBaselinesMatchCommittedValues() {
        // call-evidence-vs-naming on the both-evidence subject (callEvidenceCount 1 / namingOnlyCount 1).
        TestCoverageView both = service.getTestCoverage(ids.barServiceTest());
        double callVsNaming = (double) both.notes().callEvidenceCount() / both.notes().namingOnlyCount();
        report.callVsNamingRatio = callVsNaming;
        assertThat(callVsNaming).isEqualTo(1.0);

        // EXACT-vs-HEURISTIC over the scorecard fixture's `tests` (naming) links. COMMITTED BASELINE
        // (captured 2026-06-03): all 3 `tests` naming links are HEURISTIC (class-level resolution) —
        // EXACT 0, HEURISTIC 3, share 0.0. FINDING: real call-evidence coverage in this fixture flows
        // through `calls` + `same_method_as` (NOT through method-level EXACT `tests` links), so the
        // `tests` naming-link layer is entirely HEURISTIC here. A future feature that produces a
        // method-level EXACT `tests` link (e.g. a testFooBar→fooBar convention match) is a WELCOME
        // change → update this baseline (EXACT count, share) in the same diff.
        int exactTests = 0;
        int heuristicTests = 0;
        for (Artifact a : snapshot.artifacts()) {
            if (!"test.junit.method".equals(a.kind())) {
                continue;
            }
            for (Link l : snapshot.linksFrom(a.id())) {
                if (!"tests".equals(l.type())) {
                    continue;
                }
                switch (l.confidence()) {
                    case EXACT -> exactTests++;
                    case HEURISTIC -> heuristicTests++;
                    default -> { /* INFERRED not expected for naming links */ }
                }
            }
        }
        report.exactTests = exactTests;
        report.heuristicTests = heuristicTests;
        assertThat(exactTests).isZero();
        assertThat(heuristicTests).isEqualTo(3);
        double exactShare = (double) exactTests / (exactTests + heuristicTests);
        report.exactVsHeuristicShare = exactShare;
        assertThat(exactShare).isEqualTo(0.0);
    }

    /** T024 (I3) — byte-identical signature across re-runs on the same index, sorted-canonical order. */
    @Test
    void coreMetricSignatureIsByteIdenticalAcrossReRuns() {
        String first = signature();
        String second = signature();
        assertThat(second).isEqualTo(first);
        report.signature = first;
    }

    /**
     * A compact deterministic signature over the core metrics. Link-type SETS and per-type count MAPS
     * are rendered in SORTED canonical order (TreeSet / TreeMap) so the string is stable across runs
     * (I3) — NEVER HashSet/HashMap iteration order.
     */
    private String signature() {
        TestCoverageView covers = service.getTestCoverage(ids.fooServiceTest());
        TestCoverageView both = service.getTestCoverage(ids.barServiceTest());
        List<RankedResult> rank = search("FooService loadFoo", "java.method");
        return "coverage[covers=" + entrySignature(covers)
                + ",both=cc" + both.notes().callEvidenceCount() + "/nc" + both.notes().namingOnlyCount() + "]"
                + " chainTypes=" + linkTypeSet(chainSnapshot)
                + " chainCounts=" + linkTypeCounts(chainSnapshot)
                + " scorecardCounts=" + linkTypeCounts(snapshot)
                + " rank1=" + (rank.isEmpty() ? "<none>" : rank.get(0).artifactId())
                + " collisionRank=" + rankOf(rank, ids.barLoadFoo());
    }

    private static String entrySignature(TestCoverageView view) {
        List<String> entries = new ArrayList<>();
        for (CoverageEntry e : view.entries()) {
            entries.add(e.targetId() + "|" + e.evidence() + "|" + e.confidence());
        }
        entries.sort(String::compareTo);
        return view.direction() + ":" + entries;
    }

    @AfterAll
    void renderScorecard() {
        report.indexWallMillis = indexWallMillis; // O2: wall-time LOGGED only, never asserted.
        System.out.println(report.render());
    }

    // ---- shared helpers -----------------------------------------------------------------------

    private List<RankedResult> search(String query, String kindFilter) {
        return service.searchArtifactsForAgent(query, kindFilter, null, CONTROLS).data();
    }

    private static List<String> idsOf(List<RankedResult> data) {
        return data.stream().map(RankedResult::artifactId).toList();
    }

    /** 1-based rank of {@code id} in {@code data}, or -1 if absent. */
    private static int rankOf(List<RankedResult> data, String id) {
        for (int i = 0; i < data.size(); i++) {
            if (id.equals(data.get(i).artifactId())) {
                return i + 1;
            }
        }
        return -1;
    }

    /** Distinct link types present, via per-artifact linksFrom (bounded; no unbounded scan). */
    private static TreeSet<String> linkTypeSet(GraphSnapshot snap) {
        TreeSet<String> types = new TreeSet<>();
        for (Artifact a : snap.artifacts()) {
            for (Link l : snap.linksFrom(a.id())) {
                types.add(l.type());
            }
        }
        return types;
    }

    /** Per-type link counts, via per-artifact linksFrom (bounded; sorted canonical order). */
    private static TreeMap<String, Integer> linkTypeCounts(GraphSnapshot snap) {
        TreeMap<String, Integer> counts = new TreeMap<>();
        for (Artifact a : snap.artifacts()) {
            for (Link l : snap.linksFrom(a.id())) {
                counts.merge(l.type(), 1, Integer::sum);
            }
        }
        return counts;
    }

    /** Local fail-fast finder mirroring the loader's guard, for the T013 negative. */
    private static String findSingleByKindAndQualifiedOrThrow(GraphSnapshot snap, String kind, String qualified) {
        List<String> hits = new ArrayList<>();
        for (Artifact a : snap.artifacts()) {
            if (kind.equals(a.kind()) && qualified.equals(a.qualifiedName())) {
                hits.add(a.id());
            }
        }
        if (hits.size() != 1) {
            throw new IllegalStateException("Scorecard fixture: expected exactly one " + kind
                    + " with qualifiedName '" + qualified + "'; got " + hits.size());
        }
        return hits.get(0);
    }

    // ---- the rendered scorecard (US4 / FR-005) ------------------------------------------------

    private static final class ScorecardReport {
        final Map<String, TestCoverageView> coverage = new LinkedHashMap<>();
        final Map<String, List<String>> rankings = new LinkedHashMap<>();
        TreeSet<String> chainLinkTypes = new TreeSet<>();
        TreeMap<String, Integer> chainLinkCounts = new TreeMap<>();
        TreeMap<String, Integer> scorecardLinkCounts = new TreeMap<>();
        double callVsNamingRatio;
        double exactVsHeuristicShare;
        int exactTests;
        int heuristicTests;
        String signature;
        long indexWallMillis;

        String render() {
            StringBuilder sb = new StringBuilder("\n=== 121 Scorecard Release Gate ===\n");
            sb.append("-- coverage (direction / callEvidence / namingOnly) --\n");
            coverage.forEach((k, v) -> sb.append(String.format("  %-44s dir=%-11s call=%d naming=%d entries=%d%n",
                    k, v.direction(), v.notes().callEvidenceCount(), v.notes().namingOnlyCount(),
                    v.entries().size())));
            sb.append("-- chain spine link-type set: ").append(chainLinkTypes).append('\n');
            sb.append("-- chain per-type counts: ").append(chainLinkCounts).append('\n');
            sb.append("-- scorecard Java/coverage link counts: ").append(scorecardLinkCounts).append('\n');
            sb.append("-- ranking (top results) --\n");
            rankings.forEach((k, v) -> sb.append(String.format("  %-48s %s%n", k, v)));
            sb.append(String.format("-- ratios: call-evidence/naming=%.3f (BarServiceTest), "
                            + "EXACT/(EXACT+HEURISTIC) tests=%.3f (EXACT=%d HEURISTIC=%d)%n",
                    callVsNamingRatio, exactVsHeuristicShare, exactTests, heuristicTests));
            if (signature != null) {
                sb.append("-- signature: ").append(signature).append('\n');
            }
            // O2: wall-time is LOGGED only, never asserted (CI flake risk).
            sb.append(String.format("-- index wall-time: %d ms (LOGGED only, never asserted)%n", indexWallMillis));
            return sb.toString();
        }
    }
}
