package io.effective.retrieval.core.runtime.fixcontext;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Neighbor;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 086 — read-model happy-path + section semantics with EXACT assertions (constitution IV). Covers
 * AC-001 (unsupported kind), AC-002 (subject + callers/callees with DISTINCT confidence/resolutionStrategy),
 * AC-003 (coverage delegation), AC-004 (coverage gap), AC-005 (not-indexed), AC-006 (files), AC-007
 * (uncertainty scalars + codes==[]). Synthetic fixtures only.
 */
class FixContextReadModelTest {

    private final FixContextReadModel model = new FixContextReadModel();

    private static final String SUBJECT = "java.method:com.example.impl.PatientServiceImpl#savePatient(Patient)";
    private static final String SUBJECT_TYPE = "java.class:com.example.impl.PatientServiceImpl";

    // ===== AC-002 (FR-003/004/005/006) =====

    @Test
    void happyPathPinsSubjectAndCallersAndCalleesWithDistinctConfidenceAndStrategy() {
        String callerExact = "java.method:com.example.web.PatientController#create(Patient)";
        String callerInferred = "java.method:com.example.api.PatientService#savePatient(Patient)";
        String callee = "java.method:com.example.dao.PatientDao#persist(Patient)";

        GraphSnapshot snapshot = FixContextFixtures.builder()
                // adversarial insertion order: callee + inferred caller before exact caller.
                .add(callee, "java.method", "persist", "b/Dao.java")
                .add(callerInferred, "java.method", "savePatient", "c/Api.java")
                .add(SUBJECT, "java.method", "savePatient", "a/Svc.java")
                .add(callerExact, "java.method", "create", "d/Web.java")
                .add(SUBJECT_TYPE, "java.class", "PatientServiceImpl", "a/Svc.java")
                .declares(SUBJECT_TYPE, SUBJECT)
                .calls(callerInferred, SUBJECT, Confidence.INFERRED, "single-implementor-interface", null)
                .calls(callerExact, SUBJECT, Confidence.EXACT, "exact-member", null)
                .calls(SUBJECT, callee, Confidence.INFERRED, "declaring-class-fallback", 3)
                .build();

        FixContextPacket packet = model.assemble(snapshot, SUBJECT);

        assertThat(packet.status()).isEqualTo(FixContextPacket.STATUS_OK);
        // Subject identity + source evidence from evidence().get(0) (I1).
        assertThat(packet.subject().id()).isEqualTo(SUBJECT);
        assertThat(packet.subject().name()).isEqualTo("savePatient");
        assertThat(packet.subject().kind()).isEqualTo("java.method");
        assertThat(packet.subject().containingTypeId()).isEqualTo(SUBJECT_TYPE);
        assertThat(packet.subject().sourcePath()).isEqualTo("a/Svc.java");
        assertThat(packet.subject().lineStart()).isEqualTo(10);
        assertThat(packet.subject().lineEnd()).isEqualTo(20);
        assertThat(packet.subject().confidence()).isEqualTo("EXACT");

        // Callers: exactly 2, ordered confidence-rank-then-id (EXACT before INFERRED).
        assertThat(packet.callers().neighbors()).hasSize(2);
        Neighbor first = packet.callers().neighbors().get(0);
        assertThat(first.targetId()).isEqualTo(callerExact);
        assertThat(first.confidence()).isEqualTo("EXACT");
        assertThat(first.resolutionStrategy()).isEqualTo("exact-member");
        Neighbor second = packet.callers().neighbors().get(1);
        assertThat(second.targetId()).isEqualTo(callerInferred);
        assertThat(second.confidence()).isEqualTo("INFERRED");
        assertThat(second.resolutionStrategy()).isEqualTo("single-implementor-interface");
        assertThat(packet.callers().truncated()).isFalse();

        // Callees: exactly 1, pinning BOTH confidence AND the REAL precision string + candidateCount.
        assertThat(packet.callees().neighbors()).hasSize(1);
        Neighbor calleeNeighbor = packet.callees().neighbors().get(0);
        assertThat(calleeNeighbor.targetId()).isEqualTo(callee);
        assertThat(calleeNeighbor.confidence()).isEqualTo("INFERRED");
        assertThat(calleeNeighbor.resolutionStrategy()).isEqualTo("declaring-class-fallback");
        assertThat(calleeNeighbor.candidateCount()).isEqualTo(3);
    }

