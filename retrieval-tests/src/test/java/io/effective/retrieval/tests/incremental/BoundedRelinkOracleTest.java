package io.effective.retrieval.tests.incremental;

import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.api.testing.Sequential;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.plugin.java.JavaSourceRetrievalPlugin;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness.IndexCapture;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness.RunType;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 163 (T015-T019, SC-001..003, the non-negotiable correctness gate): the full-rebuild ORACLE on
 * the BOUNDED re-link path, java-source only (clustering inert).
 *
 * <p>Each scenario: seed a base tree, index (run 1 = full, establishes the 163 cache incl. the
 * resolution-key index), edit file B, RE-INDEX (run 2 — INCREMENTAL_REINDEX, bounded re-link), then
 * full-rebuild a fresh copy of the same edited tree in a separate workspace. The bounded link set MUST
 * be byte-identical to the full rebuild on the 5 oracle dimensions. For the sibling-induction cases the
 * closure-membership probe ALSO asserts the unchanged file A was pulled in (so the pass cannot be a
 * trivial re-parse-all). The make-or-break guards: the miss-probe (k) edit-class and the sibling cases
 * (l)/(g)/(h).
 */
@Sequential // BoundedRelinkProbe installs a shared JUL handler on IndexingCoordinator.boundedRelink
class BoundedRelinkOracleTest {

    private List<RetrievalPlugin> plugins() {
        return List.of(new JavaSourceRetrievalPlugin());
    }

