package io.effective.retrieval.core.runtime.service.search;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 309 — the member-seed expander (contract C2, C4, C5, C7, C9).
 *
 * <p>Every bounded selection is asserted as an EXACT ordered or unordered id set rather than by size or
 * by "two runs agree": the failure this feature must not ship is a cap that keeps the wrong ten members,
 * and a size assertion cannot see it (TQ-007).
 */
class SubjectMemberSeedExpanderTest {

    private static final String GEN = "gen-309";
    private static final Set<String> CALLS_SCOPE = GraphExpansionReranker.SCOPED_LINK_TYPES;
    private static final Set<String> IMPL_SCOPE = GraphExpansionReranker.IMPL_SCOPED_LINK_TYPES;

    private final SubjectMemberSeedExpander expander = new SubjectMemberSeedExpander();

    // ─── C2: which subjects expand, into what ──

    @Test
    void onlyTypeKindSubjectsExpand() {
        // A java.method subject declares nothing — it is the leaf the walk already starts from.
        GraphSnapshot snapshot = snapshot(
                declares("java.class:Svc", "java.method:Svc#a()"),
                calls("java.method:Caller#x()", "java.method:Svc#a()"));

        List<RankedResult> seeds = expander.expand(snapshot,
                List.of(subject("java.method:Svc#a()", "java.method")), List.of(), CALLS_SCOPE);

        assertThat(seeds).isEmpty();
    }

    @Test
    void onlyCallableMemberKindsAreSeeded() {
        // The `declares` extractor emits six member kinds; only the two a `calls` edge can target are
        // seedable. Asserted as an exact id set: a size assertion would pass on the wrong two.
        GraphSnapshot snapshot = snapshot(
                declares("java.class:Svc", "java.method:Svc#save()"),
                declares("java.class:Svc", "java.constructor:Svc#<init>()"),
                declares("java.class:Svc", "java.field:Svc#log"),
                declares("java.class:Svc", "java.enum_constant:Svc#KIND"),
                declares("java.class:Svc", "java.record_component:Svc#id"),
                declares("java.class:Svc", "java.annotation_member:Svc#value"));

        List<RankedResult> seeds = expander.expand(snapshot,
                List.of(subject("java.class:Svc", "java.class")), List.of(), CALLS_SCOPE);

        assertThat(seeds).extracting(RankedResult::artifactId)
                .containsExactlyInAnyOrder("java.method:Svc#save()", "java.constructor:Svc#<init>()");
    }

    @Test
    void everyJavaTypeKindExpands() {
        for (String kind : List.of("java.class", "java.interface", "java.enum", "java.record",
                "java.annotation")) {
            GraphSnapshot snapshot = snapshot(declares(kind + ":T", "java.method:T#m()"));

            List<RankedResult> seeds = expander.expand(snapshot,
                    List.of(subject(kind + ":T", kind)), List.of(), CALLS_SCOPE);

            assertThat(seeds).as("kind %s", kind).extracting(RankedResult::artifactId)
                    .containsExactly("java.method:T#m()");
        }
    }

    @Test
    void aDanglingDeclaresTargetIsDroppedRatherThanFabricated() {
        // The `declares` link points at an id with no artifact in the snapshot. Seeding it would put a
        // node in the walk that does not exist.
        GraphSnapshot snapshot = snapshotWithArtifacts(
                List.of(artifact("java.class:Svc"), artifact("java.method:Svc#real()")),
                List.of(declares("java.class:Svc", "java.method:Svc#real()"),
                        declares("java.class:Svc", "java.method:Svc#ghost()")));

        List<RankedResult> seeds = expander.expand(snapshot,
                List.of(subject("java.class:Svc", "java.class")), List.of(), CALLS_SCOPE);

        assertThat(seeds).extracting(RankedResult::artifactId).containsExactly("java.method:Svc#real()");
    }

    // ─── C4: bounds and the total truncation order ──