    @Test
    void neighborWithoutResolutionStrategyFieldSurfacesUnknownAndNullCandidateCount() {
        String callee = "java.method:com.example.dao.PatientDao#persist(Patient)";
        GraphSnapshot snapshot = FixContextFixtures.builder()
                .add(SUBJECT, "java.method", "savePatient", "a/Svc.java")
                .add(callee, "java.method", "persist", "b/Dao.java")
                .callsNoFields(SUBJECT, callee, Confidence.HEURISTIC)
                .build();

        FixContextPacket packet = model.assemble(snapshot, SUBJECT);

        Neighbor neighbor = packet.callees().neighbors().get(0);
        assertThat(neighbor.resolutionStrategy()).isEqualTo("unknown");
        assertThat(neighbor.candidateCount()).isNull();
        assertThat(neighbor.confidence()).isEqualTo("HEURISTIC");
    }

    // ===== AC-003 (FR-007) coverage delegation =====

    @Test
    void coverageSectionDelegatesToTestCoverageReadModelAndPinsCoveringTest() {
        String test = "test.junit.method:com.example.PatientServiceTest#savePatient";
        String testSibling = "java.method:com.example.PatientServiceTest#savePatient";
        GraphSnapshot snapshot = FixContextFixtures.builder()
                .add(SUBJECT, "java.method", "savePatient", "a/Svc.java")
                .add(test, "test.junit.method", "savePatient", "t/SvcTest.java")
                .add(testSibling, "java.method", "savePatient", "t/SvcTest.java")
                // 118: the test's call evidence lives on its java.method sibling.
                .sameMethodAs(test, testSibling)
                .calls(testSibling, SUBJECT, Confidence.EXACT, "exact-member", null)
                .build();

        FixContextPacket packet = model.assemble(snapshot, SUBJECT);

        assertThat(packet.coverage().status()).isEqualTo(TestCoverageView.STATUS_OK);
        assertThat(packet.coverage().direction()).isEqualTo(TestCoverageView.DIRECTION_COVERED_BY);
        assertThat(packet.coverage().entries()).hasSize(1);
        TestCoverageView.CoverageEntry entry = packet.coverage().entries().get(0);
        assertThat(entry.targetId()).isEqualTo(test);
        assertThat(entry.evidence()).isEqualTo(TestCoverageView.EVIDENCE_CALL);
        assertThat(packet.coverageGap()).isFalse();
    }

    // ===== AC-004 (FR-008) coverage gap =====

    @Test
    void methodWithoutCoverageReportsOkStatusEmptyEntriesAndCoverageGap() {
        GraphSnapshot snapshot = FixContextFixtures.builder()
                .add(SUBJECT, "java.method", "savePatient", "a/Svc.java")
                .build();

        FixContextPacket packet = model.assemble(snapshot, SUBJECT);

        assertThat(packet.coverage().status()).isEqualTo(TestCoverageView.STATUS_OK);
        assertThat(packet.coverage().entries()).isEmpty();
        assertThat(packet.coverageGap()).isTrue();
        assertThat(packet.status()).isEqualTo(FixContextPacket.STATUS_OK);
    }

    // ===== AC-001 (FR-001) unsupported kind =====

    @Test
    void nonJavaMethodSubjectIsRejectedWithUnsupportedKindAndPinnedRecoveryHint() {
        // Feature 266: java.method AND java.class are now supported; use java.field for the rejection probe.
        String fieldId = "java.field:com.example.Foo#bar";
        GraphSnapshot snapshot = FixContextFixtures.builder()
                .add(fieldId, "java.field", "bar", "a/Foo.java")
                .build();

        FixContextPacket packet = model.assemble(snapshot, fieldId);

        assertThat(packet.status()).isEqualTo(FixContextPacket.STATUS_UNSUPPORTED_KIND);
        assertThat(packet.subject()).isNull();
        assertThat(packet.callers().neighbors()).isEmpty();
        assertThat(packet.callees().neighbors()).isEmpty();
        assertThat(packet.likelyChangeFiles().paths()).isEmpty();
        assertThat(packet.doNotTouchFiles().paths()).isEmpty();
        assertThat(packet.coverage()).isNull();
        assertThat(packet.recoveryHint()).isEqualTo(FixContextPacket.UNSUPPORTED_KIND_HINT);
        // FR-007: the hint now names BOTH supported kinds.
        assertThat(packet.recoveryHint()).contains("java.method");
        assertThat(packet.recoveryHint()).contains("java.class");
    }

    // ===== AC-005 (FR-002) not-indexed: three distinct degenerate inputs =====

