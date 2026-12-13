package io.effective.retrieval.core.runtime.review;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 212 (RC1a, T014): a SYNTHETIC review-graph builder (no large corpus data). Each artifact carries a
 * concrete source path + 1-based line so evidence assertions are exact; {@code calls}/{@code tests}/
 * {@code declares} edges carry per-edge confidence. {@link #adversarial()} returns a graph identical in
 * content but with reversed insertion order so determinism assertions prove the SORT drives the output.
 */
final class ReviewFixtures {

    static final String GEN = "generation-review";

    private ReviewFixtures() {
    }

    static Artifact artifact(String id, String kind, String name, String path, int line, Confidence conf) {
        Evidence ev = new Evidence("test", path, line, line + 5, "snippet", "fixture", conf);
        return new Artifact(id, kind, "root", name, "com.example." + name, name, name, path + ":" + line,
                Map.of(), "test", GEN, List.of(ev));
    }

    static Builder builder() {
        return new Builder();
    }

    /**
     * The canonical code-reviewer fixture: a subject method with two callers, two callees (one EXACT, one
     * HEURISTIC), a covering test, a containing type with two declared members, and a reverse-impact chain.
     */
    static GraphSnapshot codeReviewerGraph() {
        return canonical(false);
    }

    /** Same content, adversarial (reversed) insertion order — determinism harness. */
    static GraphSnapshot adversarial() {
        return canonical(true);
    }

    // Stable artifact ids (kind-prefixed, as the snapshot store requires).
    static final String SUBJECT = "java.method:subject";
    static final String TYPE = "java.class:Subject";
    static final String MEMBER_A = "java.method:memberA";
    static final String MEMBER_B = "java.method:memberB";
    static final String CALLER_ONE = "java.method:callerOne";
    static final String CALLER_TWO = "java.method:callerTwo";
    static final String CALLEE_EXACT = "java.method:calleeExact";
    static final String CALLEE_HEUR = "java.method:calleeHeur";
    static final String TEST_COVER = "test.junit.method:coversSubject";
    static final String DEPENDENT = "java.method:dependent";

    // ---- additional fixture shapes for distinct-behavior tests (feature 212 RC1a coverage uplift) ----

    static final String SUBJECT_TWO = "java.method:subjectTwo";
    static final String CALLEE_OF_TWO = "java.method:calleeOfTwo";
    static final String CALLER_OF_TWO = "java.method:callerOfTwo";

    /**
     * Two independent subjects in one graph so a multi-target packet can be asserted. {@code subject} keeps the
     * canonical neighborhood; {@code subjectTwo} has exactly one caller and one callee so each target's body is
     * distinct. Both are resolvable by artifactId.
     */
    static GraphSnapshot multiTargetGraph() {
        return multiTarget(false);
    }

    /** Same two-subject content as {@link #multiTargetGraph()}, inserted in REVERSED order (determinism). */
    static GraphSnapshot multiTargetGraphReversed() {
        return multiTarget(true);
    }

    private static GraphSnapshot multiTarget(boolean reversed) {
        Builder b = builder();
        b.add(SUBJECT, "java.method", "subject", "Subject.java", 20, Confidence.EXACT);
        b.add(CALLER_ONE, "java.method", "callerOne", "CallerOne.java", 11, Confidence.EXACT);
        b.add(CALLEE_EXACT, "java.method", "calleeExact", "CalleeExact.java", 13, Confidence.EXACT);
        b.add(SUBJECT_TWO, "java.method", "subjectTwo", "SubjectTwo.java", 50, Confidence.EXACT);
        b.add(CALLER_OF_TWO, "java.method", "callerOfTwo", "CallerOfTwo.java", 7, Confidence.EXACT);
        b.add(CALLEE_OF_TWO, "java.method", "calleeOfTwo", "CalleeOfTwo.java", 8, Confidence.EXACT);

        b.calls(CALLER_ONE, SUBJECT, Confidence.EXACT);
        b.calls(SUBJECT, CALLEE_EXACT, Confidence.EXACT);
        b.calls(CALLER_OF_TWO, SUBJECT_TWO, Confidence.EXACT);
        b.calls(SUBJECT_TWO, CALLEE_OF_TWO, Confidence.EXACT);
        return reversed ? b.buildReversed() : b.build();
    }

    /**
     * A subject covered ONLY by a naming-only {@code tests} edge (NO call-evidence {@code calls} edge from the
     * test). The feature-207 read model surfaces {@code callEvidenceCount==0}, so the review coverage section
     * reports {@code coverageGap=true}.
     */
    static GraphSnapshot coverageGapGraph() {
        Builder b = builder();
        b.add(SUBJECT, "java.method", "subject", "Subject.java", 20, Confidence.EXACT);
        b.add(TEST_COVER, "test.junit.method", "coversSubject", "SubjectTest.java", 9, Confidence.EXACT);
        b.tests(TEST_COVER, SUBJECT, Confidence.EXACT);
        return b.build();
    }

    /** A subject with ONLY callers (no outgoing {@code calls}) — exercises the callees-empty branch. */
    static GraphSnapshot callersOnlyGraph() {
        Builder b = builder();
        b.add(SUBJECT, "java.method", "subject", "Subject.java", 20, Confidence.EXACT);
        b.add(CALLER_ONE, "java.method", "callerOne", "CallerOne.java", 11, Confidence.EXACT);
        b.add(CALLER_TWO, "java.method", "callerTwo", "CallerTwo.java", 12, Confidence.EXACT);
        b.calls(CALLER_ONE, SUBJECT, Confidence.EXACT);
        b.calls(CALLER_TWO, SUBJECT, Confidence.EXACT);
        return b.build();
    }

    /** A subject with ONLY callees (no incoming {@code calls}) — exercises the callers-empty branch. */
    static GraphSnapshot calleesOnlyGraph() {
        Builder b = builder();
        b.add(SUBJECT, "java.method", "subject", "Subject.java", 20, Confidence.EXACT);
        b.add(CALLEE_EXACT, "java.method", "calleeExact", "CalleeExact.java", 13, Confidence.EXACT);
        b.add(CALLEE_HEUR, "java.method", "calleeHeur", "CalleeHeur.java", 14, Confidence.EXACT);
        b.calls(SUBJECT, CALLEE_EXACT, Confidence.EXACT);
        b.calls(SUBJECT, CALLEE_HEUR, Confidence.HEURISTIC);
        return b.build();
    }

    /**
     * A subject reachable through a 2-hop reverse-impact chain: {@code far → near → subject}. With hops=2 the
     * impact section includes {@code near} at hop 1 and {@code far} at hop 2.
     */
    static GraphSnapshot twoHopImpactGraph() {
        Builder b = builder();
        b.add(SUBJECT, "java.method", "subject", "Subject.java", 20, Confidence.EXACT);
        b.add("java.method:near", "java.method", "near", "Near.java", 4, Confidence.EXACT);
        b.add("java.method:far", "java.method", "far", "Far.java", 6, Confidence.EXACT);
        b.calls("java.method:near", SUBJECT, Confidence.EXACT);
        b.calls("java.method:far", "java.method:near", Confidence.EXACT);
        return b.build();
    }

    // ---- test-reviewer (RC1b / feature 213) fixture shapes ----

    static final String TR_SUBJECT = "java.method:trSubject";
    static final String TR_COVERED_ONE = "java.method:trCoveredOne";
    static final String TR_COVERED_TWO = "java.method:trCoveredTwo";
    static final String TR_UNCOVERED = "java.method:trUncovered";
    static final String TR_NAMING_ONLY = "java.method:trNamingOnly";
    static final String TR_TEST_ONE = "test.junit.method:coversCoveredOne";
    static final String TR_TEST_TWO = "test.junit.method:coversCoveredTwo";
    static final String TR_TEST_NAMING = "test.junit.method:namesNamingOnly";
    static final String TR_SUBJECT_TEST = "test.junit.method:coversTrSubject";

    /**
     * The canonical test-reviewer fixture. {@code trSubject} is covered by a call-evidence test
     * ({@code coversTrSubject}) and calls four callees:
     * <ul>
     *   <li>{@code trCoveredOne} — has a call-evidence covering test → COVERED (excluded)</li>
     *   <li>{@code trCoveredTwo} — has a call-evidence covering test → COVERED (excluded)</li>
     *   <li>{@code trUncovered} — has NO covering test → UNCOVERED (retained)</li>
     *   <li>{@code trNamingOnly} — covered ONLY by a naming-only {@code tests} edge (no call evidence)
     *       → UNCOVERED per FR-007 (retained)</li>
     * </ul>
     * So {@code uncoveredCallees} == exactly [{@code trNamingOnly}, {@code trUncovered}] (sorted by id).
     */
    static GraphSnapshot testReviewerGraph() {
        return testReviewer(false);
    }

    /** Same content as {@link #testReviewerGraph()}, inserted in REVERSED order (determinism harness). */
    static GraphSnapshot testReviewerGraphReversed() {
        return testReviewer(true);
    }

    private static GraphSnapshot testReviewer(boolean reversed) {
        Builder b = builder();
        b.add(TR_SUBJECT, "java.method", "trSubject", "TrSubject.java", 20, Confidence.EXACT);
        b.add(TR_COVERED_ONE, "java.method", "trCoveredOne", "TrCoveredOne.java", 13, Confidence.EXACT);
        b.add(TR_COVERED_TWO, "java.method", "trCoveredTwo", "TrCoveredTwo.java", 14, Confidence.EXACT);
        b.add(TR_UNCOVERED, "java.method", "trUncovered", "TrUncovered.java", 15, Confidence.HEURISTIC);
        b.add(TR_NAMING_ONLY, "java.method", "trNamingOnly", "TrNamingOnly.java", 16, Confidence.EXACT);
        b.add(TR_TEST_ONE, "test.junit.method", "coversCoveredOne", "TrCoveredOneTest.java", 7,
                Confidence.EXACT);
        b.add(TR_TEST_TWO, "test.junit.method", "coversCoveredTwo", "TrCoveredTwoTest.java", 8,
                Confidence.EXACT);
        b.add(TR_TEST_NAMING, "test.junit.method", "namesNamingOnly", "TrNamingOnlyTest.java", 9,
                Confidence.EXACT);
        b.add(TR_SUBJECT_TEST, "test.junit.method", "coversTrSubject", "TrSubjectTest.java", 6,
                Confidence.EXACT);

        // subject's outgoing calls (the four callees, plus its own covering test calls in).
        b.calls(TR_SUBJECT, TR_COVERED_ONE, Confidence.EXACT);
        b.calls(TR_SUBJECT, TR_COVERED_TWO, Confidence.HEURISTIC);
        b.calls(TR_SUBJECT, TR_UNCOVERED, Confidence.EXACT);
        b.calls(TR_SUBJECT, TR_NAMING_ONLY, Confidence.EXACT);
        // subject's covering test (call-evidence) so the coverage section reports it.
        b.calls(TR_SUBJECT_TEST, TR_SUBJECT, Confidence.EXACT);
        // covered callees: a test calls each (call-evidence covering test → callEvidenceCount > 0).
        b.calls(TR_TEST_ONE, TR_COVERED_ONE, Confidence.EXACT);
        b.calls(TR_TEST_TWO, TR_COVERED_TWO, Confidence.EXACT);
        // naming-only callee: ONLY a tests edge, NO call edge → callEvidenceCount == 0 → uncovered (FR-007).
        b.tests(TR_TEST_NAMING, TR_NAMING_ONLY, Confidence.HEURISTIC);
        return reversed ? b.buildReversed() : b.build();
    }

    // ---- test-reviewer: production class with member-union covering tests (AC1) ----

    static final String TR_CLASS = "java.class:TrClass";
    static final String TR_MEMBER_ONE = "java.method:trMemberOne";
    static final String TR_MEMBER_TWO = "java.method:trMemberTwo";
    static final String TR_MEMBER_ONE_TEST = "test.junit.method:coversMemberOne";
    static final String TR_MEMBER_TWO_TEST = "test.junit.method:coversMemberTwo";

    /**
     * A production class whose two declared members each have a distinct call-evidence covering test, so the
     * member-union covering-test set (feature-207 semantics, direction {@code covered_by}) is exactly the two
     * tests. The class declares no outgoing {@code calls}, so {@code uncoveredCallees} is empty.
     */
    static GraphSnapshot testReviewerClassGraph() {
        Builder b = builder();
        b.add(TR_CLASS, "java.class", "TrClass", "TrClass.java", 1, Confidence.EXACT);
        b.add(TR_MEMBER_ONE, "java.method", "trMemberOne", "TrClass.java", 10, Confidence.EXACT);
        b.add(TR_MEMBER_TWO, "java.method", "trMemberTwo", "TrClass.java", 20, Confidence.EXACT);
        b.add(TR_MEMBER_ONE_TEST, "test.junit.method", "coversMemberOne", "TrClassTest.java", 5,
                Confidence.EXACT);
        b.add(TR_MEMBER_TWO_TEST, "test.junit.method", "coversMemberTwo", "TrClassTest.java", 12,
                Confidence.EXACT);
        b.declares(TR_CLASS, TR_MEMBER_ONE);
        b.declares(TR_CLASS, TR_MEMBER_TWO);
        b.calls(TR_MEMBER_ONE_TEST, TR_MEMBER_ONE, Confidence.EXACT);
        b.calls(TR_MEMBER_TWO_TEST, TR_MEMBER_TWO, Confidence.EXACT);
        return b.build();
    }

    // ---- test-reviewer: a subject with BOTH multiple covering tests AND multiple uncovered callees, so a
    // small per-section cap truncates BOTH lists simultaneously (locks the shared-truncation-triple semantics).
    static final String DUAL_SUBJECT = "java.method:dualSubject";
    static final String DUAL_TEST_ONE = "test.junit.method:dualCoversOne";
    static final String DUAL_TEST_TWO = "test.junit.method:dualCoversTwo";
    static final String DUAL_UNCOVERED_A = "java.method:dualUncoveredA";
    static final String DUAL_UNCOVERED_B = "java.method:dualUncoveredB";

    static GraphSnapshot testReviewerDualGraph() {
        Builder b = builder();
        b.add(DUAL_SUBJECT, "java.method", "dualSubject", "DualSubject.java", 20, Confidence.EXACT);
        b.add(DUAL_TEST_ONE, "test.junit.method", "dualCoversOne", "DualTest.java", 5, Confidence.EXACT);
        b.add(DUAL_TEST_TWO, "test.junit.method", "dualCoversTwo", "DualTest.java", 12, Confidence.EXACT);
        b.add(DUAL_UNCOVERED_A, "java.method", "dualUncoveredA", "DualUncoveredA.java", 7, Confidence.EXACT);
        b.add(DUAL_UNCOVERED_B, "java.method", "dualUncoveredB", "DualUncoveredB.java", 8, Confidence.EXACT);
        // two call-evidence covering tests for the subject (member-union covered_by = 2 entries).
        b.calls(DUAL_TEST_ONE, DUAL_SUBJECT, Confidence.EXACT);
        b.calls(DUAL_TEST_TWO, DUAL_SUBJECT, Confidence.EXACT);
        // two uncovered callees (no covering tests at all).
        b.calls(DUAL_SUBJECT, DUAL_UNCOVERED_A, Confidence.EXACT);
        b.calls(DUAL_SUBJECT, DUAL_UNCOVERED_B, Confidence.EXACT);
        return b.build();
    }

    // ---- architecture-reviewer (RC2a / feature 214) fixture shapes ----
    // Module graph: modA<->modB cyclic; modC depends on modA only (NOT cyclic). Class targets carry the
    // module label so Artifact.module() matches the module node's modulePath.
    static final String MOD_A = "build.maven.module:g:modA";
    static final String MOD_B = "build.maven.module:g:modB";
    static final String MOD_C = "build.maven.module:g:modC";
    static final String CLASS_IN_A = "java.class:a.InA";
    static final String CLASS_IN_C = "java.class:c.InC";
    static final String CLASS_NO_MODULE = "java.class:x.NoModule";

    /**
     * modA Ce=1(→modB) Ca=2(modB,modC) → I=0.333, cyclic (A→B→A); modB Ce=1 Ca=1 → I=0.5, cyclic;
     * modC Ce=1(→modA) Ca=0 → I=1.0, NOT cyclic. CLASS_IN_A is hub-eligible (has links); CLASS_NO_MODULE
     * has module "root" and no module node → instability null.
     */
    static GraphSnapshot architectureGraph() {
        return architecture(false);
    }

    static GraphSnapshot architectureGraphReversed() {
        return architecture(true);
    }

    private static GraphSnapshot architecture(boolean reversed) {
        Builder b = builder();
        b.addModuleNode(MOD_A, "modA");
        b.addModuleNode(MOD_B, "modB");
        b.addModuleNode(MOD_C, "modC");
        b.addInModule(CLASS_IN_A, "java.class", "InA", "a/InA.java", 5, "modA");
        b.addInModule(CLASS_IN_C, "java.class", "InC", "c/InC.java", 6, "modC");
        b.add(CLASS_NO_MODULE, "java.class", "NoModule", "x/NoModule.java", 7, Confidence.EXACT); // module=root
        b.declaresDependency(MOD_A, MOD_B);
        b.declaresDependency(MOD_B, MOD_A);
        b.declaresDependency(MOD_C, MOD_A);
        // give CLASS_IN_A a couple of links so its degree is positive (hub-eligible in a small graph).
        b.calls(CLASS_IN_A, CLASS_IN_C, Confidence.EXACT);
        b.calls(CLASS_IN_C, CLASS_IN_A, Confidence.EXACT);
        return reversed ? b.buildReversed() : b.build();
    }

    static GraphSnapshot canonical(boolean reversed) {
        Builder b = builder();
        b.add(SUBJECT, "java.method", "subject", "Subject.java", 20, Confidence.EXACT);
        b.add(TYPE, "java.class", "Subject", "Subject.java", 1, Confidence.EXACT);
        b.add(MEMBER_A, "java.method", "memberA", "Subject.java", 30, Confidence.EXACT);
        b.add(MEMBER_B, "java.method", "memberB", "Subject.java", 40, Confidence.EXACT);
        b.add(CALLER_ONE, "java.method", "callerOne", "CallerOne.java", 11, Confidence.EXACT);
        b.add(CALLER_TWO, "java.method", "callerTwo", "CallerTwo.java", 12, Confidence.EXACT);
        b.add(CALLEE_EXACT, "java.method", "calleeExact", "CalleeExact.java", 13, Confidence.EXACT);
        b.add(CALLEE_HEUR, "java.method", "calleeHeur", "CalleeHeur.java", 14, Confidence.EXACT);
        b.add(TEST_COVER, "test.junit.method", "coversSubject", "SubjectTest.java", 9, Confidence.EXACT);
        b.add(DEPENDENT, "java.method", "dependent", "Dependent.java", 5, Confidence.EXACT);

        b.declares(TYPE, MEMBER_A);
        b.declares(TYPE, MEMBER_B);
        b.calls(CALLER_ONE, SUBJECT, Confidence.EXACT);
        b.calls(CALLER_TWO, SUBJECT, Confidence.EXACT);
        b.calls(SUBJECT, CALLEE_EXACT, Confidence.EXACT);
        b.calls(SUBJECT, CALLEE_HEUR, Confidence.HEURISTIC);
        b.tests(TEST_COVER, SUBJECT, Confidence.EXACT);
        // call-evidence coverage: the test directly calls the subject (feature-207 covered_by semantics).
        b.calls(TEST_COVER, SUBJECT, Confidence.EXACT);
        // reverse-impact: dependent → subject (so subject's reverse-impact includes dependent).
        b.calls(DEPENDENT, SUBJECT, Confidence.EXACT);

        return reversed ? b.buildReversed() : b.build();
    }

    static final class Builder {
        private final List<Artifact> artifacts = new ArrayList<>();
        private final List<Link> links = new ArrayList<>();

        Builder add(String id, String kind, String name, String path, int line, Confidence conf) {
            artifacts.add(artifact(id, kind, name, path, line, conf));
            return this;
        }

        /** A `build.maven.module` node whose {@code module()} == its modulePath (the join key). */
        Builder addModuleNode(String id, String modulePath) {
            Evidence ev = new Evidence("test", "pom.xml", 1, 1, "snippet", "fixture", Confidence.EXACT);
            artifacts.add(new Artifact(id, "build.maven.module", modulePath, modulePath, modulePath, modulePath,
                    modulePath, "pom.xml:1", Map.of(), "test", GEN, List.of(ev)));
            return this;
        }

        /** A class/method artifact carrying a specific Maven {@code module} label. */
        Builder addInModule(String id, String kind, String name, String path, int line, String module) {
            Evidence ev = new Evidence("test", path, line, line + 5, "snippet", "fixture", Confidence.EXACT);
            artifacts.add(new Artifact(id, kind, module, name, "com.example." + name, name, name,
                    path + ":" + line, Map.of(), "test", GEN, List.of(ev)));
            return this;
        }

        Builder declaresDependency(String fromModuleId, String toModuleId) {
            links.add(link(fromModuleId, toModuleId, "declares_dependency", Confidence.EXACT, Map.of()));
            return this;
        }

        Builder calls(String src, String tgt, Confidence conf) {
            Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("resolutionStrategy", "exact-member");
            links.add(link(src, tgt, "calls", conf, fields));
            return this;
        }

        Builder tests(String src, String tgt, Confidence conf) {
            links.add(link(src, tgt, "tests", conf, Map.of()));
            return this;
        }

        Builder declares(String typeId, String memberId) {
            links.add(link(typeId, memberId, "declares", Confidence.EXACT, Map.of()));
            return this;
        }

        private static Link link(String src, String tgt, String type, Confidence conf,
                                 Map<String, Object> fields) {
            Evidence ev = new Evidence("test", "Link.java", 7, 7, "snippet", "fixture", conf);
            return new Link(type + ":" + src + "->" + tgt, src, tgt, type, conf, "fixture-link", fields,
                    "test", GEN, List.of(ev));
        }

        GraphSnapshot build() {
            return new GraphSnapshotStore().build(GEN, GEN, artifacts, links);
        }

        GraphSnapshot buildReversed() {
            List<Artifact> ra = new ArrayList<>(artifacts);
            java.util.Collections.reverse(ra);
            List<Link> rl = new ArrayList<>(links);
            java.util.Collections.reverse(rl);
            return new GraphSnapshotStore().build(GEN, GEN, ra, rl);
        }

        GraphSnapshot empty() {
            return new GraphSnapshotStore().build(GEN, GEN, List.of(), List.of());
        }
    }
}