    @Test
    void perSubjectCapRetainsExactlyTheTopTenByInScopeDegree() {
        // 14 members with strictly descending caller counts 14..1. The cap keeps the ten highest, in
        // degree order — asserted as an exact ORDERED list, since the order is part of the contract.
        List<Link> links = new ArrayList<>();
        for (int m = 14; m >= 1; m--) {
            String memberId = memberId(m);
            links.add(declares("java.class:Svc", memberId));
            for (int c = 0; c < m; c++) {
                links.add(calls("java.method:C" + m + "_" + c + "#x()", memberId));
            }
        }
        GraphSnapshot snapshot = snapshot(links.toArray(new Link[0]));

        List<RankedResult> seeds = expander.expand(snapshot,
                List.of(subject("java.class:Svc", "java.class")), List.of(), CALLS_SCOPE);

        assertThat(seeds).extracting(RankedResult::artifactId).containsExactly(
                memberId(14), memberId(13), memberId(12), memberId(11), memberId(10),
                memberId(9), memberId(8), memberId(7), memberId(6), memberId(5));
        assertThat(seeds).hasSize(SubjectMemberSeedExpander.MAX_MEMBERS_PER_SUBJECT);
    }

    @Test
    void degreeTieIsBrokenByArtifactIdAscending() {
        // Three members, all with exactly one caller ⇒ the degree key ties and artifactId decides.
        GraphSnapshot snapshot = snapshot(
                declares("java.class:Svc", "java.method:Svc#c()"),
                declares("java.class:Svc", "java.method:Svc#a()"),
                declares("java.class:Svc", "java.method:Svc#b()"),
                calls("java.method:X#1()", "java.method:Svc#c()"),
                calls("java.method:X#2()", "java.method:Svc#a()"),
                calls("java.method:X#3()", "java.method:Svc#b()"));

        List<RankedResult> seeds = expander.expand(snapshot,
                List.of(subject("java.class:Svc", "java.class")), List.of(), CALLS_SCOPE);

        assertThat(seeds).extracting(RankedResult::artifactId)
                .containsExactly("java.method:Svc#a()", "java.method:Svc#b()", "java.method:Svc#c()");
    }

    @Test
    void aggregateCapRetainsExactlyTheExpectedSetAcrossSubjects() {
        // Three subjects × 10 retained members = 30 > AGGREGATE_MEMBER_SEED_CAP(25). Degrees are laid out
        // so the global order is unambiguous: subject A's members have the top ten degrees, B's the next
        // ten, C's the last ten — so exactly C's five weakest fall off.
        List<Link> links = new ArrayList<>();
        List<String> expected = new ArrayList<>();
        int degree = 30;
        for (String subject : List.of("A", "B", "C")) {
            for (int m = 0; m < 10; m++) {
                String memberId = "java.method:" + subject + "#m" + String.format("%02d", m) + "()";
                links.add(declares("java.class:" + subject, memberId));
                for (int c = 0; c < degree; c++) {
                    links.add(calls("java.method:Caller" + degree + "_" + c + "#x()", memberId));
                }
                if (expected.size() < SubjectMemberSeedExpander.AGGREGATE_MEMBER_SEED_CAP) {
                    expected.add(memberId);
                }
                degree--;
            }
        }
        GraphSnapshot snapshot = snapshot(links.toArray(new Link[0]));

        List<RankedResult> seeds = expander.expand(snapshot,
                List.of(subject("java.class:A", "java.class"), subject("java.class:B", "java.class"),
                        subject("java.class:C", "java.class")),
                List.of(), CALLS_SCOPE);

        assertThat(seeds).extracting(RankedResult::artifactId)
                .containsExactlyElementsOf(expected);
        assertThat(seeds).hasSize(SubjectMemberSeedExpander.AGGREGATE_MEMBER_SEED_CAP);
    }