    @Test
    void onlyNullSnapshotIsNotIndexedUnresolvedSubjectOnPresentIndexIsSubjectNotFound() {
        // Feature 235 (FR-003/FR-003b) re-baseline: only snapshot == null is the true not_indexed. An unknown
        // id OR a null subject on a PRESENT (non-empty) index is subject_not_found, NOT not_indexed — the old
        // behavior falsely reported not_indexed (a re-index loop trap) for any unresolved subject.
        GraphSnapshot snapshot = FixContextFixtures.builder()
                .add(SUBJECT, "java.method", "savePatient", "a/Svc.java")
                .build();

        assertThat(model.assemble(snapshot, "java.method:com.example.Absent#nope()").status())
                .isEqualTo(FixContextPacket.STATUS_SUBJECT_NOT_FOUND);
        assertThat(model.assemble(snapshot, null).status())
                .isEqualTo(FixContextPacket.STATUS_SUBJECT_NOT_FOUND);
        // The only true not_indexed: no index bound at all.
        assertThat(model.assemble(null, SUBJECT).status())
                .isEqualTo(FixContextPacket.STATUS_NOT_INDEXED);
    }

    // ===== AC-006 (FR-009/010) files =====

    @Test
    void likelyChangeAndDoNotTouchFilesAreDerivedAndSortedFromEvidenceSourcePaths() {
        String callee = "java.method:com.example.dao.Dao#persist()";
        String caller = "java.method:com.example.web.Web#create()";
        GraphSnapshot snapshot = FixContextFixtures.builder()
                .add(SUBJECT, "java.method", "savePatient", "a/Svc.java")
                .add(SUBJECT_TYPE, "java.class", "PatientServiceImpl", "a/Svc.java")
                .add(callee, "java.method", "persist", "b/Dao.java")
                .add(caller, "java.method", "create", "c/Web.java")
                .declares(SUBJECT_TYPE, SUBJECT)
                .calls(SUBJECT, callee, Confidence.EXACT, "exact-member", null)
                .calls(caller, SUBJECT, Confidence.EXACT, "exact-member", null)
                .build();

        FixContextPacket packet = model.assemble(snapshot, SUBJECT);

        // likely = subject (a/Svc.java) + callee (b/Dao.java), distinct + sorted.
        assertThat(packet.likelyChangeFiles().paths()).containsExactly("a/Svc.java", "b/Dao.java");
        // do-not-touch = containing type (a/Svc.java) + caller (c/Web.java), distinct + sorted.
        assertThat(packet.doNotTouchFiles().paths()).containsExactly("a/Svc.java", "c/Web.java");
    }

    // ===== AC-007 (FR-011) uncertainty scalars + honest codes==[] =====

    @Test
    void uncertaintyPinsExactScalarCountsAndHonestEmptyCodes() {
        // Per AC-007: exactly 3 non-EXACT neighbors = 1 INFERRED caller + 2 HEURISTIC callees. One HEURISTIC
        // callee is the declaring-class-fallback (unresolvedReceiverCount == 1); one HEURISTIC callee is
        // interface-declared (interfaceAmbiguityCount == 1).
        String callerInferred = "java.method:com.example.A#a()";
        String calleeFallback = "java.method:com.example.B#b()";
        String ifaceType = "java.interface:com.example.Repo";
        String calleeIface = "java.method:com.example.Repo#save()"; // interface-declared callee.

        GraphSnapshot snapshot = FixContextFixtures.builder()
                .add(SUBJECT, "java.method", "savePatient", "a/Svc.java")
                .add(callerInferred, "java.method", "a", "a/A.java")
                .add(calleeFallback, "java.method", "b", "b/B.java")
                .add(ifaceType, "java.interface", "Repo", "r/Repo.java")
                .add(calleeIface, "java.method", "save", "r/Repo.java")
                .declares(ifaceType, calleeIface)
                .calls(callerInferred, SUBJECT, Confidence.INFERRED, "single-implementor-interface", null)
                .calls(SUBJECT, calleeFallback, Confidence.HEURISTIC, "declaring-class-fallback", 2)
                .calls(SUBJECT, calleeIface, Confidence.HEURISTIC, "exact-member", null)
                .build();

        FixContextPacket packet = model.assemble(snapshot, SUBJECT);

        // Feature 167 PROMOTE (re-baselined): STRICT bands. inferredLinkCount = the 1 INFERRED caller ONLY
        // (the legacy !EXACT&&!MANUAL definition that yielded 3 is gone — HEURISTIC is no longer also inferred).
        assertThat(packet.uncertainty().inferredLinkCount()).isEqualTo(1);
        assertThat(packet.uncertainty().heuristicLinkCount()).isEqualTo(2);
        // exactly the declaring-class-fallback CALLEE (candidateCount=2).
        assertThat(packet.uncertainty().unpinnedCallCount()).isEqualTo(1);
        // exactly the interface-declared CALLEE (structural; the coverage-fold is removed — I-3).
        assertThat(packet.uncertainty().interfaceDispatchCount()).isEqualTo(1);
    }
}
