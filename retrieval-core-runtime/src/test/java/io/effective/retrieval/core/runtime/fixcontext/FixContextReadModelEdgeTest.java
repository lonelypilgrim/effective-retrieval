package io.effective.retrieval.core.runtime.fixcontext;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Neighbor;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 086 — edge/negative/boundary behaviors with EXACT assertions: same-confidence id tie-break, the two
 * honesty fields varying INDEPENDENTLY, file dedup/empties, interfaceCoverage true/false per neighbor, the
 * naming-only coverage entry, and the deterministic first-evidence read when an artifact has MULTIPLE evidence
 * elements. Synthetic fixtures only.
 */
class FixContextReadModelEdgeTest {

    private final FixContextReadModel model = new FixContextReadModel();
    private static final String SUBJECT = "java.method:com.example.Svc#m()";

    @Test
    void sameConfidenceCallersAreTieBrokenByTargetIdAscending() {
        String callerZ = "java.method:com.example.Z#z()";
        String callerA = "java.method:com.example.A#a()";
        GraphSnapshot snapshot = FixContextFixtures.builder()
                .add(SUBJECT, "java.method", "m", "a/Svc.java")
                .add(callerZ, "java.method", "z", "z/Z.java")
                .add(callerA, "java.method", "a", "a/A.java")
                // inserted Z-before-A, both EXACT → only the id tie-break decides order.
                .calls(callerZ, SUBJECT, Confidence.EXACT, "exact-member", null)
                .calls(callerA, SUBJECT, Confidence.EXACT, "exact-member", null)
                .build();

        FixContextPacket packet = model.assemble(snapshot, SUBJECT);

        assertThat(packet.callers().neighbors()).extracting(Neighbor::targetId)
                .containsExactly(callerA, callerZ);
    }

    @Test
    void candidateCountAndResolutionStrategyVaryIndependently() {
        // strategy present, candidateCount absent.
        String c1 = "java.method:com.example.B#b()";
        // candidateCount present, strategy absent → strategy "unknown", count preserved.
        String c2 = "java.method:com.example.C#c()";
        GraphSnapshot snapshot = FixContextFixtures.builder()
                .add(SUBJECT, "java.method", "m", "a/Svc.java")
                .add(c1, "java.method", "b", "b/B.java")
                .add(c2, "java.method", "c", "c/C.java")
                .calls(SUBJECT, c1, Confidence.INFERRED, "single-implementor-interface", null)
                .calls(SUBJECT, c2, Confidence.INFERRED, null, 7)
                .build();

        FixContextPacket packet = model.assemble(snapshot, SUBJECT);

        Neighbor n1 = neighbor(packet, c1);
        assertThat(n1.resolutionStrategy()).isEqualTo("single-implementor-interface");
        assertThat(n1.candidateCount()).isNull();
        Neighbor n2 = neighbor(packet, c2);
        assertThat(n2.resolutionStrategy()).isEqualTo("unknown");
        assertThat(n2.candidateCount()).isEqualTo(7);
    }

    @Test
    void interfaceDeclaredCalleeFlagsInterfaceCoverageWhileConcreteDoesNot() {
        String ifaceType = "java.interface:com.example.Repo";
        String ifaceCallee = "java.method:com.example.Repo#save()";
        String concreteType = "java.class:com.example.Dao";
        String concreteCallee = "java.method:com.example.Dao#persist()";
        GraphSnapshot snapshot = FixContextFixtures.builder()
                .add(SUBJECT, "java.method", "m", "a/Svc.java")
                .add(ifaceType, "java.interface", "Repo", "r/Repo.java")
                .add(ifaceCallee, "java.method", "save", "r/Repo.java")
                .add(concreteType, "java.class", "Dao", "d/Dao.java")
                .add(concreteCallee, "java.method", "persist", "d/Dao.java")
                .declares(ifaceType, ifaceCallee)
                .declares(concreteType, concreteCallee)
                .calls(SUBJECT, ifaceCallee, Confidence.INFERRED, "exact-member", null)
                .calls(SUBJECT, concreteCallee, Confidence.EXACT, "exact-member", null)
                .build();

        FixContextPacket packet = model.assemble(snapshot, SUBJECT);

        assertThat(neighbor(packet, ifaceCallee).interfaceCoverage()).isTrue();
        assertThat(neighbor(packet, concreteCallee).interfaceCoverage()).isFalse();
    }