    @Test
    void perSubjectCapAppliesBeforeTheAggregateCapSoOneHubCannotStarveACoResolvedSubject() {
        // The hub declares 30 members with the HIGHEST degrees; the small subject declares one with the
        // lowest. Aggregate-first would spend all 25 slots on the hub and drop the small subject entirely.
        List<Link> links = new ArrayList<>();
        for (int m = 0; m < 30; m++) {
            String memberId = "java.method:Hub#m" + String.format("%02d", m) + "()";
            links.add(declares("java.class:Hub", memberId));
            for (int c = 0; c < 50; c++) {
                links.add(calls("java.method:HubCaller" + m + "_" + c + "#x()", memberId));
            }
        }
        links.add(declares("java.class:Small", "java.method:Small#only()"));
        links.add(calls("java.method:SmallCaller#x()", "java.method:Small#only()"));
        GraphSnapshot snapshot = snapshot(links.toArray(new Link[0]));

        List<RankedResult> seeds = expander.expand(snapshot,
                List.of(subject("java.class:Hub", "java.class"), subject("java.class:Small", "java.class")),
                List.of(), CALLS_SCOPE);

        assertThat(seeds).extracting(RankedResult::artifactId).contains("java.method:Small#only()");
        assertThat(seeds).extracting(RankedResult::artifactId)
                .filteredOn(id -> id.startsWith("java.method:Hub#"))
                .hasSize(SubjectMemberSeedExpander.MAX_MEMBERS_PER_SUBJECT);
    }

    @Test
    void orderingIsScopeAwareSoInheritanceOnlyExpansionRanksByOverridesDegree() {
        // `low` has 5 `calls` and 0 `overrides`; `high` has 0 `calls` and 2 `overrides`. Under the
        // inheritance-only scope the ORDER must invert relative to the calls scope — ranking by the wrong
        // degree would spend the cap on a member with no reachable neighbour.
        List<Link> links = new ArrayList<>();
        links.add(declares("java.class:Svc", "java.method:Svc#low()"));
        links.add(declares("java.class:Svc", "java.method:Svc#high()"));
        for (int c = 0; c < 5; c++) {
            links.add(calls("java.method:C" + c + "#x()", "java.method:Svc#low()"));
        }
        links.add(link("java.method:Sub1#high()", "java.method:Svc#high()", "overrides", Confidence.EXACT));
        links.add(link("java.method:Sub2#high()", "java.method:Svc#high()", "overrides", Confidence.EXACT));
        GraphSnapshot snapshot = snapshot(links.toArray(new Link[0]));

        List<RankedResult> callsScoped = expander.expand(snapshot,
                List.of(subject("java.class:Svc", "java.class")), List.of(), CALLS_SCOPE);
        List<RankedResult> implScoped = expander.expand(snapshot,
                List.of(subject("java.class:Svc", "java.class")), List.of(), IMPL_SCOPE);

        assertThat(callsScoped).extracting(RankedResult::artifactId)
                .containsExactly("java.method:Svc#low()", "java.method:Svc#high()");
        assertThat(implScoped).extracting(RankedResult::artifactId)
                .containsExactly("java.method:Svc#high()", "java.method:Svc#low()");
    }