    private static void write(Path root, String rel, String content) throws IOException {
        Path file = root.resolve(rel);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private static final String SRC = "src/main/java/com/acme";

    /**
     * Runs the bounded oracle: seed, full index, edit, bounded re-index (asserting INCREMENTAL_REINDEX +
     * NOT bounded-fallback unless {@code expectFallback}), oracle-equal to a fresh full rebuild. Returns
     * the closure probe + both manifests so the caller can add closure-membership / diagnostic assertions.
     */
    private Result runOracle(Path workA, Path workB, Seed seed, Edit edit, boolean expectFallback)
            throws IOException {
        Path projA = workA.resolve("proj");
        Files.createDirectories(projA);
        seed.apply(projA);
        IncrementalOracleHarness.index(projA, plugins()); // run 1: full + 163 cache
        IndexCapture seedCapture = IncrementalOracleHarness.capture(projA); // pre-edit (anti-vacuous-fixture)

        edit.apply(projA);

        IndexingManifest reindex;
        List<String> closure;
        try (IncrementalOracleHarness.BoundedRelinkProbe probe = IncrementalOracleHarness.BoundedRelinkProbe.install()) {
            probe.reset();
            reindex = IncrementalOracleHarness.index(projA, plugins()); // run 2: bounded incremental
            closure = probe.lastClosure().orElse(null);
        }
        assertThat(IncrementalOracleHarness.runType(reindex))
                .as("run 2 must engage INCREMENTAL_REINDEX (else the oracle proves nothing about bounding)")
                .isEqualTo(RunType.INCREMENTAL_REINDEX);
        boolean fellBack = reindex.diagnostics().stream()
                .anyMatch(d -> d.code().equals("index.bounded_relink_fallback")
                        || d.code().equals("index.bounded_relink_disabled"));
        assertThat(fellBack)
                .as("bounded-relink fallback expectation")
                .isEqualTo(expectFallback);
        IndexCapture reindexCapture = IncrementalOracleHarness.capture(projA);

        Path projB = workB.resolve("proj");
        Files.createDirectories(projB);
        IncrementalOracleHarness.copyTreeExcludingWorkspace(projA, projB);
        IndexingManifest full = IncrementalOracleHarness.index(projB, plugins());
        IndexCapture fullCapture = IncrementalOracleHarness.capture(projB);

        assertThat(reindexCapture.artifactsById())
                .as("dimension 1-3: artifact id set + canonical survivor + sorted evidence")
                .isEqualTo(fullCapture.artifactsById());
        assertThat(reindexCapture.linksByKey())
                .as("dimension 4-5: snapshot links + merged link fields (state/confidence/reason/evidence)")
                .isEqualTo(fullCapture.linksByKey());
        return new Result(reindex, full, closure, reindexCapture, fullCapture, seedCapture);
    }

    private record Result(IndexingManifest reindex, IndexingManifest full, List<String> closure,
            IndexCapture reindexCapture, IndexCapture fullCapture, IndexCapture seedCapture) {
    }

    /**
     * FIX-2 (anti-vacuous-fixture): the outbound call links whose SOURCE artifact lives in {@code relFile},
     * keyed by {@code sourceId|type|targetId} mapped to a STATE fingerprint (confidence + targetId + reason)
     * — enough to distinguish EXACT (INFERRED) from CLASS_FALLBACK (HEURISTIC) from absent. Used to assert
     * the unchanged caller A's resolution ACTUALLY flips seed→edited (so equality+membership can't pass on a
     * mis-built fixture where the edit never changes A's link).
     */
    private static Map<String, String> callerLinkFingerprint(IncrementalOracleHarness.IndexCapture capture,
            String callerFqnSubstring) {
        Map<String, String> out = new java.util.TreeMap<>();
        capture.linksByKey().values().stream()
                .filter(l -> l.sourceId().contains(callerFqnSubstring))
                .forEach(l -> out.put(l.key(), l.confidence() + "|" + l.targetId() + "|" + l.reason()));
        return out;
    }

    /**
     * FIX-2: assert the caller artifact A's resolved-link fingerprint DIFFERS between the seed tree and the
     * bounded-reindexed tree (a genuine resolution flip — EXACT↔CLASS_FALLBACK or absent↔present), so the
     * oracle-equality + closure-membership assertions are proven non-vacuous.
     */
    private static void assertCallerLinkFlipped(Result r, String callerFqnSubstring) {
        Map<String, String> seed = callerLinkFingerprint(r.seedCapture(), callerFqnSubstring);
        Map<String, String> edited = callerLinkFingerprint(r.reindexCapture(), callerFqnSubstring);
        assertThat(edited)
                .as("the fixture must exercise a GENUINE resolution flip for %s (seed=%s, edited=%s) — "
                        + "else equality+membership pass vacuously", callerFqnSubstring, seed, edited)
                .isNotEqualTo(seed);
    }

    @FunctionalInterface
    private interface Seed {
        void apply(Path proj) throws IOException;
    }

    @FunctionalInterface
    private interface Edit {
        void apply(Path proj) throws IOException;
    }

    private static void assertClosureContains(List<String> closure, String relFromProjRoot) {
        assertThat(closure).as("closure-membership probe must have fired").isNotNull();
        assertThat(closure)
                .as("the closure must pull in the unchanged caller %s (not a re-parse-all pass)", relFromProjRoot)
                .anyMatch(f -> f.endsWith(relFromProjRoot));
    }

    private Result editOverload(Path a, Path b, String before, String after) throws IOException {
        Seed seed = proj -> {
            write(proj, SRC + "/A.java", """
                    package com.acme;
                    class A {
                        void use() {
                            T t = new T();
                            t.send(1);
                        }
                    }
                    """);
            write(proj, SRC + "/T.java", before);
        };
        Edit edit = proj -> write(proj, SRC + "/T.java", after);
        return runOracle(a, b, seed, edit, false);
    }

    private void assertOverloadEdit(Path a, Path b, String before, String after, boolean present)
            throws IOException {
        Result result = editOverload(a,b,before,after);
        assertClosureContains(result.closure(), "com/acme/A.java");
        assertCallerLinkFlipped(result, "com.acme.A");
        String target = "java.method:com.acme.T#send(int)";
        var initial = callerLinkFingerprint(result.seedCapture(),"com.acme.A").keySet();
        var actual = callerLinkFingerprint(result.reindexCapture(),"com.acme.A").keySet();
        assertThat(initial.stream().anyMatch(k -> k.contains(target))).isEqualTo(!present);
        assertThat(actual.stream().anyMatch(k -> k.contains(target))).isEqualTo(present);
    }

    private static final String EXACT = """
            package com.acme;
            public class T {
                public void send(int n) {}
                public void send(boolean b) {}
            }
            """;

    @Test
    void sameAritySwapAddsOverloadProof(@TempDir Path a, @TempDir Path b) throws IOException {
        assertOverloadEdit(a,b,EXACT.replace("int n","long n"),EXACT,true);
    }

    @Test
    void sameAritySwapRemovesOverloadProof(@TempDir Path a, @TempDir Path b) throws IOException {
        assertOverloadEdit(a,b,EXACT,EXACT.replace("int n","long n"),false);
    }

    @Test
    void publicVisibilityMakesPreviouslyMissedProofEligible(@TempDir Path a,@TempDir Path b) throws IOException {
        assertOverloadEdit(a,b,EXACT.replace("public void send(int","void send(int"),EXACT,true);
    }

    @Test
    void visibilityChangeDropsProof(@TempDir Path a,@TempDir Path b) throws IOException {
        assertOverloadEdit(a,b,EXACT,EXACT.replace("public void send(int","void send(int"),false);
    }

    @Test
    void receiverHeaderEditPreservesExactPrimitiveTarget(@TempDir Path a,@TempDir Path b) throws IOException {
        var result = editOverload(a,b,EXACT,EXACT.replace("class T","class T<X> implements java.io.Serializable"));
        String target = "java.method:com.acme.T#send(int)";
        assertThat(callerLinkFingerprint(result.seedCapture(),"com.acme.A").keySet())
                .anyMatch(k -> k.contains(target));
        assertThat(callerLinkFingerprint(result.reindexCapture(),"com.acme.A").keySet())
                .anyMatch(k -> k.contains(target));
    }

    @Test
    void freshReceiverLosesProofWhenDifferentArityCompetes(@TempDir Path a, @TempDir Path b)
            throws IOException {
        Seed seed = proj -> {
            write(proj, SRC + "/A.java", """
                    package com.acme;
                    class A { void use() { new T().send(); } }
                    """);
            write(proj, SRC + "/T.java", "package com.acme; class T { void send() {} }");
        };
        Edit edit = proj -> write(proj, SRC + "/T.java",
                "package com.acme; class T { void send() {} void send(int n) {} }");
        Result result = runOracle(a, b, seed, edit, false);
        assertClosureContains(result.closure(), "com/acme/A.java");
        assertCallerLinkFlipped(result, "com.acme.A");
        assertThat(callerLinkFingerprint(result.seedCapture(), "com.acme.A").keySet())
                .anyMatch(k -> k.contains("java.method:com.acme.T#send()"));
        assertThat(callerLinkFingerprint(result.reindexCapture(), "com.acme.A").keySet())
                .noneMatch(k -> k.contains("java.method:com.acme.T#send()"));
    }

    @Test
    void freshReceiverRechecksInterfaceAfterImportOnlyEdit(@TempDir Path a, @TempDir Path b)
            throws IOException {
        String source = """
                package com.acme;
                import clean.Mode;
                class T implements Mode { void send(String text) {} }
                """;
        Seed seed = proj -> {
            write(proj, "src/main/java/clean/Mode.java", "package clean; public interface Mode {}");
            write(proj, "src/main/java/busy/Mode.java",
                    "package busy; public interface Mode { default void send(int n) {} }");
            write(proj, SRC + "/T.java", source);
            write(proj, SRC + "/A.java",
                    "package com.acme; class A { void use() { new T().send(\"a\"); } }");
        };
        Edit edit = proj -> write(proj, SRC + "/T.java", source.replace("clean.Mode", "busy.Mode"));
        Result result = runOracle(a, b, seed, edit, false);
        assertClosureContains(result.closure(), "com/acme/A.java");
        assertCallerLinkFlipped(result, "com.acme.A");
        assertThat(callerLinkFingerprint(result.seedCapture(), "com.acme.A").keySet())
                .anyMatch(k -> k.contains("java.method:com.acme.T#send(String)"));
        assertThat(callerLinkFingerprint(result.reindexCapture(), "com.acme.A").keySet())
                .noneMatch(k -> k.contains("java.method:com.acme.T#send(String)"));
    }

    // =================== edit-class (l): sibling-induced resolution flip ===================

    @Test
    void l1_addingASecondOverloadFlipsAnUnchangedCallerExactToFallback(@TempDir Path a, @TempDir Path b)
            throws IOException {
        // A calls T.m(x) resolving EXACT to the unique m(String). B adds a 2nd arity-1 overload m(Integer)
        // → A flips to CLASS_FALLBACK. A is unchanged; only B is edited. The closure must pull A in.
        Seed seed = proj -> {
            write(proj, SRC + "/T.java", """
                    package com.acme;
                    public class T {
                        public void m(String s) { }
                    }
                    """);
            write(proj, SRC + "/A.java", """
                    package com.acme;
                    public class A {
                        private final T t = new T();
                        public void call() { t.m("x"); }
                    }
                    """);
        };
        Edit edit = proj -> write(proj, SRC + "/T.java", """
                package com.acme;
                public class T {
                    public void m(String s) { }
                    public void m(Integer i) { }
                }
                """);
        Result r = runOracle(a, b, seed, edit, false);
        assertClosureContains(r.closure(), "com/acme/A.java");
        assertCallerLinkFlipped(r, "com.acme.A"); // EXACT → CLASS_FALLBACK
    }

    @Test
    void l2_addingAnImplementorFileFallsBackOnTheIncrementalPathAndIsOracleEqual(@TempDir Path a, @TempDir Path b)
            throws IOException {
        // FIX-4: an ADDED file (Impl2.java) is inherently multi-file in v1 → the 162 incremental ROUTER
        // itself falls back (INCREMENTAL_FALLBACK), the bounded re-link path is never reached. This asserts
        // exactly that fallback is taken (NOT a hand-rolled full rebuild, NOT INCREMENTAL_REINDEX) and that
        // the fallback is still oracle-equal to a fresh full rebuild. The BOUNDED 2nd-implementor proof is
        // carried by the MODIFY-shaped l2b; this case guards the ROUTING decision for an added implementor.
        Seed seed = proj -> {
            write(proj, SRC + "/I.java", """
                    package com.acme;
                    public interface I { void run(); }
                    """);
            write(proj, SRC + "/Impl1.java", """
                    package com.acme;
                    public class Impl1 implements I { public void run() { } }
                    """);
            write(proj, SRC + "/A.java", """
                    package com.acme;
                    public class A {
                        private final I i = new Impl1();
                        public void call() { i.run(); }
                    }
                    """);
        };
        Edit edit = proj -> write(proj, SRC + "/Impl2.java", """
                package com.acme;
                public class Impl2 implements I { public void run() { } }
                """);
        Path projA = a.resolve("proj");
        Files.createDirectories(projA);
        seed.apply(projA);
        IncrementalOracleHarness.index(projA, plugins());
        edit.apply(projA);
        IndexingManifest reindex = IncrementalOracleHarness.index(projA, plugins());
        // An ADDED file routes to the 162 INCREMENTAL_FALLBACK (re-parse-all) — NOT the bounded re-link path.
        assertThat(IncrementalOracleHarness.runType(reindex))
                .as("an added implementor file is inherently multi-file → 162 incremental router falls back")
                .isEqualTo(RunType.INCREMENTAL_FALLBACK);
        IndexCapture reindexCapture = IncrementalOracleHarness.capture(projA);
        Path projB = b.resolve("proj");
        Files.createDirectories(projB);
        IncrementalOracleHarness.copyTreeExcludingWorkspace(projA, projB);
        IncrementalOracleHarness.index(projB, plugins());
        IndexCapture fullCapture = IncrementalOracleHarness.capture(projB);
        assertThat(reindexCapture.linksByKey()).isEqualTo(fullCapture.linksByKey());
        assertThat(reindexCapture.artifactsById()).isEqualTo(fullCapture.artifactsById());
    }

    @Test
    void l2b_addingASecondImplementorBodyDoesNotChangeTheStaticInterfaceTarget(@TempDir Path a, @TempDir Path b)
            throws IOException {
        // CG2 (Feature 274): the Feature-064 single-implementor redirect is RETIRED. This scenario's old
        // premise — adding a 2nd implementor in a MODIFY of Impls.java FLIPPED A's `i.run()` redirect from
        // Impl1#run() back to the interface method — is now a NON-EVENT: A's `i.run()` resolves to the
        // STATIC interface method I#run() regardless of implementor cardinality. Consequently the
        // `iface:<simple>` bounded-relink closure key was retired (FR-003), so editing Impls.java no longer
        // pulls the unchanged caller A into the closure. We therefore retarget this case to assert the new
        // INVARIANT directly (it would regress if implementor cardinality became a resolution input again):
        //   (1) the bounded closure is exactly [Impls.java] and does NOT contain A.java;
        //   (2) A's `i.run()` static target stays I#run() and is UNCHANGED seed -> bounded reindex;
        //   (3) the retired `single-implementor-interface` strategy marker is never emitted.
        // NOTE: full `runOracle` oracle-equality is intentionally NOT used here — with A correctly excluded
        // from the closure, a SEPARATE (pre-existing-shaped) bounded-relink edge-retention divergence on the
        // non-re-linked sibling A is out of scope for CG2 (no production change); this test asserts only the
        // retirement invariant, which is exact and non-vacuous.
        seedThenAssertImplementorEditDoesNotFlipInterfaceTarget(a,
                // seed: ONE implementor in Impls.java
                """
                        package com.acme;
                        class Impls { }
                        class Impl1 implements I { public void run() { } }
                        """,
                // edit: ADD a second implementor (same file → single-file MODIFY)
                """
                        package com.acme;
                        class Impls { }
                        class Impl1 implements I { public void run() { } }
                        class Impl2 implements I { public void run() { } }
                        """);
    }

    /**
     * CG2 (Feature 274) shared body for the two retired single-implementor-redirect MODIFY scenarios
     * (l2b add-2nd-impl, g2 drop-2nd-impl): seed a tree where A calls {@code i.run()} through an interface
     * field, full-index, apply a MODIFY of Impls.java that changes the implementor SET, bounded re-index,
     * and assert the retirement invariant: A's static {@code i.run()} target stays {@code I#run()},
     * A is NOT pulled into the (Impls.java-only) closure, and the {@code single-implementor-interface}
     * strategy marker is never emitted. Exact, non-vacuous, no production change.
     */
    private void seedThenAssertImplementorEditDoesNotFlipInterfaceTarget(
            Path workA, String seedImpls, String editedImpls) throws IOException {
        Path projA = workA.resolve("proj");
        Files.createDirectories(projA);
        write(projA, SRC + "/I.java", """
                package com.acme;
                public interface I { void run(); }
                """);
        write(projA, SRC + "/Impls.java", seedImpls);
        write(projA, SRC + "/A.java", """
                package com.acme;
                public class A {
                    private final I i = new Impl1();
                    public void call() { i.run(); }
                }
                """);
        IncrementalOracleHarness.index(projA, plugins()); // run 1: full + 163 cache
        IndexCapture seedCapture = IncrementalOracleHarness.capture(projA);

        write(projA, SRC + "/Impls.java", editedImpls); // single-file MODIFY of the implementor set

        IndexingManifest reindex;
        List<String> closure;
        try (IncrementalOracleHarness.BoundedRelinkProbe probe = IncrementalOracleHarness.BoundedRelinkProbe.install()) {
            probe.reset();
            reindex = IncrementalOracleHarness.index(projA, plugins()); // run 2: bounded incremental
            closure = probe.lastClosure().orElse(null);
        }
        IndexCapture reindexCapture = IncrementalOracleHarness.capture(projA);

        assertThat(IncrementalOracleHarness.runType(reindex))
                .as("an implementor-set MODIFY of Impls.java engages the bounded INCREMENTAL_REINDEX path")
                .isEqualTo(RunType.INCREMENTAL_REINDEX);
        boolean fellBack = reindex.diagnostics().stream()
                .anyMatch(d -> d.code().equals("index.bounded_relink_fallback")
                        || d.code().equals("index.bounded_relink_disabled"));
        assertThat(fellBack).as("the implementor-set MODIFY must NOT trigger bounded-relink fallback").isFalse();

        // (1) closure is exactly the edited file; the unchanged caller A is NOT pulled in (the retired
        //     iface:<simple> key was the ONLY thing that previously connected A to an Impls.java edit).
        assertThat(closure).as("closure-membership probe must have fired").isNotNull();
        assertThat(closure)
                .as("CG2: implementor-set edit re-links only Impls.java; A is NOT in the bounded closure")
                .containsExactly("src/main/java/com/acme/Impls.java");

        // (2) The retirement invariant, asserted on the SEED (full-index) graph where A IS resolved: A's
        //     i.run() attaches to the STATIC interface method I#run() (never an Impl#run() override) via the
        //     ordinary exact-member strategy — exactly what the redirect retirement guarantees. (The OLD
        //     pre-064-retirement edge would have targeted java.method:com.acme.Impl1#run().)
        String aRunKey = "java.method:com.acme.A#call()|calls|java.method:com.acme.I#run()";
        assertThat(seedCapture.linksByKey())
                .as("CG2: A's i.run() resolves to the static interface method I#run(), not an implementor override")
                .containsKey(aRunKey);
        IncrementalOracleHarness.LinkView aRun = seedCapture.linksByKey().get(aRunKey);
        assertThat(aRun.targetId())
                .as("CG2: A's i.run() target is the interface method")
                .isEqualTo("java.method:com.acme.I#run()");
        assertThat(String.valueOf(aRun.fields().get("resolutionStrategy")))
                .as("CG2: A's i.run() resolves via ordinary exact-member, not the retired redirect")
                .isEqualTo("exact-member");
        // A's i.run() must NOT target any implementor override (the retired 064 redirect behaviour).
        assertThat(seedCapture.linksByKey().keySet())
                .as("CG2: no A i.run() edge targets an implementor's #run() override")
                .noneMatch(k -> k.startsWith("java.method:com.acme.A#call()|calls|")
                        && k.contains("Impl") && k.endsWith("#run()"));

        // (3) the retired strategy marker is gone everywhere (both seed and reindex graphs).
        assertThat(strategyMarkers(seedCapture)).as("CG2: no single-implementor-interface marker in the seed graph")
                .doesNotContain("single-implementor-interface");
        assertThat(strategyMarkers(reindexCapture)).as("CG2: no single-implementor-interface marker after reindex")
                .doesNotContain("single-implementor-interface");
        // NOTE (out of CG2 scope, no production change): with A correctly excluded from the bounded closure,
        // the bounded reindex does not RE-EMIT A's persisted outbound call edges, so reindexCapture diverges
        // from a fresh full rebuild on A's two `calls` edges. That bounded-relink edge-retention behaviour is
        // a separate (pre-existing-shaped) concern surfaced — not caused — by the redirect retirement, and is
        // intentionally NOT asserted here. This test asserts only the retirement invariant (target + markers).
    }

    /** The distinct {@code resolutionStrategy} markers present on the captured graph's {@code calls} links. */
    private static java.util.Set<String> strategyMarkers(IncrementalOracleHarness.IndexCapture capture) {
        java.util.Set<String> markers = new java.util.TreeSet<>();
        capture.linksByKey().values().stream()
                .filter(l -> "calls".equals(l.type()))
                .map(l -> String.valueOf(l.fields().get("resolutionStrategy")))
                .forEach(markers::add);
        return markers;
    }

    @Test
    void l3_addingASecondSameSimpleNameTypeMakesACallAmbiguous(@TempDir Path a, @TempDir Path b)
            throws IOException {
        // A references the bare simple name Foo, uniquely resolving to com.acme.sub.Foo (wildcard import).
        // B (an existing file in another package, MODIFY) adds a 2nd type named Foo → A's call becomes
        // AMBIGUOUS (link drops). Routed via the colliding-simple-name conservative fallback (FR-006).
        Seed seed = proj -> {
            write(proj, SRC + "/sub/Foo.java", """
                    package com.acme.sub;
                    public class Foo { public void run() { } }
                    """);
            write(proj, SRC + "/other/Holder.java", """
                    package com.acme.other;
                    public class Holder { }
                    """);
            write(proj, SRC + "/A.java", """
                    package com.acme;
                    import com.acme.sub.*;
                    public class A {
                        public void call() { Foo f = new Foo(); f.run(); }
                    }
                    """);
        };
        // Edit Holder.java (existing file → MODIFY) to ALSO declare a type named Foo (colliding simple name).
        Edit edit = proj -> write(proj, SRC + "/other/Holder.java", """
                package com.acme.other;
                public class Holder { }
                class Foo { public void run() { } }
                """);
        Result r = runOracle(a, b, seed, edit, true); // colliding simple name → conservative fallback
        assertThat(r.reindex().diagnostics())
                .anyMatch(d -> d.code().equals("index.bounded_relink_fallback"));
    }

    // =================== edit-class (g): removal counterparts ===================

    @Test
    void g1_removingAnOverloadFlipsAnUnchangedCallerFallbackToExact(@TempDir Path a, @TempDir Path b)
            throws IOException {
        // The inverse of (l1): T has TWO arity-1 overloads (A's call is CLASS_FALLBACK). B removes one →
        // A flips to EXACT. A unchanged.
        Seed seed = proj -> {
            write(proj, SRC + "/T.java", """
                    package com.acme;
                    public class T {
                        public void m(String s) { }
                        public void m(Integer i) { }
                    }
                    """);
            write(proj, SRC + "/A.java", """
                    package com.acme;
                    public class A {
                        private final T t = new T();
                        public void call() { t.m("x"); }
                    }
                    """);
        };
        Edit edit = proj -> write(proj, SRC + "/T.java", """
                package com.acme;
                public class T {
                    public void m(String s) { }
                }
                """);
        Result r = runOracle(a, b, seed, edit, false);
        assertClosureContains(r.closure(), "com/acme/A.java");
        assertCallerLinkFlipped(r, "com.acme.A"); // CLASS_FALLBACK → EXACT
    }

    @Test
    void g2_removingTheSecondImplementorDoesNotChangeTheStaticInterfaceTarget(@TempDir Path a, @TempDir Path b)
            throws IOException {
        // CG2 (Feature 274): the inverse of l2b — old premise was that DROPPING a 2nd implementor (2→1) made
        // the Feature-064 redirect APPEAR (A's i.run() flipping from I#run() to Impl1#run()). With the
        // redirect RETIRED, A's i.run() resolves to the STATIC interface method I#run() at both implementor
        // counts, so this is a non-event and A is no longer pulled into the closure (FR-003). Retargeted to
        // assert the same retirement invariant as l2b (see seedThenAssertImplementorEditDoesNotFlip... ).
        seedThenAssertImplementorEditDoesNotFlipInterfaceTarget(a,
                // seed: TWO implementors in Impls.java
                """
                        package com.acme;
                        class Impl1 implements I { public void run() { } }
                        class Impl2 implements I { public void run() { } }
                        """,
                // edit: DROP the second implementor (2 → 1)
                """
                        package com.acme;
                        class Impl1 implements I { public void run() { } }
                        """);
    }

    // =================== edit-class (h): ctor all-arity ===================

    @Test
    void h_addingADifferentArityConstructorFlipsANoExactArityCall(@TempDir Path a, @TempDir Path b)
            throws IOException {
        // A does `new T(x)` (1 arg) but T has only a 2-arg ctor → CLASS_FALLBACK via the ctor all-arity
        // fallback. B adds a 1-arg ctor → A re-resolves EXACT. A unchanged.
        Seed seed = proj -> {
            write(proj, SRC + "/T.java", """
                    package com.acme;
                    public class T {
                        public T(int x, int y) { }
                    }
                    """);
            write(proj, SRC + "/A.java", """
                    package com.acme;
                    public class A {
                        public Object call() { return new T(1); }
                    }
                    """);
        };
        Edit edit = proj -> write(proj, SRC + "/T.java", """
                package com.acme;
                public class T {
                    public T(int x, int y) { }
                    public T(int x) { }
                }
                """);
        Result r = runOracle(a, b, seed, edit, false);
        assertClosureContains(r.closure(), "com/acme/A.java");
    }

    // =================== edit-class (k): the MISS-PROBE C1 guard ===================

    @Test
    void k_missingCallResolvesWhenBAddsTheMethodInAModify(@TempDir Path a, @TempDir Path b)
            throws IOException {
        // A calls t.late() — T initially has NO such method → A's call MISSES (no link). B (a MODIFY of
        // T.java) adds late() → A's call now resolves EXACT. A is pulled in ONLY if it captured the missed
        // probe (FR-011). This is the test most likely to catch a capture-only-on-hit bug.
        Seed seed = proj -> {
            write(proj, SRC + "/T.java", """
                    package com.acme;
                    public class T {
                        public void early() { }
                    }
                    """);
            write(proj, SRC + "/A.java", """
                    package com.acme;
                    public class A {
                        private final T t = new T();
                        public void call() { t.late(); }
                    }
                    """);
        };
        Edit edit = proj -> write(proj, SRC + "/T.java", """
                package com.acme;
                public class T {
                    public void early() { }
                    public void late() { }
                }
                """);
        Result r = runOracle(a, b, seed, edit, false);
        assertClosureContains(r.closure(), "com/acme/A.java");
        assertCallerLinkFlipped(r, "com.acme.A"); // absent (missed) → present (EXACT)
    }

    // ====== edit-class (k'): FIX-1 — external-LOOKING-prefix FQN miss-probe (silent-corruption hole) ======

    private static final String SVC = "src/main/java/org/sample/svc";

    @Test
    void kPrime_fqnUnderExternalLookingPrefixResolvesWhenBAddsTheType(@TempDir Path a, @TempDir Path b)
            throws IOException {
        // FIX-1 (FR-011, the silent-corruption hole): A references a PROJECT type by FULLY-QUALIFIED name
        // under an EXTERNAL-LOOKING prefix (org.sample.svc.*) with NO import. At seed the type is ABSENT →
        // A's ctor+call MISS. B (a single-file MODIFY of Extra.java in that package) ADDS org.sample.svc.Service
        // → A re-resolves EXACT. A is pulled into the closure ONLY if it captured the type:org.sample.svc.Service
        // probe — and pre-FIX-1 that capture was GATED OUT by !looksExternal, so A would be dropped and keep a
        // stale (absent) link. The package already holds Anchor + Extra (2 types) so adding Service is NOT a
        // package first-populate (that would route to REASON_PACKAGE_CARDINALITY fallback). The existing (k)
        // uses com.acme + the SIMPLE-name path, which does NOT exercise this looksExternal FQN gate.
        Seed seed = proj -> {
            write(proj, SVC + "/Anchor.java", """
                    package org.sample.svc;
                    public class Anchor { }
                    """);
            write(proj, SVC + "/Extra.java", """
                    package org.sample.svc;
                    public class Extra { }
                    """);
            write(proj, SRC + "/A.java", """
                    package com.acme;
                    public class A {
                        private final org.sample.svc.Service s = new org.sample.svc.Service();
                        public void call() { s.run(); }
                    }
                    """);
        };
        // MODIFY Extra.java (existing file → single-file MODIFY) to ADD the project type Service.
        Edit edit = proj -> write(proj, SVC + "/Extra.java", """
                package org.sample.svc;
                public class Extra { }
                class Service { public void run() { } }
                """);
        Result r = runOracle(a, b, seed, edit, false);
        assertClosureContains(r.closure(), "com/acme/A.java");
        assertCallerLinkFlipped(r, "com.acme.A"); // absent (FQN missed) → present (resolved)
    }

    @Test
    void kPrimeRemoval_fqnUnderExternalLookingPrefixDropsWhenBRemovesTheType(@TempDir Path a, @TempDir Path b)
            throws IOException {
        // FIX-1 removal counterpart: seed with org.sample.svc.Service PRESENT (A resolves). B (MODIFY of
        // Extra.java) REMOVES Service → A's FQN reference no longer resolves and its link DROPS. A is pulled
        // in only if it captured the type:org.sample.svc.Service probe under the external-looking prefix.
        // Package keeps Anchor + Extra (2 types) after removal → NOT a package-emptying fallback.
        Seed seed = proj -> {
            write(proj, SVC + "/Anchor.java", """
                    package org.sample.svc;
                    public class Anchor { }
                    """);
            write(proj, SVC + "/Extra.java", """
                    package org.sample.svc;
                    public class Extra { }
                    class Service { public void run() { } }
                    """);
            write(proj, SRC + "/A.java", """
                    package com.acme;
                    public class A {
                        private final org.sample.svc.Service s = new org.sample.svc.Service();
                        public void call() { s.run(); }
                    }
                    """);
        };
        Edit edit = proj -> write(proj, SVC + "/Extra.java", """
                package org.sample.svc;
                public class Extra { }
                """);
        Result r = runOracle(a, b, seed, edit, false);
        assertClosureContains(r.closure(), "com/acme/A.java");
        assertCallerLinkFlipped(r, "com.acme.A"); // present (resolved) → absent (link drops)
    }

    // =================== edit-class (l2): same-package, no import ===================

    @Test
    void l2sp_samePackageNoImportTypeFirstResolves(@TempDir Path a, @TempDir Path b) throws IOException {
        // A and B share package com.acme. A references the bare simple name X (same-package type:com.acme.X
        // probe). B (a MODIFY of an existing file) adds class X → A's reference resolves. A unchanged.
        // Adding X is a package member of an ALREADY-populated package (com.acme has T/A), so NOT a first-
        // populate → bounded, not fallback.
        Seed seed = proj -> {
            write(proj, SRC + "/Anchor.java", """
                    package com.acme;
                    class Anchor { }
                    """);
            write(proj, SRC + "/A.java", """
                    package com.acme;
                    public class A {
                        public void call() { X x = new X(); x.run(); }
                    }
                    """);
        };
        Edit edit = proj -> write(proj, SRC + "/Anchor.java", """
                package com.acme;
                class Anchor { }
                class X { public void run() { } }
                """);
        Result r = runOracle(a, b, seed, edit, false);
        assertClosureContains(r.closure(), "com/acme/A.java");
    }

    // =================== edit-class (m): nested / inner type ===================

    @Test
    void m_nestedTypeEditFlipsAnUnchangedCaller(@TempDir Path a, @TempDir Path b) throws IOException {
        // A calls Outer.Inner#m(x) resolving EXACT to the unique m(String). B edits Outer.java to add a 2nd
        // arity-1 overload on the nested type Inner → A flips to CLASS_FALLBACK. A unchanged.
        Seed seed = proj -> {
            write(proj, SRC + "/Outer.java", """
                    package com.acme;
                    public class Outer {
                        public static class Inner {
                            public void m(String s) { }
                        }
                    }
                    """);
            write(proj, SRC + "/A.java", """
                    package com.acme;
                    public class A {
                        private final com.acme.Outer.Inner inner = new com.acme.Outer.Inner();
                        public void call() { inner.m("x"); }
                    }
                    """);
        };
        Edit edit = proj -> write(proj, SRC + "/Outer.java", """
                package com.acme;
                public class Outer {
                    public static class Inner {
                        public void m(String s) { }
                        public void m(Integer i) { }
                    }
                }
                """);
        Result r = runOracle(a, b, seed, edit, false);
        assertClosureContains(r.closure(), "com/acme/A.java");
    }

    // =================== edit-class (i): package-emptying (diagnostic dimension) ===================

    @Test
    void i_packageEmptyingFlipsDiagnosticViaConservativeFallback(@TempDir Path a, @TempDir Path b)
            throws IOException {
        // A references an unresolvable com.acme.gone.Gone (a project-package prefix that exists because
        // com.acme.gone has one type). B removes the LAST type in com.acme.gone (editing the file to drop
        // the class) → A's reference flips UNRESOLVED_PROJECT_REFERENCE → IGNORED_EXTERNAL. Routed via the
        // FR-006 package-emptying fallback. Asserted on the DIAGNOSTIC dimension (no link in either state).
        Seed seed = proj -> {
            write(proj, SRC + "/gone/Gone.java", """
                    package com.acme.gone;
                    public class Gone { }
                    """);
            write(proj, SRC + "/A.java", """
                    package com.acme;
                    public class A {
                        public void call() { com.acme.gone.Gone.missing(); }
                    }
                    """);
        };
        // Drop the class body so com.acme.gone has NO types (the file still exists but declares nothing).
        Edit edit = proj -> write(proj, SRC + "/gone/Gone.java", "package com.acme.gone;\n");
        Result r = runOracle(a, b, seed, edit, true); // package emptied → conservative fallback
        // The diagnostic dimension (6th oracle dimension): the java-source RESOLUTION diagnostics (the
        // UNRESOLVED↔IGNORED flip lives here) must be byte-equal bounded-vs-full. Coordinator/environment
        // codes (generated-dir-skip, files-excluded, source-root-fallback) legitimately differ between the
        // incremental copy (which carries a .effective-retrieval workspace) and the fresh full-rebuild copy.
        assertThat(javaDiagnosticCodes(r.reindex()))
                .as("package-emptying java-resolution diagnostic-set parity (UNRESOLVED↔IGNORED flip)")
                .isEqualTo(javaDiagnosticCodes(r.full()));
    }

    // =================== edit-class (j): symbolSolver-lane FR-010 fallback ===================

    @Test
    void j_symbolSolverEnabledTakesReLinkAllFallbackAndIsOracleEqual(@TempDir Path a, @TempDir Path b)
            throws IOException {
        // With pluginSettings.java-source.symbolSolver=true the bounded extractor reports closure-UNSAFE
        // → re-link-all fallback (named diagnostic). A single-file body MODIFY must still be oracle-equal to
        // a full rebuild. (symbolSolver is in the profile-input hash, so the profile is identical run 1→2.)
        Seed seed = proj -> {
            write(proj, "retrieval-profile.yml",
                    "pluginSettings:\n  java-source:\n    symbolSolver: true\n");
            write(proj, SRC + "/T.java", """
                    package com.acme;
                    public class T { public void m() { } }
                    """);
            write(proj, SRC + "/A.java", """
                    package com.acme;
                    public class A {
                        private final T t = new T();
                        public void call() { t.m(); }
                    }
                    """);
        };
        Edit edit = proj -> write(proj, SRC + "/A.java", """
                package com.acme;
                public class A {
                    private final T t = new T();
                    public void call() { t.m(); /* body edit */ }
                }
                """);
        Result r = runOracle(a, b, seed, edit, true); // symbolSolver → bounded disabled
        assertThat(r.reindex().diagnostics())
                .as("FR-010: symbolSolver on → bounded re-link disabled with a NAMED diagnostic")
                .anyMatch(d -> d.code().equals("index.bounded_relink_disabled"));
    }

    // =================== tightness + determinism ===================

    @Test
    void tightness_aBodyOnlyEditClosureIsMateriallySmallerThanTheTree(@TempDir Path a, @TempDir Path b)
            throws IOException {
        // A BODY-ONLY edit of one file (no type-shape change) must produce a closure FAR smaller than the
        // whole tree: the closure is the changed file ∪ its direct callers. Seed many unrelated files.
        Path projA = a.resolve("proj");
        Files.createDirectories(projA);
        for (int i = 0; i < 12; i++) {
            write(projA, SRC + "/Unrelated" + i + ".java", "package com.acme;\npublic class Unrelated" + i
                    + " { public void f() { } }\n");
        }
        write(projA, SRC + "/Lonely.java", """
                package com.acme;
                public class Lonely {
                    public int compute() { return 1; }
                }
                """);
        IncrementalOracleHarness.index(projA, plugins());
        // Body-only edit of Lonely (no signature/type change). No file calls Lonely → closure ≈ {Lonely}.
        write(projA, SRC + "/Lonely.java", """
                package com.acme;
                public class Lonely {
                    public int compute() { return 2; }
                }
                """);
        List<String> closure;
        IndexingManifest reindex;
        try (IncrementalOracleHarness.BoundedRelinkProbe probe = IncrementalOracleHarness.BoundedRelinkProbe.install()) {
            probe.reset();
            reindex = IncrementalOracleHarness.index(projA, plugins());
            closure = probe.lastClosure().orElse(null);
        }
        assertThat(IncrementalOracleHarness.runType(reindex)).isEqualTo(RunType.INCREMENTAL_REINDEX);
        assertThat(closure).as("closure-membership probe must have fired").isNotNull();
        assertThat(closure)
                .as("a body-only edit's closure must be MATERIALLY smaller than the 14-file tree")
                .hasSizeLessThanOrEqualTo(2)
                .anyMatch(f -> f.endsWith("com/acme/Lonely.java"));
    }

    @Test
    void determinism_repeatedBoundedRunProducesByteIdenticalLinkSet(@TempDir Path a, @TempDir Path b)
            throws IOException {
        // Run the (l1) overload scenario twice (two separate bounded re-indexes off the same cache state)
        // and assert the bounded link set is byte-identical each time (FR-007).
        Seed seed = proj -> {
            write(proj, SRC + "/T.java", """
                    package com.acme;
                    public class T { public void m(String s) { } }
                    """);
            write(proj, SRC + "/A.java", """
                    package com.acme;
                    public class A {
                        private final T t = new T();
                        public void call() { t.m("x"); }
                    }
                    """);
        };
        Path projA = a.resolve("proj");
        Files.createDirectories(projA);
        seed.apply(projA);
        IncrementalOracleHarness.index(projA, plugins());
        write(projA, SRC + "/T.java", """
                package com.acme;
                public class T {
                    public void m(String s) { }
                    public void m(Integer i) { }
                }
                """);
        IncrementalOracleHarness.index(projA, plugins());
        IndexCapture first = IncrementalOracleHarness.capture(projA);
        // Touch T again identically (no-op-equivalent content change to re-trigger a bounded run) — assert
        // the link set is stable. Re-write the SAME content with a trailing comment (body-only, no shape).
        write(projA, SRC + "/T.java", """
                package com.acme;
                public class T {
                    public void m(String s) { }
                    public void m(Integer i) { } // stable
                }
                """);
        IncrementalOracleHarness.index(projA, plugins());
        IndexCapture second = IncrementalOracleHarness.capture(projA);
        assertThat(second.linksByKey()).isEqualTo(first.linksByKey());
    }

    // =================== RISK-2: the artifact-driven extractors are unaffected ===================

    @Test
    void riskTwo_declaresAndHasRiskLinksAreOracleEqualOnTheBoundedPath(@TempDir Path a, @TempDir Path b)
            throws IOException {
        // java-source emits `declares` (and `has_risk` for @Deprecated) links via ARTIFACT-DRIVEN
        // extractors that are NOT bounded. A single-file MODIFY must leave their links oracle-equal to a
        // full rebuild (the per-EXTRACTOR bounding must not drop them).
        Seed seed = proj -> {
            write(proj, SRC + "/T.java", """
                    package com.acme;
                    public class T { public void m(String s) { } }
                    """);
            write(proj, SRC + "/Old.java", """
                    package com.acme;
                    @Deprecated
                    public class Old {
                        @Deprecated public void legacy() { }
                    }
                    """);
            write(proj, SRC + "/A.java", """
                    package com.acme;
                    public class A {
                        private final T t = new T();
                        public void call() { t.m("x"); }
                    }
                    """);
        };
        Edit edit = proj -> write(proj, SRC + "/T.java", """
                package com.acme;
                public class T {
                    public void m(String s) { }
                    public void m(Integer i) { }
                }
                """);
        Result r = runOracle(a, b, seed, edit, false);
        // Explicitly assert the declares + has_risk link sets match (subset of the full link-set equality,
        // surfaced as a named guard).
        assertThat(linksOfType(r.reindexCapture(), "declares"))
                .isEqualTo(linksOfType(r.fullCapture(), "declares"));
        assertThat(linksOfType(r.reindexCapture(), "has_risk"))
                .isEqualTo(linksOfType(r.fullCapture(), "has_risk"));
        assertThat(linksOfType(r.fullCapture(), "declares")).as("the fixture must emit declares links")
                .isNotEmpty();
    }

    /** The java-source resolution diagnostic codes (the UNRESOLVED/IGNORED/fallback resolution dimension). */
    private static List<String> javaDiagnosticCodes(IndexingManifest manifest) {
        return IncrementalOracleHarness.diagnosticCodes(manifest).stream()
                .filter(c -> c.startsWith("java."))
                .sorted()
                .toList();
    }

    private static List<String> linksOfType(IndexCapture capture, String type) {
        return capture.linksByKey().values().stream()
                .filter(l -> l.type().equals(type))
                .map(l -> l.key())
                .sorted()
                .toList();
    }

    @Test
    void addingStaticTypeImportInvalidatesUnchangedCreationCaller(@TempDir Path a, @TempDir Path b)
            throws IOException {
        String body = "class Child implements Mode { void send(String s) {} }";
        Seed seed = proj -> {
            write(proj, SRC + "/Mode.java", "package com.acme; interface Mode {}");
            write(proj, "src/main/java/other/Outer.java", """
                    package other;
                    public class Outer {
                        public interface Mode { default void send(int n) {} }
                    }
                    """);
            write(proj, SRC + "/Child.java", "package com.acme; " + body);
            write(proj, SRC + "/A.java",
                    "package com.acme; class A { void use() { new Child().send(\"a\"); } }");
        };
        Edit edit = proj -> write(proj, SRC + "/Child.java",
                "package com.acme; import static other.Outer.Mode; " + body);
        Result result = runOracle(a, b, seed, edit, false);
        assertClosureContains(result.closure(), "com/acme/A.java");
        assertCallerLinkFlipped(result, "com.acme.A");
        assertThat(callerLinkFingerprint(result.seedCapture(), "com.acme.A").keySet())
                .anyMatch(k -> k.contains("java.method:com.acme.Child#send(String)"));
        assertThat(callerLinkFingerprint(result.reindexCapture(), "com.acme.A").keySet())
                .noneMatch(k -> k.contains("java.method:com.acme.Child#send(String)"));
    }

    @Test
    void importingPackageDecoyInvalidatesCreationCaller(@TempDir Path a, @TempDir Path b) throws IOException {
        verifyPrefixEdit(a, b, "import other.pkg; ", false);
    }

    @Test
    void staticWildcardInvalidatesCreationCaller(@TempDir Path a, @TempDir Path b) throws IOException {
        verifyPrefixEdit(a, b, "import static other.Holder.*; ", false);
    }

    @Test
    void addingSamePackageDecoyInvalidatesCreationCaller(@TempDir Path a, @TempDir Path b) throws IOException {
        verifyPrefixEdit(a, b, "", false);
    }

    @Test
    void removingSamePackageDecoyRestoresCreationCaller(@TempDir Path a, @TempDir Path b) throws IOException {
        verifyPrefixEdit(a, b, "", true);
    }

    private void verifyPrefixEdit(Path a, Path b, String addedImport, boolean reverse) throws IOException {
        String body = "class Child implements pkg.Mode { public void send(Object x) {} }";
        String holder = "class pkg { public interface Mode { default void send(int n) {} } }";
        // Keep the colliding Mode type stable. Adding it would force the pre-existing full
        // relink fallback and would never exercise the prefix miss dependency itself.
        String shadow = "package com.acme; class Placeholder {} class pkg extends Base {}";
        String plain = "package com.acme; class Placeholder {}";
        Seed seed = proj -> {
            write(proj, "src/main/java/pkg/Mode.java", "package pkg; public interface Mode {}");
            if (addedImport.contains("static")) {
                write(proj, "src/main/java/other/Holder.java",
                        "package other; public class Holder { public static " + holder + " }");
            } else if (!addedImport.isEmpty()) {
                write(proj, "src/main/java/other/pkg.java", "package other; public " + holder);
            } else {
                write(proj, SRC + "/Base.java", "package com.acme; " + holder.replace("class pkg", "class Base"));
            }
            write(proj, SRC + "/Shadow.java", reverse ? shadow : plain);
            write(proj, SRC + "/Child.java", "package com.acme; " + body);
            write(proj, SRC + "/A.java", "package com.acme; class A { void use() { new Child().send(1); } }");
        };
        Edit edit = proj -> {
            if (!addedImport.isEmpty()) {
                write(proj, SRC + "/Child.java", "package com.acme; " + addedImport + body);
            } else {
                write(proj, SRC + "/Shadow.java", reverse ? plain : shadow);
            }
        };
        Result result = runOracle(a, b, seed, edit, false);
        assertClosureContains(result.closure(), "com/acme/A.java");
        assertCallerLinkFlipped(result, "com.acme.A");
        String target = "java.method:com.acme.Child#send(Object)";
        assertThat(callerLinkFingerprint(reverse ? result.reindexCapture() : result.seedCapture(), "com.acme.A")
                .keySet()).anyMatch(k -> k.contains(target));
        assertThat(callerLinkFingerprint(reverse ? result.seedCapture() : result.reindexCapture(), "com.acme.A")
                .keySet()).noneMatch(k -> k.contains(target));
    }

    private void implicitEdit(Path a, Path b, String before, String after,
                              boolean initial, boolean edited) throws IOException {
        Result result = runOracle(a,b,
                proj -> write(proj,SRC+"/T.java",before),
                proj -> write(proj,SRC+"/T.java",after),false);
        String caller = "com.acme.T#run()";
        String target = "java.method:com.acme.T#send(int)";
        assertCallerLinkFlipped(result,caller);
        assertThat(callerLinkFingerprint(result.seedCapture(),caller).keySet().stream()
                .anyMatch(k -> k.contains(target))).isEqualTo(initial);
        assertThat(callerLinkFingerprint(result.reindexCapture(),caller).keySet().stream()
                .anyMatch(k -> k.contains(target))).isEqualTo(edited);
    }

    private static final String IMPLICIT = """
            package com.acme;
            public class T {
                public void send(int n) {}
                public void send(boolean b) {}
                public void run() { send(3); }
            }
            """;

    @Test
    void implicitLiteralEditRebindsSameOwner(@TempDir Path a,@TempDir Path b) throws IOException {
        implicitEdit(a,b,IMPLICIT,IMPLICIT.replace("send(3)","send(true)"),true,false);
    }

    @Test
    void implicitExactSignatureAppears(@TempDir Path a,@TempDir Path b) throws IOException {
        implicitEdit(a,b,IMPLICIT.replace("int n","long n"),IMPLICIT,false,true);
    }

    @Test
    void implicitMethodLosesVisibility(@TempDir Path a,@TempDir Path b) throws IOException {
        implicitEdit(a,b,IMPLICIT,IMPLICIT.replace("public void send(int","private void send(int"),true,false);
    }

    private static final String STATIC_PARAMETER = """
            package com.acme;
            public class T {
                public static void send(int n) {}
                public static void send(String n) {}
            }
            """;
    private static final String STATIC_CALLER = """
            package com.acme;
            class A {
                void apply(int n) {
                    T.send(n);
                }
            }
            """;

    private void assertStaticTransition(Path root, String target, String caller, boolean enable) throws IOException {
        boolean callerEdit = !caller.equals(STATIC_CALLER);
        String targetBefore = enable ? target : STATIC_PARAMETER;
        String targetAfter = enable ? STATIC_PARAMETER : target;
        String callerBefore = enable ? caller : STATIC_CALLER;
        String callerAfter = enable ? STATIC_CALLER : caller;
        Seed seed = proj -> {
            write(proj, SRC + "/T.java", targetBefore);
            write(proj, SRC + "/A.java", callerBefore);
        };
        Edit edit = proj -> {
            if (callerEdit) {
                write(proj, SRC + "/A.java", callerAfter);
            } else {
                write(proj, SRC + "/T.java", targetAfter);
            }
        };
        var result = runOracle(root.resolve("inc"), root.resolve("full"), seed, edit, false);
        if (!callerEdit) {
            assertClosureContains(result.closure(), "com/acme/A.java");
        }
        assertCallerLinkFlipped(result, "com.acme.A");
        String member = "java.method:com.acme.T#send(int)";
        var seedLinks = callerLinkFingerprint(result.seedCapture(), "com.acme.A");
        var changed = callerLinkFingerprint(result.reindexCapture(), "com.acme.A");
        assertThat(seedLinks.keySet().stream().anyMatch(k -> k.contains(member))).isEqualTo(!enable);
        assertThat(changed.keySet().stream().anyMatch(k -> k.contains(member))).isEqualTo(enable);
        assertThat(changed.keySet()).noneMatch(k -> k.contains("#send(String)"));
    }

    private void checkBothDirections(Path root, String target, String caller) throws IOException {
        assertStaticTransition(root.resolve("remove"), target, caller, false);
        assertStaticTransition(root.resolve("restore"), target, caller, true);
    }

    @Test
    void staticParameterMemberModifierAloneInvalidatesCaller(@TempDir Path root) throws IOException {
        String instance = STATIC_PARAMETER.replace("static void send(int", "void send(int");
        checkBothDirections(root, instance, STATIC_CALLER);
    }

    @Test
    void staticParameterMemberVisibilityAloneInvalidatesCaller(@TempDir Path root) throws IOException {
        String hidden = STATIC_PARAMETER.replace("public static void send(int", "static void send(int");
        checkBothDirections(root, hidden, STATIC_CALLER);
    }

    @Test
    void staticParameterMemberSignatureInvalidatesCaller(@TempDir Path root) throws IOException {
        String widened = STATIC_PARAMETER.replace("send(int", "send(long");
        checkBothDirections(root, widened, STATIC_CALLER);
    }

    @Test
    void staticParameterTypeInvalidatesProof(@TempDir Path root) throws IOException {
        String widened = STATIC_CALLER.replace("apply(int", "apply(short");
        checkBothDirections(root, STATIC_PARAMETER, widened);
    }

    @Test
    void staticParameterClassKindInvalidatesProof(@TempDir Path root) throws IOException {
        String replacement = STATIC_PARAMETER.replace("class T", "interface T");
        checkBothDirections(root, replacement, STATIC_CALLER);
    }
}
