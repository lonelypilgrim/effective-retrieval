package io.effective.retrieval.core.runtime.unreferenced;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.trace.EntrypointKindRegistry;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 191 (US1/US2/US3, TQ-005) — per-mode positives/negatives on hand-built graph fixtures with
 * a throwing {@code linksUnboundedScan} (FR-012 audit on every call): no_incoming/orphan semantics,
 * manual-link suppression, self-loops, the orphan ⊆ no_incoming invariant, framework-implicit link
 * types, linkType filtering (US3), the 152/118 no_test oracle parity cases (US2), and the FR-014
 * caveat/provenance honesty contract.
 */
class FindUnreferencedReadModelTest {

    private final FindUnreferencedReadModel model = new FindUnreferencedReadModel();

    // --- ids (deliberately NOT inserted in sorted order by the builders below) ---
    private static final String CALLER = "java.method:com.example.Caller#run()";
    private static final String CALLED = "java.method:com.example.Service#called()";
    private static final String OUTBOUND_ONLY = "java.method:com.example.Outbound#go()";
    private static final String ISOLATED = "java.method:com.example.ZIsolated#alone()";
    private static final String MANUAL_TARGET = "java.method:com.example.ManualTarget#m()";
    private static final String SELF_LOOP = "java.method:com.example.SelfLoop#recurse()";
    private static final String INJECTED = "java.class:com.example.InjectedBean";
    private static final String TEST_METHOD = "test.junit.method:com.example.ServiceTest#coversCalled";
    private static final String SIBLING = "java.method:com.example.ServiceTest#coversCalled()";
    private static final String NAMED_CLASS = "java.class:com.example.NamedCovered";
    private static final String UNCOVERED = "java.method:com.example.Uncovered#gap()";

    private FindUnreferencedResult find(GraphSnapshot snapshot, String mode, String linkType) {
        return model.find(snapshot,
                new FindUnreferencedRequest(mode, linkType, null, null, null, null, null, null),
                UnreferencedFixtures.registry(), UnreferencedFixtures.allActive(), "FRESH",
                EntrypointKindRegistry.empty());
    }

    private FindUnreferencedResult findNoTest(GraphSnapshot snapshot, Boolean productionOnly) {
        return model.find(snapshot,
                new FindUnreferencedRequest("no_test", null, null, null, null, null, null, productionOnly),
                UnreferencedFixtures.registry(), UnreferencedFixtures.allActive(), "FRESH",
                EntrypointKindRegistry.empty());
    }

    private static List<String> ids(FindUnreferencedResult result) {
        return result.entries().stream().map(FindUnreferencedResult.Entry::artifactId).toList();
    }

    private static GraphSnapshot linkFixture() {
        // CALLER --calls--> CALLED; OUTBOUND_ONLY --calls--> CALLED; ISOLATED has no links;
        // MANUAL_TARGET has ONLY a manual.* inbound link; SELF_LOOP --calls--> SELF_LOOP;
        // INJECTED has ONLY an inbound framework-implicit `injects` link.
        return UnreferencedFixtures.builder()
                .add(ISOLATED, "java.method", "alone")
                .add(CALLER, "java.method", "run")
                .add(SELF_LOOP, "java.method", "recurse")
                .add(CALLED, "java.method", "called")
                .add(MANUAL_TARGET, "java.method", "m")
                .add(OUTBOUND_ONLY, "java.method", "go")
                .add(INJECTED, "java.class", "InjectedBean")
                .link(CALLER, CALLED, "calls")
                .link(OUTBOUND_ONLY, CALLED, "calls")
                .link(CALLER, MANUAL_TARGET, "manual.calls")
                .link(SELF_LOOP, SELF_LOOP, "calls")
                .link(CALLER, INJECTED, "injects")
                .buildNoUnboundedScan();
    }

    // ===== US1: no_incoming / orphan =====

    @Test
    void noIncomingReportsExactlyTheArtifactsWithZeroInboundLinks() {
        FindUnreferencedResult result = find(linkFixture(), "no_incoming", null);

        // CALLED has inbound calls; MANUAL_TARGET an inbound manual link (US1-3); SELF_LOOP its own
        // loop; INJECTED an inbound injects. CALLER/OUTBOUND_ONLY/ISOLATED have zero inbound.
        assertThat(ids(result)).containsExactly(CALLER, OUTBOUND_ONLY, ISOLATED);
        assertThat(result.totalMatched()).isEqualTo(3);
        assertThat(result.status()).isEqualTo(FindUnreferencedResult.STATUS_OK);
    }