    @Test
    void perSubjectCapUnderInheritanceOnlyScopeRetainsTheTopOverridersNotTheTopCallees() {
        // The cap × scope case, and the only test that sees a `calls`-always implementation. Twelve
        // members: the first six have MANY callers and NO overriders, the last six the reverse. Under
        // the inheritance-only scope the retained ten must be the six overridden members first (by
        // overrides degree) and then four of the callee-heavy ones on a zero-degree artifactId tie —
        // a `calls`-ranked implementation would keep the six callee-heavy members at the TOP instead.
        List<Link> links = new ArrayList<>();
        for (int m = 0; m < 6; m++) {
            String calleeHeavy = "java.method:Svc#callee" + m + "()";
            links.add(declares("java.class:Svc", calleeHeavy));
            for (int c = 0; c < 20; c++) {
                links.add(calls("java.method:C" + m + "_" + c + "#x()", calleeHeavy));
            }
        }
        for (int m = 0; m < 6; m++) {
            String overridden = "java.method:Svc#overridden" + m + "()";
            links.add(declares("java.class:Svc", overridden));
            for (int o = 0; o <= m; o++) { // degrees 1..6, so the order among them is unambiguous
                links.add(link("java.method:Sub" + m + "_" + o + "#y()", overridden, "overrides",
                        Confidence.EXACT));
            }
        }
        GraphSnapshot snapshot = snapshot(links.toArray(new Link[0]));

        List<RankedResult> seeds = expander.expand(snapshot,
                List.of(subject("java.class:Svc", "java.class")), List.of(), IMPL_SCOPE);

        assertThat(seeds).extracting(RankedResult::artifactId).containsExactly(
                "java.method:Svc#overridden5()", "java.method:Svc#overridden4()",
                "java.method:Svc#overridden3()", "java.method:Svc#overridden2()",
                "java.method:Svc#overridden1()", "java.method:Svc#overridden0()",
                // the callee-heavy members all have in-scope degree 0 here, so artifactId decides
                "java.method:Svc#callee0()", "java.method:Svc#callee1()",
                "java.method:Svc#callee2()", "java.method:Svc#callee3()");
    }

    @Test
    void aMemberDeclaredByTwoResolvedSubjectsIsSeededOnceAndConsumesOneSlot() {
        // FR-009's second arm: the shared member must not be charged twice, and the slot it would have
        // taken under the second subject goes to that subject's own member.
        GraphSnapshot snapshot = snapshot(
                declares("java.class:A", "java.method:Shared#m()"),
                declares("java.class:B", "java.method:Shared#m()"),
                declares("java.class:B", "java.method:B#own()"),
                calls("java.method:X#1()", "java.method:Shared#m()"),
                calls("java.method:X#2()", "java.method:B#own()"));

        List<RankedResult> seeds = expander.expand(snapshot,
                List.of(subject("java.class:A", "java.class"), subject("java.class:B", "java.class")),
                List.of(), CALLS_SCOPE);

        assertThat(seeds).extracting(RankedResult::artifactId)
                .containsExactlyInAnyOrder("java.method:Shared#m()", "java.method:B#own()");
        // And the shared member is attributed to the FIRST subject that claimed it, deterministically.
        assertThat(seeds).filteredOn(r -> r.artifactId().equals("java.method:Shared#m()"))
                .singleElement()
                .extracting(RankedResult::seedSubjectId).isEqualTo("java.class:A");
    }

    @Test
    void emptyScopeProducesNoSeedsBecauseExpansionIsOff() {
        GraphSnapshot snapshot = snapshot(declares("java.class:Svc", "java.method:Svc#m()"));

        assertThat(expander.expand(snapshot, List.of(subject("java.class:Svc", "java.class")), List.of(),
                Set.of())).isEmpty();
    }

    // ─── C5: dedup and slot accounting ──

    @Test
    void memberThatIsAlsoAResolvedSubjectIsSeededOnceAndConsumesOneSlot() {
        // `Svc#a()` is BOTH declared by Svc and independently resolved as a subject (the query named
        // both). It must not be seeded again, and the slot it would have taken must go to `Svc#b()`.
        GraphSnapshot snapshot = snapshot(
                declares("java.class:Svc", "java.method:Svc#a()"),
                declares("java.class:Svc", "java.method:Svc#b()"),
                calls("java.method:X#1()", "java.method:Svc#a()"),
                calls("java.method:X#2()", "java.method:Svc#b()"));

        List<RankedResult> seeds = expander.expand(snapshot,
                List.of(subject("java.class:Svc", "java.class"), subject("java.method:Svc#a()", "java.method")),
                List.of(prioritySeedRow("java.method:Svc#a()")), CALLS_SCOPE);

        assertThat(seeds).extracting(RankedResult::artifactId).containsExactly("java.method:Svc#b()");
    }