    @Test
    void filesAreDedupedAcrossSubjectAndNeighborsAndCalleeWithoutDeclaringTypeStillContributes() {
        // subject + callee SHARE a/Svc.java; a second callee is in b/Dao.java with no declaring type.
        String calleeSameFile = "java.method:com.example.Svc#helper()";
        String calleeOtherFile = "java.method:com.example.Dao#persist()";
        GraphSnapshot snapshot = FixContextFixtures.builder()
                .add(SUBJECT, "java.method", "m", "a/Svc.java")
                .add(calleeSameFile, "java.method", "helper", "a/Svc.java")
                .add(calleeOtherFile, "java.method", "persist", "b/Dao.java")
                .calls(SUBJECT, calleeSameFile, Confidence.EXACT, "exact-member", null)
                .calls(SUBJECT, calleeOtherFile, Confidence.EXACT, "exact-member", null)
                .build();

        FixContextPacket packet = model.assemble(snapshot, SUBJECT);

        // a/Svc.java appears ONCE (deduped across subject + same-file callee), b/Dao.java once, sorted.
        assertThat(packet.likelyChangeFiles().paths()).containsExactly("a/Svc.java", "b/Dao.java");
        // No callers and no containing type → doNotTouchFiles is empty (honest, no fabrication).
        assertThat(packet.doNotTouchFiles().paths()).isEmpty();
        assertThat(packet.doNotTouchFiles().truncated()).isFalse();
    }

    @Test
    void namingOnlyCoverageEntryIsSurfacedThroughTheDelegatedView() {
        String test = "test.junit.method:com.example.SvcTest#m";
        GraphSnapshot snapshot = FixContextFixtures.builder()
                .add(SUBJECT, "java.method", "m", "a/Svc.java")
                .add(test, "test.junit.method", "m", "t/SvcTest.java")
                // a naming-only `tests` link (no call evidence) → HEURISTIC naming-only entry.
                .tests(test, SUBJECT, Confidence.HEURISTIC)
                .build();

        FixContextPacket packet = model.assemble(snapshot, SUBJECT);

        assertThat(packet.coverage().entries()).singleElement().satisfies(e -> {
            assertThat(e.targetId()).isEqualTo(test);
            assertThat(e.evidence()).isEqualTo(TestCoverageView.EVIDENCE_NAMING);
            assertThat(e.confidence()).isEqualTo("HEURISTIC");
        });
        assertThat(packet.coverageGap()).isFalse();
    }

    @Test
    void subjectSourceLocationIsReadFromTheDeterministicFirstEvidenceElement() {
        // The fixture artifact carries a single evidence element with line 10..20 / EXACT; pinning the read
        // proves the subject reflects evidence().get(0) (FR-003 / I1), not some other element or accessor.
        GraphSnapshot snapshot = FixContextFixtures.builder()
                .add(SUBJECT, "java.method", "m", "a/Svc.java", Confidence.INFERRED)
                .build();

        FixContextPacket packet = model.assemble(snapshot, SUBJECT);

        assertThat(packet.subject().sourcePath()).isEqualTo("a/Svc.java");
        assertThat(packet.subject().lineStart()).isEqualTo(10);
        assertThat(packet.subject().lineEnd()).isEqualTo(20);
        assertThat(packet.subject().confidence()).isEqualTo("INFERRED");
    }

    @Test
    void nonCallsLinksAreIgnoredWhenBuildingCallersAndCallees() {
        // a `declares` and a `tests` edge into/out of the subject must NOT become caller/callee neighbors.
        String type = "java.class:com.example.Svc";
        String test = "test.junit.method:com.example.SvcTest#m";
        GraphSnapshot snapshot = FixContextFixtures.builder()
                .add(SUBJECT, "java.method", "m", "a/Svc.java")
                .add(type, "java.class", "Svc", "a/Svc.java")
                .add(test, "test.junit.method", "m", "t/SvcTest.java")
                .declares(type, SUBJECT)
                .tests(test, SUBJECT, Confidence.HEURISTIC)
                .build();

        FixContextPacket packet = model.assemble(snapshot, SUBJECT);

        assertThat(packet.callers().neighbors()).isEmpty();
        assertThat(packet.callees().neighbors()).isEmpty();
        // the declares edge still resolves the containing type for the subject packet.
        assertThat(packet.subject().containingTypeId()).isEqualTo(type);
    }

    @Test
    void aJavaMethodWithNoNeighborhoodReturnsOkWithEmptyUntruncatedSectionsAndZeroUncertainty() {
        // A valid java.method subject with NO callers/callees/files/coverage is a first-class OK answer:
        // every list is empty + NOT truncated (no fabricated handles), uncertainty is all zero, gap=true.
        GraphSnapshot snapshot = FixContextFixtures.builder()
                .add(SUBJECT, "java.method", "m", "a/Svc.java")
                .build();

        FixContextPacket packet = model.assemble(snapshot, SUBJECT);

        assertThat(packet.status()).isEqualTo(FixContextPacket.STATUS_OK);
        assertThat(packet.callers().neighbors()).isEmpty();
        assertThat(packet.callers().truncated()).isFalse();
        assertThat(packet.callers().followupHandle()).isNull();
        assertThat(packet.callees().neighbors()).isEmpty();
        // likelyChangeFiles still carries the subject's own file; doNotTouch is empty (no callers/type).
        assertThat(packet.likelyChangeFiles().paths()).containsExactly("a/Svc.java");
        assertThat(packet.doNotTouchFiles().paths()).isEmpty();
        assertThat(packet.subject().containingTypeId()).isNull();
        assertThat(packet.uncertainty().inferredLinkCount()).isZero();
        assertThat(packet.uncertainty().heuristicLinkCount()).isZero();
        assertThat(packet.uncertainty().unpinnedCallCount()).isZero();
        assertThat(packet.uncertainty().interfaceDispatchCount()).isZero();
        assertThat(packet.coverageGap()).isTrue();
    }