    @Test
    void orphanRequiresZeroInboundAndZeroOutboundLinks() {
        FindUnreferencedResult result = find(linkFixture(), "orphan", null);

        // CALLER and OUTBOUND_ONLY have outbound links → NOT orphans; only ISOLATED qualifies.
        assertThat(ids(result)).containsExactly(ISOLATED);
        assertThat(result.totalMatched()).isEqualTo(1);
    }

    @Test
    void manualInboundLinkSuppressesNoIncomingLikeAnyOtherLink() {
        FindUnreferencedResult result = find(linkFixture(), "no_incoming", null);

        assertThat(ids(result)).doesNotContain(MANUAL_TARGET); // US1 scenario 3.
    }

    @Test
    void selfLoopCountsAsBothIncomingAndOutgoing() {
        FindUnreferencedResult noIncoming = find(linkFixture(), "no_incoming", null);
        FindUnreferencedResult orphan = find(linkFixture(), "orphan", null);

        assertThat(ids(noIncoming)).doesNotContain(SELF_LOOP); // C7: never no_incoming…
        assertThat(ids(orphan)).doesNotContain(SELF_LOOP);     // …and never orphan.
    }

    @Test
    void orphanResultsAreAlwaysASubsetOfNoIncomingResults() {
        // T6/US1-2: the invariant as an explicit assertion on the same scope.
        FindUnreferencedResult noIncoming = find(linkFixture(), "no_incoming", null);
        FindUnreferencedResult orphan = find(linkFixture(), "orphan", null);

        assertThat(ids(noIncoming)).containsAll(ids(orphan));
    }

    @Test
    void frameworkImplicitInboundLinkTypesSuppressNoIncomingExactlyLikeCalls() {
        // INJECTED's only inbound link is the spring-style `injects` — absence considers ALL types.
        FindUnreferencedResult result = find(linkFixture(), "no_incoming", null);

        assertThat(ids(result)).doesNotContain(INJECTED);
    }

    // ===== US3: linkType filter =====

    @Test
    void linkTypeFilterIncludesArtifactsWithOtherInboundTypesOnly() {
        // INJECTED has inbound `injects` but NO inbound `calls` → included under linkType=calls,
        // excluded under linkType=injects, excluded unfiltered (US3 scenario 1).
        FindUnreferencedResult byCalls = find(linkFixture(), "no_incoming", "calls");
        FindUnreferencedResult byInjects = find(linkFixture(), "no_incoming", "injects");
        FindUnreferencedResult unfiltered = find(linkFixture(), "no_incoming", null);

        assertThat(ids(byCalls)).contains(INJECTED).doesNotContain(CALLED, SELF_LOOP);
        assertThat(ids(byInjects)).doesNotContain(INJECTED).contains(CALLED);
        assertThat(ids(unfiltered)).doesNotContain(INJECTED, CALLED);
        // The filtered type is named in the provenance (FR-015).
        assertThat(byCalls.provenance().evidenceLinkTypes()).containsExactly("calls");
    }

    @Test
    void unknownLinkTypeIsRejectedWithAStableDiagnosticAndNoPartialResults() {
        FindUnreferencedResult result = find(linkFixture(), "no_incoming", "no_such_type");

        assertThat(result.status()).isEqualTo(FindUnreferencedResult.STATUS_INVALID);
        assertThat(result.diagnostics()).singleElement()
                .satisfies(d -> assertThat(d.code()).isEqualTo(FindUnreferencedReadModel.INVALID_LINK_TYPE));
        assertThat(result.entries()).isEmpty();
        assertThat(result.totalMatched()).isZero();
    }

    @Test
    void manualPrefixedLinkTypePassesRegistryValidation() {
        FindUnreferencedResult result = find(linkFixture(), "no_incoming", "manual.calls");

        assertThat(result.status()).isEqualTo(FindUnreferencedResult.STATUS_OK);
        // MANUAL_TARGET has an inbound manual.calls link → excluded under that exact filter.
        assertThat(ids(result)).doesNotContain(MANUAL_TARGET).contains(CALLED);
    }