    @Test
    void aMemberIsNotSeededTwiceWhenTwoSubjectsAreResolved() {
        // Two distinct types, each declaring their own members; the shared id must appear once. Modelled
        // by resolving the same type twice, which the aggregate cap must not double-charge.
        GraphSnapshot snapshot = snapshot(
                declares("java.class:Svc", "java.method:Svc#a()"),
                calls("java.method:X#1()", "java.method:Svc#a()"));

        List<RankedResult> seeds = expander.expand(snapshot,
                List.of(subject("java.class:Svc", "java.class"), subject("java.class:Svc", "java.class")),
                List.of(), CALLS_SCOPE);

        assertThat(seeds).extracting(RankedResult::artifactId).containsExactly("java.method:Svc#a()");
    }

    // ─── C6/C9: attribution and score composition ──

    @Test
    void everySeedCarriesTheParentTypeIdNotItsOwnAsAttribution() {
        GraphSnapshot snapshot = snapshot(declares("java.class:Svc", "java.method:Svc#a()"));

        List<RankedResult> seeds = expander.expand(snapshot,
                List.of(subject("java.class:Svc", "java.class")), List.of(), CALLS_SCOPE);

        assertThat(seeds).hasSize(1);
        assertThat(seeds.get(0).artifactId()).isEqualTo("java.method:Svc#a()");
        assertThat(seeds.get(0).seedSubjectId()).isEqualTo("java.class:Svc");
        assertThat(seeds.get(0).matchPhase()).isEqualTo(MatchPhase.EXACT);
        assertThat(seeds.get(0).explanation()).isEqualTo("member seed");
    }

    @Test
    void memberSeedScoreIsParentScoreTimesDeclaresConfidenceWeight() {
        // The parent resolves at INFERRED and the `declares` edge is HEURISTIC, so the product is
        // observable rather than an identity — an EXACT×EXACT fixture would pass on a hard-coded 1.0.
        GraphSnapshot snapshot = snapshot(
                link("java.class:Svc", "java.method:Svc#a()", "declares", Confidence.HEURISTIC));

        List<RankedResult> seeds = expander.expand(snapshot,
                List.of(new SubjectSeedResolver.ResolvedSubject("java.class:Svc", "java.class", "Svc",
                        Confidence.INFERRED)),
                List.of(), CALLS_SCOPE);

        assertThat(seeds).hasSize(1);
        assertThat(seeds.get(0).score())
                .isCloseTo(Confidence.INFERRED.weight() * Confidence.HEURISTIC.weight(), within(1e-9));
    }

    @Test
    void anExactlyResolvedSubjectWithAnExactDeclaresEdgeYieldsTheParentScoreUnchanged() {
        GraphSnapshot snapshot = snapshot(declares("java.class:Svc", "java.method:Svc#a()"));

        List<RankedResult> seeds = expander.expand(snapshot,
                List.of(subject("java.class:Svc", "java.class")), List.of(), CALLS_SCOPE);

        assertThat(seeds.get(0).score()).isCloseTo(Confidence.EXACT.weight(), within(1e-9));
    }

    // ─── C7: the closed, ordered diagnostic reason set ──

    @Test
    void outcomeReportsExpansionOffWhenNeitherExpansionIsEnabled() {
        RetrievalControls controls = base().withSubjectSeed(true).withMemberSeed(true);

        SubjectMemberSeedExpander.Outcome outcome =
                SubjectMemberSeedExpander.outcome(controls, true, List.of(), List.of());

        assertThat(outcome.applied()).isFalse();
        assertThat(outcome.reason())
                .isEqualTo(SearchDiagnosticCodes.MEMBER_SEED_REASON_EXPANSION_OFF);
    }