    @Test
    void candidateCountIsCoercedFromAStringValuedLinkField() {
        // Defensive coercion: a candidateCount persisted as a String parses to the Integer (intField path).
        String callee = "java.method:com.example.B#b()";
        GraphSnapshot snapshot = FixContextFixtures.builder()
                .add(SUBJECT, "java.method", "m", "a/Svc.java")
                .add(callee, "java.method", "b", "b/B.java")
                .callsStringCandidateCount(SUBJECT, callee, Confidence.INFERRED,
                        "declaring-class-fallback", "9")
                .build();

        FixContextPacket packet = model.assemble(snapshot, SUBJECT);

        assertThat(neighbor(packet, callee).candidateCount()).isEqualTo(9);
    }

    @Test
    void callEvidenceCoverageRanksBeforeNamingOnlyInTheEmbeddedView() {
        // One test covers the subject by CALL evidence (via its sibling); a DIFFERENT test names it only.
        String callTest = "test.junit.method:com.example.CallTest#m";
        String callSibling = "java.method:com.example.CallTest#m";
        String namingTest = "test.junit.method:com.example.NameTest#m";
        GraphSnapshot snapshot = FixContextFixtures.builder()
                .add(SUBJECT, "java.method", "m", "a/Svc.java")
                .add(callTest, "test.junit.method", "m", "t/CallTest.java")
                .add(callSibling, "java.method", "m", "t/CallTest.java")
                .add(namingTest, "test.junit.method", "m", "t/NameTest.java")
                .sameMethodAs(callTest, callSibling)
                .calls(callSibling, SUBJECT, Confidence.EXACT, "exact-member", null)
                .tests(namingTest, SUBJECT, Confidence.HEURISTIC)
                .build();

        FixContextPacket packet = model.assemble(snapshot, SUBJECT);

        // call-evidence entry FIRST, naming-only SECOND (the delegated 118 ranking is preserved).
        assertThat(packet.coverage().entries()).hasSize(2);
        assertThat(packet.coverage().entries().get(0).targetId()).isEqualTo(callTest);
        assertThat(packet.coverage().entries().get(0).evidence())
                .isEqualTo(TestCoverageView.EVIDENCE_CALL);
        assertThat(packet.coverage().entries().get(1).targetId()).isEqualTo(namingTest);
        assertThat(packet.coverage().entries().get(1).evidence())
                .isEqualTo(TestCoverageView.EVIDENCE_NAMING);
        assertThat(packet.coverageGap()).isFalse();
    }

    @Test
    void manualConfidenceIsTreatedAsCertainNotInferred() {
        // MANUAL carries the same 1.0 weight as EXACT: it must rank WITH exact (rank 0, before INFERRED)
        // and must NOT inflate the inferred/uncertain count (latent honesty regression — Gate-2).
        String manualCaller = "java.method:com.example.M#m()";    // MANUAL
        String inferredCaller = "java.method:com.example.A#a()";  // INFERRED
        GraphSnapshot snapshot = FixContextFixtures.builder()
                .add(SUBJECT, "java.method", "m", "a/Svc.java")
                .add(manualCaller, "java.method", "m", "m/M.java")
                .add(inferredCaller, "java.method", "a", "a/A.java")
                .calls(manualCaller, SUBJECT, Confidence.MANUAL, "exact-member", null)
                .calls(inferredCaller, SUBJECT, Confidence.INFERRED, "single-implementor-interface", null)
                .build();

        FixContextPacket packet = model.assemble(snapshot, SUBJECT);

        // MANUAL (certain) ranks before INFERRED regardless of id (A < M would otherwise put A first).
        assertThat(packet.callers().neighbors()).extracting(Neighbor::targetId)
                .containsExactly(manualCaller, inferredCaller);
        assertThat(neighbor(packet, manualCaller).confidence()).isEqualTo("MANUAL");
        // Only the INFERRED caller is uncertain; MANUAL is excluded, neither is heuristic.
        assertThat(packet.uncertainty().inferredLinkCount()).isEqualTo(1);
        assertThat(packet.uncertainty().heuristicLinkCount()).isEqualTo(0);
    }

    private static Neighbor neighbor(FixContextPacket packet, String targetId) {
        return java.util.stream.Stream.concat(
                        packet.callers().neighbors().stream(), packet.callees().neighbors().stream())
                .filter(n -> n.targetId().equals(targetId))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no neighbor " + targetId));
    }
}