    @Test
    void linkTypeWithNonNoIncomingModeIsRejected() {
        FindUnreferencedResult noTest = find(linkFixture(), "no_test", "calls");
        FindUnreferencedResult orphan = find(linkFixture(), "orphan", "calls");

        for (FindUnreferencedResult result : List.of(noTest, orphan)) {
            assertThat(result.status()).isEqualTo(FindUnreferencedResult.STATUS_INVALID);
            assertThat(result.diagnostics()).singleElement().satisfies(d ->
                    assertThat(d.code()).isEqualTo(FindUnreferencedReadModel.LINK_TYPE_WRONG_MODE));
        }
    }

    // ===== US2: no_test (152/118 oracle parity) =====

    private static GraphSnapshot coverageFixture() {
        // CALLED: directly covered (test --calls--> CALLED).
        // SIBLING-covered: TEST_METHOD --same_method_as--> SIBLING; SIBLING --calls--> OUTBOUND_ONLY
        //   → OUTBOUND_ONLY is sibling-covered (the 118 chain).
        // NAMED_CLASS: naming-only covered (test --tests--> NAMED_CLASS).
        // UNCOVERED: a java.method with no test evidence at all.
        return UnreferencedFixtures.builder()
                .add(UNCOVERED, "java.method", "gap")
                .add(TEST_METHOD, "test.junit.method", "coversCalled")
                .add(CALLED, "java.method", "called")
                .add(SIBLING, "java.method", "coversCalledSibling")
                .add(NAMED_CLASS, "java.class", "NamedCovered")
                .add(OUTBOUND_ONLY, "java.method", "go")
                .link(TEST_METHOD, CALLED, "calls")
                .link(TEST_METHOD, SIBLING, "same_method_as")
                .link(SIBLING, OUTBOUND_ONLY, "calls")
                .link(TEST_METHOD, NAMED_CLASS, "tests")
                .buildNoUnboundedScan();
    }

    @Test
    void noTestReportsOnlySubjectsWhoseCoverageViewIsEmpty() {
        FindUnreferencedResult result = find(coverageFixture(), "no_test", null);

        // CALLED (direct), OUTBOUND_ONLY (118 sibling chain), NAMED_CLASS (naming-only = non-empty
        // view, C6) are all EXCLUDED. SIBLING itself is covered via the sibling join (its caller is the
        // test's sibling? no — SIBLING is called by nothing; verify against the oracle below).
        assertThat(ids(result)).contains(UNCOVERED)
                .doesNotContain(CALLED, OUTBOUND_ONLY, NAMED_CLASS, TEST_METHOD);
    }

    @Test
    void noTestExcludesDedicatedTestKindsButSurfacesPlainJavaMethodHelpers() {
        // T5/MIN-2: test.junit.method is excluded by kind scoping; SIBLING — a plain java.method test
        // helper with no inbound call evidence — SURFACES (intentional oracle parity, documented).
        FindUnreferencedResult result = find(coverageFixture(), "no_test", null);

        assertThat(ids(result)).doesNotContain(TEST_METHOD);
        assertThat(ids(result)).contains(SIBLING);
    }

    @Test
    void noTestNeverConsidersNonCoverableKinds() {
        GraphSnapshot snapshot = UnreferencedFixtures.builder()
                .add(UNCOVERED, "java.method", "gap")
                .add("db.table:patient", "db.table", "patient")
                .buildNoUnboundedScan();

        FindUnreferencedResult result = find(snapshot, "no_test", null);

        assertThat(ids(result)).containsExactly(UNCOVERED); // db.table is not a candidate at all.
        assertThat(result.totalMatched()).isEqualTo(1);
    }

    // ===== Feature 207 / I-2: no_test productionOnly default excludes src/test/ source =====

    private static final String PROD_UNCOVERED = "java.method:com.example.ProdSvc#gap()";
    private static final String TEST_HELPER = "java.method:com.example.support.TestHelper#util()";
    private static final String TEST_FIXTURE_CLASS = "java.class:com.example.support.FixtureBase";

    private static GraphSnapshot mainVsTestFixture() {
        // PROD_UNCOVERED: a src/main java.method with no test evidence (a genuine production gap).
        // TEST_HELPER / TEST_FIXTURE_CLASS: src/test java artifacts with no test evidence (NOT a prod gap).
        return UnreferencedFixtures.builder()
                .add(PROD_UNCOVERED, "java.method", "gap", "api", "src/main/java/com/example/ProdSvc.java")
                .add(TEST_HELPER, "java.method", "util", "api",
                        "src/test/java/com/example/support/TestHelper.java")
                .add(TEST_FIXTURE_CLASS, "java.class", "FixtureBase", "api",
                        "src/test/java/com/example/support/FixtureBase.java")
                .buildNoUnboundedScan();
    }