    @Test
    void outcomeReportsSubjectSeedOffWhenExpansionIsOnButSubjectSeedingIsNot() {
        RetrievalControls controls = base().withGraphExpand(true).withMemberSeed(true);

        SubjectMemberSeedExpander.Outcome outcome =
                SubjectMemberSeedExpander.outcome(controls, true, List.of(), List.of());

        assertThat(outcome.reason())
                .isEqualTo(SearchDiagnosticCodes.MEMBER_SEED_REASON_SUBJECT_SEED_OFF);
    }

    @Test
    void outcomeReportsSnapshotUnavailableWhenExpansionIsOnButTheGraphIsNotServable() {
        RetrievalControls controls = base().withGraphExpand(true).withSubjectSeed(true).withMemberSeed(true);

        SubjectMemberSeedExpander.Outcome outcome =
                SubjectMemberSeedExpander.outcome(controls, false,
                        List.of(subject("java.class:Svc", "java.class")), List.of());

        assertThat(outcome.reason())
                .isEqualTo(SearchDiagnosticCodes.MEMBER_SEED_REASON_SNAPSHOT_UNAVAILABLE);
    }

    @Test
    void outcomeReportsNoTypeSubjectWhenOnlyAMethodSubjectResolved() {
        RetrievalControls controls = base().withGraphExpand(true).withSubjectSeed(true).withMemberSeed(true);

        SubjectMemberSeedExpander.Outcome outcome =
                SubjectMemberSeedExpander.outcome(controls, true,
                        List.of(subject("java.method:Svc#a()", "java.method")), List.of());

        assertThat(outcome.reason())
                .isEqualTo(SearchDiagnosticCodes.MEMBER_SEED_REASON_NO_TYPE_SUBJECT);
    }

    @Test
    void outcomeReportsNoEligibleMemberWhenATypeSubjectResolvedButSeededNothing() {
        RetrievalControls controls = base().withGraphExpand(true).withSubjectSeed(true).withMemberSeed(true);

        SubjectMemberSeedExpander.Outcome outcome =
                SubjectMemberSeedExpander.outcome(controls, true,
                        List.of(subject("java.class:Marker", "java.class")), List.of());

        assertThat(outcome.reason())
                .isEqualTo(SearchDiagnosticCodes.MEMBER_SEED_REASON_NO_ELIGIBLE_MEMBER);
    }

    @Test
    void outcomeIsAppliedWhenAtLeastOneMemberWasSeeded() {
        RetrievalControls controls = base().withGraphExpand(true).withSubjectSeed(true).withMemberSeed(true);

        SubjectMemberSeedExpander.Outcome outcome =
                SubjectMemberSeedExpander.outcome(controls, true,
                        List.of(subject("java.class:Svc", "java.class")),
                        List.of(prioritySeedRow("java.method:Svc#a()")));

        assertThat(outcome.applied()).isTrue();
        assertThat(outcome.reason()).isNull();
    }

    @Test
    void reasonPrecedenceIsHighestApplicableWhenSeveralCausesHoldAtOnce() {
        // Expansion off AND subject seeding off AND no snapshot AND no subject AND no member — every
        // cause holds. The OUTER gate must be reported: telling a reader to switch on subject seeding
        // when expansion is also off sends them to a flag that would change nothing.
        RetrievalControls allCauses = base().withMemberSeed(true);

        SubjectMemberSeedExpander.Outcome outcome =
                SubjectMemberSeedExpander.outcome(allCauses, false, List.of(), List.of());

        assertThat(outcome.reason())
                .isEqualTo(SearchDiagnosticCodes.MEMBER_SEED_REASON_EXPANSION_OFF);
        assertThat(SearchDiagnosticCodes.MEMBER_SEED_NOT_APPLIED_REASONS.indexOf(outcome.reason()))
                .isZero();
    }

