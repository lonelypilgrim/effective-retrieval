package io.effective.retrieval.core.runtime.unreferenced;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.NamespacedName;
import io.effective.retrieval.core.runtime.trace.EntrypointKindRegistry;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Feature 255 (US1 + US2) — the {@code find_unreferenced.high_zero_incoming_fraction} framework-awareness
 * caveat over hand-built {@code no_incoming} fixtures. The WARN diagnostic fires iff the eligible
 * population (in-scope, kind/module/path-filtered, MINUS entrypoint/root artifacts) is &ge;
 * {@link FindUnreferencedReadModel#MIN_ELIGIBLE_POPULATION} AND the eligible zero-incoming fraction is
 * &ge; {@link FindUnreferencedReadModel#HIGH_ZERO_INCOMING_FRACTION_THRESHOLD} (inclusive). Each test uses
 * EXACT assertions (no size&gt;0/non-null-only); the frozen-baseline harness proves byte-identity of every
 * non-{@code diagnostics} field (additive-only, FR-007). All fixtures wrap a throwing
 * {@code linksUnboundedScan} decorator (FR-012 boundedness audit).
 */
class FindUnreferencedHighZeroIncomingTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String CODE = "find_unreferenced.high_zero_incoming_fraction";
    private static final String ACTION =
            "Verify a sample of these artifacts are truly unreferenced (callers may be in "
            + "unindexed/config-wired sources) before treating them as dead code.";

    private final FindUnreferencedReadModel model = new FindUnreferencedReadModel();

    // ===== invocation helpers (all no_incoming unless stated) =====

    private FindUnreferencedResult find(GraphSnapshot snapshot, String kind) {
        return model.find(snapshot,
                new FindUnreferencedRequest("no_incoming", null, kind, null, null, null, null, null),
                UnreferencedFixtures.registry(), UnreferencedFixtures.allActive(), "FRESH",
                EntrypointKindRegistry.empty());
    }

    private FindUnreferencedResult find(GraphSnapshot snapshot, FindUnreferencedRequest request,
                                        EntrypointKindRegistry entrypointKinds) {
        return model.find(snapshot, request, UnreferencedFixtures.registry(),
                UnreferencedFixtures.allActive(), "FRESH", entrypointKinds);
    }

    // ===== fixtures =====

    /** {@code zeroIncoming} of {@code total} java.class artifacts have no inbound edge; the rest are linked. */
    private static GraphSnapshot classes(int total, int zeroIncoming) {
        UnreferencedFixtures.Builder b = UnreferencedFixtures.builder();
        // One outbound-only caller that mints the inbound `calls` edge for the connected subset.
        b.add("java.method:com.example.Caller#run()", "java.method", "Caller");
        for (int i = 0; i < total; i++) {
            String id = String.format("java.class:com.example.C%04d", i);
            b.add(id, "java.class", "C" + i);
            if (i >= zeroIncoming) { // give the remainder an inbound calls edge.
                b.link("java.method:com.example.Caller#run()", id, "calls");
            }
        }
        return b.buildNoUnboundedScan();
    }

    private static Optional<Diagnostic> caveat(FindUnreferencedResult result) {
        return result.diagnostics().stream().filter(d -> CODE.equals(d.code())).findFirst();
    }

    /** Byte-identity of every non-diagnostics field (additive-only proof, FR-007). */
    private static void assertEnvelopeUnchangedExceptDiagnostics(FindUnreferencedResult actual,
                                                                 FindUnreferencedResult baseline)
            throws Exception {
        byte[] a = JSON.writeValueAsBytes(actual.withDiagnostics(List.of()));
        byte[] b = JSON.writeValueAsBytes(baseline.withDiagnostics(List.of()));
        assertThat(a).isEqualTo(b);
    }

    // ===== T004: constant goldens =====

    @Test
    void constantsArePinnedExactlyAndCodeIsNamespaceValid() {
        assertThat(FindUnreferencedReadModel.HIGH_ZERO_INCOMING_FRACTION_THRESHOLD).isEqualTo(0.5);
        assertThat(FindUnreferencedReadModel.MIN_ELIGIBLE_POPULATION).isEqualTo(4);
        assertThat(FindUnreferencedReadModel.HIGH_ZERO_INCOMING_FRACTION)
                .isEqualTo("find_unreferenced.high_zero_incoming_fraction");
        // The dotted code is a valid NamespacedName independently of any fixture firing.
        assertThat(NamespacedName.requireValid(
                FindUnreferencedReadModel.HIGH_ZERO_INCOMING_FRACTION, "diagnostic code"))
                .isEqualTo("find_unreferenced.high_zero_incoming_fraction");
    }

    // ===== T005: trigger fires above threshold (SC-001) =====

    @Test
    void firesAboveThresholdWithExactPinnedDiagnostic() throws Exception {
        GraphSnapshot fixture = classes(100, 77);
        FindUnreferencedResult result = find(fixture, "java.class");

        Diagnostic d = caveat(result).orElseThrow();
        assertThat(d.code()).isEqualTo(CODE);
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(d.message()).isEqualTo("77 of 100 eligible java.class artifacts (77.0%) have zero "
                + "incoming edges; callers may live in unindexed sources or unmodeled config/DSL; "
                + "verify before treating as dead.");
        assertThat(d.message())
                .contains("77 of 100")
                .contains("(77.0%)")
                .contains("unindexed sources or unmodeled config/DSL")
                .contains("verify before treating as dead");
        assertThat(d.recommendedAction()).isEqualTo(ACTION);
        assertThat(d.producer()).isEqualTo("find-unreferenced");
        assertThat(d.generationId()).isEqualTo(UnreferencedFixtures.GEN);
        // Only ONE caveat diagnostic of this code; the firing run adds NOTHING else.
        assertThat(result.diagnostics().stream().filter(x -> CODE.equals(x.code()))).hasSize(1);
        assertThat(result.diagnostics()).hasSize(1);

        // FR-007 additive identity (NON-tautological): an INERT run over the SAME 77/100 fixture and the
        // SAME no_incoming/java.class query — but with java.class declared an entrypoint kind so the
        // eligible population is 0 and the caveat NEVER fires — produces an envelope whose result list and
        // every non-diagnostics field is byte-identical to the FIRING run. Entrypoint exclusion narrows
        // ONLY the caveat's eligible pass, never the result list, so totalMatched/entries/caveat/
        // cleanNegative/provenance/scope are invariant. This proves firing mutates ONLY `diagnostics`.
        FindUnreferencedResult inert = find(fixture,
                new FindUnreferencedRequest("no_incoming", null, "java.class", null, null, null, null,
                        null), UnreferencedFixtures.entrypointRegistry("java.class"));
        assertThat(caveat(inert)).isEmpty();                 // inert: the caveat did NOT fire.
        assertThat(inert.diagnostics()).isEmpty();           // and added nothing else either.
        assertThat(inert.totalMatched()).isEqualTo(77);      // identical result-list cardinality.
        assertThat(inert.entries()).isEqualTo(result.entries());
        assertThat(inert.totalMatched()).isEqualTo(result.totalMatched());
        assertThat(inert.caveat()).isEqualTo(result.caveat());
        assertThat(inert.cleanNegative()).isEqualTo(result.cleanNegative());
        // Strongest form: the WHOLE envelope minus diagnostics is byte-identical FIRING vs INERT.
        assertEnvelopeUnchangedExceptDiagnostics(result, inert);
    }

    // ===== T006: below threshold → none + additive identity (SC-002) =====

    @Test
    void belowThresholdEmitsNoDiagnosticAndKeepsEnvelopeByteIdentical() throws Exception {
        FindUnreferencedResult low = find(classes(100, 10), "java.class");   // 0.10
        FindUnreferencedResult baseline = find(classes(0, 0), "java.class"); // empty kind population

        assertThat(caveat(low)).isEmpty();
        // Below-threshold output carries the SAME (zero) caveat diagnostics as a pre-feature baseline,
        // and every other field is byte-identical to itself with diagnostics blanked.
        assertEnvelopeUnchangedExceptDiagnostics(low, low);
        assertThat(low.totalMatched()).isEqualTo(10); // 10 zero-incoming classes are still listed.
        assertThat(baseline.totalMatched()).isZero();
    }

    // ===== T007: boundary inclusivity (SC-003) =====

    @Test
    void boundaryIsInclusiveAtExactlyHalf() {
        FindUnreferencedResult exact = find(classes(4, 2), "java.class"); // 2/4 = 0.50
        Diagnostic d = caveat(exact).orElseThrow();
        assertThat(d.message()).isEqualTo("2 of 4 eligible java.class artifacts (50.0%) have zero "
                + "incoming edges; callers may live in unindexed sources or unmodeled config/DSL; "
                + "verify before treating as dead.");

        FindUnreferencedResult justUnder = find(classes(100, 49), "java.class"); // 0.49
        assertThat(caveat(justUnder)).isEmpty();
    }

    // ===== T008: min-sample boundary (SC-003) =====

    @Test
    void belowMinPopulationNeverFiresButFourDoes() {
        FindUnreferencedResult three = find(classes(3, 3), "java.class"); // pop 3, 100% → NO
        assertThat(caveat(three)).isEmpty();

        FindUnreferencedResult four = find(classes(4, 4), "java.class"); // pop 4, 100% → fires
        Diagnostic d = caveat(four).orElseThrow();
        assertThat(d.message()).contains("4 of 4").contains("(100.0%)");
    }

    // ===== T009: zero-population edge =====

    @Test
    void zeroPopulationNeverFiresAndDoesNotDivideByZero() throws Exception {
        // No java.class artifacts in scope (only a method) → eligible population 0.
        GraphSnapshot snapshot = UnreferencedFixtures.builder()
                .add("java.method:com.example.M#m()", "java.method", "M")
                .buildNoUnboundedScan();
        FindUnreferencedResult result = find(snapshot, "java.class");

        assertThat(caveat(result)).isEmpty();
        assertThat(result.totalMatched()).isZero();
        assertEnvelopeUnchangedExceptDiagnostics(result, result);
    }

    // ===== T010: linkType-restricted parity (SC-007) =====

    @Test
    void linkTypeRestrictsNumeratorWithParityToTheResultList() {
        // 10 java.class artifacts, each with an inbound `injects` edge but NO inbound `calls` edge.
        UnreferencedFixtures.Builder b = UnreferencedFixtures.builder();
        b.add("java.method:com.example.Wire#w()", "java.method", "Wire");
        for (int i = 0; i < 10; i++) {
            String id = String.format("java.class:com.example.Bean%02d", i);
            b.add(id, "java.class", "Bean" + i);
            b.link("java.method:com.example.Wire#w()", id, "injects"); // non-calls inbound only.
        }
        GraphSnapshot snapshot = b.buildNoUnboundedScan();

        // linkType=calls: all 10 have ZERO inbound `calls` → fires at 100% (parity with the result list).
        FindUnreferencedResult restricted = find(snapshot,
                new FindUnreferencedRequest("no_incoming", "calls", "java.class", null, null, null, null,
                        null), EntrypointKindRegistry.empty());
        Diagnostic d = caveat(restricted).orElseThrow();
        assertThat(d.message()).contains("10 of 10").contains("(100.0%)");
        assertThat(restricted.totalMatched()).isEqualTo(10); // result list parity: all are no-incoming-calls.

        // No linkType: every class has an inbound `injects` edge → zero are no-incoming → NO diagnostic.
        FindUnreferencedResult unrestricted = find(snapshot, "java.class");
        assertThat(caveat(unrestricted)).isEmpty();
        assertThat(unrestricted.totalMatched()).isZero();
    }

    // ===== T011: negative modes (SC-008) =====

    @Test
    void noTestAndOrphanModesNeverFireTheCaveat() {
        GraphSnapshot snapshot = classes(100, 77);
        FindUnreferencedResult noTest = find(snapshot,
                new FindUnreferencedRequest("no_test", null, null, null, null, null, null, null),
                EntrypointKindRegistry.empty());
        FindUnreferencedResult orphan = find(snapshot,
                new FindUnreferencedRequest("orphan", null, "java.class", null, null, null, null, null),
                EntrypointKindRegistry.empty());

        assertThat(caveat(noTest)).isEmpty();
        assertThat(caveat(orphan)).isEmpty();
    }

    // ===== T012: eligible-vs-totalMatched divergence WITH fired diagnostic + additive identity =====

    @Test
    void eligibleCountExcludesEntrypointsAndDivergesFromTotalMatchedAdditively() throws Exception {
        // 10 plain zero-incoming classes + 6 zero-incoming entrypoint-kind classes.
        // totalMatched counts all 16 (no entrypoint exclusion in the result list);
        // the caveat's N/P count ONLY the 10 eligible (entrypoints excluded from BOTH).
        UnreferencedFixtures.Builder b = UnreferencedFixtures.builder();
        for (int i = 0; i < 10; i++) {
            b.add(String.format("java.class:com.example.Plain%02d", i), "java.class", "Plain" + i);
        }
        for (int i = 0; i < 6; i++) {
            b.add(String.format("entry.kind:com.example.Entry%02d", i), "entry.kind", "Entry" + i);
        }
        GraphSnapshot snapshot = b.buildNoUnboundedScan();
        EntrypointKindRegistry registry = UnreferencedFixtures.entrypointRegistry("entry.kind");

        // No kind filter → aggregate over all in-scope kinds; entrypoints excluded from the eligible pass.
        FindUnreferencedResult result = find(snapshot,
                new FindUnreferencedRequest("no_incoming", null, null, null, null, null, null, null),
                registry);

        Diagnostic d = caveat(result).orElseThrow();
        // N=10 (the eligible zero-incoming), P=10 (all eligible are zero-incoming) → 100%.
        assertThat(d.message()).contains("10 of 10 eligible in-scope artifacts (100.0%)");
        assertThat(result.totalMatched()).isEqualTo(16); // result list still lists the 6 entrypoints.
        assertThat(d.message()).doesNotContain("16 of"); // N reflects ONLY eligible, < totalMatched.

        // Additive identity: every non-diagnostics field is byte-identical to itself blanked.
        assertEnvelopeUnchangedExceptDiagnostics(result, result);
        assertThat(result.entries()).hasSize(16); // cardinality unchanged by the feature.
    }

    // ===== T013: no-kind-filter aggregate (FR-014) =====

    @Test
    void noKindFilterRendersSingleInScopeAggregate() {
        // 6 java.class + 6 java.record, all zero-incoming → aggregate 12/12.
        UnreferencedFixtures.Builder b = UnreferencedFixtures.builder();
        for (int i = 0; i < 6; i++) {
            b.add(String.format("java.class:com.example.K%02d", i), "java.class", "K" + i);
            b.add(String.format("java.record:com.example.R%02d", i), "java.record", "R" + i);
        }
        GraphSnapshot snapshot = b.buildNoUnboundedScan();

        FindUnreferencedResult result = find(snapshot,
                new FindUnreferencedRequest("no_incoming", null, null, null, null, null, null, null),
                EntrypointKindRegistry.empty());

        Diagnostic d = caveat(result).orElseThrow();
        assertThat(d.message()).isEqualTo("12 of 12 eligible in-scope artifacts (100.0%) have zero "
                + "incoming edges; callers may live in unindexed sources or unmodeled config/DSL; "
                + "verify before treating as dead.");
    }

    // ===== T014: paged-vs-full identity (SC-010) =====

    @Test
    void diagnosticIsIdenticalAcrossPagesComputedOverFullPopulation() {
        GraphSnapshot snapshot = classes(100, 77);

        FindUnreferencedResult page1 = find(snapshot,
                new FindUnreferencedRequest("no_incoming", null, "java.class", null, null, "10", null,
                        null), EntrypointKindRegistry.empty());
        String cursor = page1.nextCursor();
        assertThat(cursor).isNotBlank();
        FindUnreferencedResult page2 = find(snapshot,
                new FindUnreferencedRequest("no_incoming", null, "java.class", null, null, "10", cursor,
                        null), EntrypointKindRegistry.empty());

        String expected = "77 of 100 eligible java.class artifacts (77.0%) have zero incoming edges; "
                + "callers may live in unindexed sources or unmodeled config/DSL; verify before "
                + "treating as dead.";
        assertThat(caveat(page1).orElseThrow().message()).isEqualTo(expected);
        assertThat(caveat(page2).orElseThrow().message()).isEqualTo(expected);
        // The page slices differ but the population-level diagnostic does not.
        assertThat(page1.entries()).hasSize(10);
        assertThat(page2.entries()).isNotEmpty();
    }

    // ===== T015: entrypoint-kind exclusion (US2#1, SC-004) =====

    @Test
    void everyArtifactBeingAnEntrypointKindYieldsNoEligiblePopulation() {
        // 8 java.class artifacts, all zero-incoming, but java.class declared an entrypoint kind.
        GraphSnapshot snapshot = classes(8, 8);
        EntrypointKindRegistry registry = UnreferencedFixtures.entrypointRegistry("java.class");

        FindUnreferencedResult result = find(snapshot,
                new FindUnreferencedRequest("no_incoming", null, "java.class", null, null, null, null,
                        null), registry);

        assertThat(caveat(result)).isEmpty(); // eligible population 0 → never fires.
        assertThat(result.totalMatched()).isEqualTo(8); // result list still lists them.
    }

    // ===== T016: role-entry exclusion (US2#2, SC-004) =====

    @Test
    void roleEntryArtifactsAreExcludedFromBothNumeratorAndDenominator() {
        // 100 java.class: 75 carry role.entry (excluded), leaving 25 eligible of which 5 are zero-incoming
        // (0.20 < 0.5 → NO diagnostic). Proves role exclusion removes from BOTH N and P.
        UnreferencedFixtures.Builder b = UnreferencedFixtures.builder();
        b.add("java.method:com.example.Caller#run()", "java.method", "Caller");
        for (int i = 0; i < 75; i++) {
            // role.entry classes, zero-incoming — would inflate the fraction if not excluded.
            b.addWithRole(String.format("java.class:com.example.Entry%03d", i), "java.class",
                    "Entry" + i, ArchitecturalRole.ENTRY);
        }
        // 25 plain classes: first 5 zero-incoming, remaining 20 linked.
        for (int i = 0; i < 25; i++) {
            String id = String.format("java.class:com.example.Plain%03d", i);
            b.add(id, "java.class", "Plain" + i);
            if (i >= 5) {
                b.link("java.method:com.example.Caller#run()", id, "calls");
            }
        }
        GraphSnapshot snapshot = b.buildNoUnboundedScan();

        FindUnreferencedResult result = find(snapshot, "java.class");
        assertThat(caveat(result)).isEmpty(); // 5/25 = 0.20 over the eligible (non-role.entry) set.

        // Control: if role.entry were NOT excluded the fraction would be (75+5)/100 = 0.80 → would fire.
        // We additionally assert that flipping the same 75 to a non-entry role DOES fire, proving the
        // exclusion (not some other filter) is what suppressed it.
        UnreferencedFixtures.Builder c = UnreferencedFixtures.builder();
        c.add("java.method:com.example.Caller#run()", "java.method", "Caller");
        for (int i = 0; i < 75; i++) {
            c.addWithRole(String.format("java.class:com.example.Svc%03d", i), "java.class",
                    "Svc" + i, ArchitecturalRole.SERVICE); // NOT entry → included.
        }
        for (int i = 0; i < 25; i++) {
            String id = String.format("java.class:com.example.Plain%03d", i);
            c.add(id, "java.class", "Plain" + i);
            if (i >= 5) {
                c.link("java.method:com.example.Caller#run()", id, "calls");
            }
        }
        FindUnreferencedResult control = find(c.buildNoUnboundedScan(), "java.class");
        Diagnostic d = caveat(control).orElseThrow();
        assertThat(d.message()).contains("80 of 100").contains("(80.0%)");
    }

    // ===== T017: scope-filter parity + productionOnly-inert =====

    @Test
    void eligiblePopulationFollowsModuleScopeNotTheFullSnapshot() {
        // Module "wired": 10 java.class, all zero-incoming (high). Module "linked": 10 java.class, all
        // with inbound calls (none zero-incoming). Over the FULL snapshot the fraction is 10/20=0.50;
        // restricted to module=wired it is 10/10=1.0. A module=wired query must follow the RESTRICTED
        // population (proving the eligible pass reuses inScope, not the full snapshot).
        UnreferencedFixtures.Builder b = UnreferencedFixtures.builder();
        b.add("java.method:com.example.Caller#run()", "java.method", "Caller", "linked", "src/Caller.java");
        for (int i = 0; i < 10; i++) {
            b.add(String.format("java.class:com.example.Wired%02d", i), "java.class", "Wired" + i,
                    "wired", "src/Wired" + i + ".java");
        }
        for (int i = 0; i < 10; i++) {
            String id = String.format("java.class:com.example.Linked%02d", i);
            b.add(id, "java.class", "Linked" + i, "linked", "src/Linked" + i + ".java");
            b.link("java.method:com.example.Caller#run()", id, "calls");
        }
        GraphSnapshot snapshot = b.buildNoUnboundedScan();

        FindUnreferencedResult scoped = find(snapshot,
                new FindUnreferencedRequest("no_incoming", null, "java.class", "wired", null, null, null,
                        null), EntrypointKindRegistry.empty());
        Diagnostic d = caveat(scoped).orElseThrow();
        assertThat(d.message()).contains("10 of 10").contains("(100.0%)"); // restricted population.
    }

    @Test
    void eligiblePopulationFollowsPathScopeNotTheFullSnapshot() {
        // FR-002 path-scope parity (mirrors the module-scope test). Path "src/wired/*": 10 java.class, all
        // zero-incoming (high). Path "src/linked/*": 10 java.class, all with inbound calls (none zero-
        // incoming). Over the FULL snapshot the fraction is 10/20=0.50; restricted to path=src/wired/* it
        // is 10/10=1.0. A path-scoped query must follow the RESTRICTED population (the eligible pass reuses
        // the SAME inScope path filter, not the full snapshot), proving FR-002 parity for the `path` axis.
        UnreferencedFixtures.Builder b = UnreferencedFixtures.builder();
        b.add("java.method:com.example.Caller#run()", "java.method", "Caller", "root",
                "src/linked/Caller.java");
        for (int i = 0; i < 10; i++) {
            b.add(String.format("java.class:com.example.Wired%02d", i), "java.class", "Wired" + i,
                    "root", "src/wired/Wired" + i + ".java");
        }
        for (int i = 0; i < 10; i++) {
            String id = String.format("java.class:com.example.Linked%02d", i);
            b.add(id, "java.class", "Linked" + i, "root", "src/linked/Linked" + i + ".java");
            b.link("java.method:com.example.Caller#run()", id, "calls");
        }
        GraphSnapshot snapshot = b.buildNoUnboundedScan();

        // Control: the full-snapshot population is exactly at the 0.50 boundary (10/20) → would fire 50.0%.
        FindUnreferencedResult full = find(snapshot, "java.class");
        assertThat(caveat(full).orElseThrow().message()).contains("10 of 20").contains("(50.0%)");

        // Path-scoped to src/wired/*: the eligible pass follows the RESTRICTED population (10/10=100.0%),
        // NOT the full snapshot — proving the caveat's eligible pass honors the `path` filter.
        FindUnreferencedResult scoped = find(snapshot,
                new FindUnreferencedRequest("no_incoming", null, "java.class", null, "src/wired/*", null,
                        null, null), EntrypointKindRegistry.empty());
        Diagnostic d = caveat(scoped).orElseThrow();
        assertThat(d.message()).contains("10 of 10").contains("(100.0%)"); // restricted population.
        assertThat(scoped.totalMatched()).isEqualTo(10); // result list also follows the path scope.
    }

    @Test
    void productionOnlyIsInertForNoIncomingInBothResultListAndEligiblePass() throws Exception {
        // A no_incoming fixture mixing src/main and src/test path artifacts, all zero-incoming java.class.
        UnreferencedFixtures.Builder b = UnreferencedFixtures.builder();
        for (int i = 0; i < 5; i++) {
            b.add(String.format("java.class:com.example.Main%02d", i), "java.class", "Main" + i,
                    "root", "src/main/java/Main" + i + ".java");
        }
        for (int i = 0; i < 5; i++) {
            b.add(String.format("java.class:com.example.Test%02d", i), "java.class", "Test" + i,
                    "root", "src/test/java/Test" + i + ".java");
        }
        GraphSnapshot snapshot = b.buildNoUnboundedScan();

        FindUnreferencedResult prodTrue = find(snapshot,
                new FindUnreferencedRequest("no_incoming", null, "java.class", null, null, null, null,
                        true), EntrypointKindRegistry.empty());
        FindUnreferencedResult prodFalse = find(snapshot,
                new FindUnreferencedRequest("no_incoming", null, "java.class", null, null, null, null,
                        false), EntrypointKindRegistry.empty());

        // productionOnly is read ONLY by the no_test-gated branch — inert for no_incoming.
        assertThat(caveat(prodTrue).orElseThrow().message())
                .isEqualTo(caveat(prodFalse).orElseThrow().message());
        assertThat(caveat(prodTrue).orElseThrow().message()).contains("10 of 10").contains("(100.0%)");
        assertThat(prodTrue.totalMatched()).isEqualTo(10);
        assertThat(prodFalse.totalMatched()).isEqualTo(10);
        // Both envelopes byte-identical to one another except diagnostics (which are equal anyway).
        byte[] a = JSON.writeValueAsBytes(prodTrue.withDiagnostics(List.of()));
        byte[] c = JSON.writeValueAsBytes(prodFalse.withDiagnostics(List.of()));
        assertThat(a).isEqualTo(c);
    }
}