    @Test
    void noTestDefaultExcludesSrcTestSourceArtifacts() {
        FindUnreferencedResult result = findNoTest(mainVsTestFixture(), null); // default productionOnly=true

        // Exactly 0 results whose source path is under src/test/.
        assertThat(ids(result)).containsExactly(PROD_UNCOVERED);
        assertThat(ids(result)).doesNotContain(TEST_HELPER, TEST_FIXTURE_CLASS);
        assertThat(result.totalMatched()).isEqualTo(1);
    }

    @Test
    void noTestOptOutReincludesSrcTestSourceArtifacts() {
        FindUnreferencedResult result = findNoTest(mainVsTestFixture(), false); // productionOnly=false

        assertThat(ids(result)).containsExactlyInAnyOrder(PROD_UNCOVERED, TEST_HELPER, TEST_FIXTURE_CLASS);
        assertThat(result.totalMatched()).isEqualTo(3);
    }

    @Test
    void noTestExplicitTrueMatchesDefaultExclusion() {
        FindUnreferencedResult result = findNoTest(mainVsTestFixture(), true);

        assertThat(ids(result)).containsExactly(PROD_UNCOVERED);
    }

    @Test
    void noTestProductionOnlyTreatsMissingSourcePathAsProduction() {
        // An artifact with a blank source path is NOT under src/test/ → never silently dropped (spec edge case).
        String pathless = "java.method:com.example.NoPath#x()";
        GraphSnapshot snapshot = UnreferencedFixtures.builder()
                .add(pathless, "java.method", "x", "api", "")
                .add(TEST_HELPER, "java.method", "util", "api",
                        "src/test/java/com/example/support/TestHelper.java")
                .buildNoUnboundedScan();

        FindUnreferencedResult result = findNoTest(snapshot, null);

        assertThat(ids(result)).containsExactly(pathless);
    }

    @Test
    void noTestI1xI2CompositionClassWithCallCoveredMembersDropsOut() {
        // IMPORTANT-5: a src/main java.class with ZERO class-level tests edges but a call-covered declared
        // MEMBER. After I-1 the class coverage view is non-empty (member call-evidence), so the class must
        // DROP OUT of the default no_test result (real coverage read model is the oracle).
        String cls = "java.class:com.example.CoveredViaMember";
        String member = "java.method:com.example.CoveredViaMember#do()";
        String test = "test.junit.method:com.example.CoveredViaMemberTest#covers";
        GraphSnapshot snapshot = UnreferencedFixtures.builder()
                .add(cls, "java.class", "CoveredViaMember", "api", "src/main/java/com/example/CoveredViaMember.java")
                .add(member, "java.method", "do", "api", "src/main/java/com/example/CoveredViaMember.java")
                .add(test, "test.junit.method", "covers", "api",
                        "src/test/java/com/example/CoveredViaMemberTest.java")
                .add(PROD_UNCOVERED, "java.method", "gap", "api", "src/main/java/com/example/ProdSvc.java")
                .link(cls, member, "declares")
                .link(test, member, "calls")
                .buildNoUnboundedScan();

        FindUnreferencedResult result = findNoTest(snapshot, null);

        // The class drops out (covered via member call-evidence); the genuine prod gap and the bare member
        // (member itself is now directly call-covered too) — assert the class is NOT reported.
        assertThat(ids(result)).doesNotContain(cls, member);
        assertThat(ids(result)).contains(PROD_UNCOVERED);
    }

    // ===== honesty contract (FR-014/FR-015/FR-017) =====

    @Test
    void everyNonErrorResponseCarriesCaveatAndProvenanceAndNeverADeadCodeVerdict() {
        for (String mode : List.of("no_test", "no_incoming", "orphan")) {
            FindUnreferencedResult result = find(linkFixture(), mode, null);

            assertThat(result.caveat()).isEqualTo(FindUnreferencedReadModel.CAVEAT);
            assertThat(result.caveat().toLowerCase()).doesNotContain("dead code");
            assertThat(result.caveat()).contains("HEURISTIC");
            assertThat(result.provenance().evidenceLinkTypes()).isNotEmpty();
            assertThat(result.cleanNegative()).isFalse();
        }
    }