    @Test
    void theReasonSetIsClosedAndOrdered() {
        assertThat(SearchDiagnosticCodes.MEMBER_SEED_NOT_APPLIED_REASONS).containsExactly(
                "expansion_off", "subject_seed_off", "snapshot_unavailable", "no_type_subject",
                "no_eligible_member");
    }

    // ─── null-tolerance ──

    @Test
    void nullSnapshotOrSubjectsYieldsNoSeedsRatherThanThrowing() {
        GraphSnapshot snapshot = snapshot(declares("java.class:Svc", "java.method:Svc#a()"));

        assertThat(expander.expand(null, List.of(subject("java.class:Svc", "java.class")), List.of(),
                CALLS_SCOPE)).isEmpty();
        assertThat(expander.expand(snapshot, null, List.of(), CALLS_SCOPE)).isEmpty();
        assertThat(expander.expand(snapshot, List.of(), List.of(), CALLS_SCOPE)).isEmpty();
        assertThat(expander.expand(snapshot, List.of(subject("java.class:Svc", "java.class")), null,
                CALLS_SCOPE)).extracting(RankedResult::artifactId)
                .containsExactly("java.method:Svc#a()");
    }

    // ─────────────────────────────────────────── fixtures ──

    private static org.assertj.core.data.Offset<Double> within(double tolerance) {
        return org.assertj.core.data.Offset.offset(tolerance);
    }

    private static String memberId(int index) {
        return "java.method:Svc#m" + String.format("%02d", index) + "()";
    }

    private static RetrievalControls base() {
        return new RetrievalControls(0.0, 50, 1 << 20, 8, 8, 200, true, Set.of(), Set.of());
    }

    private static SubjectSeedResolver.ResolvedSubject subject(String artifactId, String kind) {
        return new SubjectSeedResolver.ResolvedSubject(artifactId, kind, artifactId, Confidence.EXACT);
    }

    private static RankedResult prioritySeedRow(String artifactId) {
        return new RankedResult(artifactId, artifactId, artifactId, "", MatchPhase.EXACT, 1, 1.0,
                List.of("name"), "", false, "subject seed", Confidence.EXACT, List.of(), "java.method",
                null, null, null, null, null);
    }

    private static Link declares(String type, String member) {
        return link(type, member, "declares", Confidence.EXACT);
    }

    private static Link calls(String caller, String callee) {
        return link(caller, callee, "calls", Confidence.EXACT);
    }

    private static Link link(String source, String target, String type, Confidence confidence) {
        Evidence evidence = new Evidence("test", "src/Graph.java", 1, 1, source + " -> " + target,
                "fixture", confidence);
        return new Link(source + "|" + type + "|" + target, source, target, type, confidence, "fixture",
                Map.of(), "test", GEN, List.of(evidence));
    }

    private static GraphSnapshot snapshot(Link... links) {
        Map<String, Artifact> artifacts = new LinkedHashMap<>();
        for (Link l : links) {
            artifacts.computeIfAbsent(l.sourceId(), SubjectMemberSeedExpanderTest::artifact);
            artifacts.computeIfAbsent(l.targetId(), SubjectMemberSeedExpanderTest::artifact);
        }
        return new GraphSnapshotStore().build(GEN, GEN, new ArrayList<>(artifacts.values()),
                List.of(links));
    }

    private static GraphSnapshot snapshotWithArtifacts(List<Artifact> artifacts, List<Link> links) {
        return new GraphSnapshotStore().build(GEN, GEN, artifacts, links);
    }

    private static Artifact artifact(String id) {
        String kind = id.substring(0, id.indexOf(':'));
        String name = id.substring(id.indexOf(':') + 1);
        return new Artifact(id, kind, "root", name, name, "summary", "", "src/" + name + ".java",
                Map.of(), "test", GEN,
                List.of(new Evidence("test", "src/" + name + ".java", 1, 1, id, "fixture", Confidence.EXACT)));
    }
}