    @Test
    void noTestProvenanceDisplaysAllThreeOracleTypesWithActiveOwners() {
        FindUnreferencedResult result = find(coverageFixture(), "no_test", null);

        // Displayed evidence = the full oracle vocabulary (calls + sibling + naming), sorted.
        assertThat(result.provenance().evidenceLinkTypes())
                .containsExactly("calls", "same_method_as", "tests");
        // Owners ∩ activePlugins (IMP-3): java-source (calls) + tests-junit (tests/same_method_as).
        assertThat(result.provenance().activePlugins()).containsExactly("java-source", "tests-junit");
    }

    @Test
    void orphanProvenanceIsAnyWithAllActiveLinkProducers() {
        FindUnreferencedResult result = find(linkFixture(), "orphan", null);

        assertThat(result.provenance().evidenceLinkTypes()).containsExactly("any");
        // "any" expands to every declared type's owners (+ the synthetic core for manual.*).
        assertThat(result.provenance().activePlugins())
                .containsExactly("core", "java-source", "spring-beans", "tests-junit");
    }

    @Test
    void emptyButIndexedGraphIsAnHonestEmptySuccessNotNotIndexed() {
        // Spec Edge Case + close-out adjudication of critique I-A: a 0-artifact snapshot IS
        // production-reachable (indexing an empty directory succeeds with a generation-stamped
        // manifest), so the honest answer is a valid empty SUCCESS — never not_indexed (whose
        // "index then retry" remediation would loop forever on a genuinely indexed-empty corpus).
        FindUnreferencedResult result = model.find(
                UnreferencedFixtures.builder().build(),
                new FindUnreferencedRequest("orphan", null, null, null, null, null, null, null),
                UnreferencedFixtures.registry(), UnreferencedFixtures.allActive(), "FRESH",
                EntrypointKindRegistry.empty());

        assertThat(result.status()).isEqualTo(FindUnreferencedResult.STATUS_OK);
        assertThat(result.totalMatched()).isZero();
        assertThat(result.entries()).isEmpty();
        assertThat(result.nextCursor()).isNull();
        assertThat(result.freshness()).isEqualTo("FRESH"); // passthrough, NOT forced NOT_INDEXED
        assertThat(result.generationId()).isEqualTo(UnreferencedFixtures.GEN);
        assertThat(result.caveat()).startsWith(FindUnreferencedReadModel.CAVEAT);
        // Provenance is still computed (orphan → "any" + the active owners) — clean-negative honesty.
        assertThat(result.provenance().evidenceLinkTypes()).containsExactly("any");
        assertThat(result.provenance().activePlugins()).isNotEmpty();
        assertThat(result.diagnostics())
                .noneSatisfy(d -> assertThat(d.code()).isEqualTo(FindUnreferencedReadModel.NOT_INDEXED));
    }

    @Test
    void nullSnapshotIsNotIndexed() {
        FindUnreferencedResult result = model.find(null,
                new FindUnreferencedRequest("orphan", null, null, null, null, null, null, null),
                UnreferencedFixtures.registry(), UnreferencedFixtures.allActive(), "FRESH",
                EntrypointKindRegistry.empty());

        assertThat(result.status()).isEqualTo(FindUnreferencedResult.STATUS_NOT_INDEXED);
        assertThat(result.freshness()).isEqualTo("NOT_INDEXED");
    }

    @Test
    void stalePerCallVerdictPassesThroughHonestlyOnAPresentIndex() {
        // Feature 235 (FR-001, Edge Case STALE): the honest per-call status() verdict is passed through
        // verbatim on a present index — when status() reports STALE, find_unreferenced reports "STALE"
        // (NOT collapsed to FRESH or NOT_INDEXED). The RetrievalService seam now feeds status().freshness().
        FindUnreferencedResult result = model.find(
                UnreferencedFixtures.builder().build(),
                new FindUnreferencedRequest("orphan", null, null, null, null, null, null, null),
                UnreferencedFixtures.registry(), UnreferencedFixtures.allActive(), "STALE",
                EntrypointKindRegistry.empty());

        assertThat(result.status()).isEqualTo(FindUnreferencedResult.STATUS_OK);
        assertThat(result.freshness()).isEqualTo("STALE");
    }

    @Test
    void invalidModeIsRejectedWithTheStableDiagnostic() {
        FindUnreferencedResult result = find(linkFixture(), "no_such_mode", null);

        assertThat(result.status()).isEqualTo(FindUnreferencedResult.STATUS_INVALID);
        assertThat(result.diagnostics()).singleElement()
                .satisfies(d -> assertThat(d.code()).isEqualTo(FindUnreferencedReadModel.INVALID_MODE));
    }
}
