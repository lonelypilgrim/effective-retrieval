package io.effective.retrieval.graph.snapshot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.testing.Sequential;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Field;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.openjdk.jol.vm.VM;
import org.openjdk.jol.vm.VirtualMachine;

/**
 * Feature 342 (ROADMAP #172) — the FAIL-CLOSED exact-mode gate for the snapshot column heap
 * census (`contracts/jol-exact-mode-probe.md`, research Decision 1).
 *
 * <p><strong>Why this class exists.</strong> A heap walker that cannot read the JVM's real
 * object layout does not fail — it <em>estimates</em>, and an estimate is indistinguishable
 * from a measurement in the output. This feature's entire product is a set of byte figures
 * that four ROADMAP bets will be resized against, so the oracle's accuracy must be proven by
 * a <em>positive</em> witness before any byte figure is written. "No warning was printed" and
 * "the call did not throw" are explicitly NOT witnesses.
 *
 * <p><strong>The witness, read out of the resolved jol-core 0.17 jar (not guessed).</strong>
 * {@code VM.current()} returns {@code org.openjdk.jol.vm.HotspotUnsafe} in <em>both</em>
 * modes, so the implementation class is not a witness. {@code HotspotUnsafe.sizeOf(Object)}
 * branches on its private {@code Instrumentation instrumentation} field (verified by
 * disassembling {@code HotspotUnsafe.class}):
 *
 * <ul>
 *   <li>non-null → {@code MathUtil.align(instrumentation.getObjectSize(obj), objectAlignment)}
 *       — the JVM's own answer. <strong>Exact mode.</strong>
 *   <li>null → {@code new CurrentLayouter().layout(ClassData.parseInstance(obj))} — a size
 *       reconstructed from a layout model. <strong>The silent estimate the spec forbids.</strong>
 * </ul>
 *
 * <p>{@code details()} is deliberately NOT used as the witness: its
 * "Compressed references base/shifts are guessed ... ARE NOT RELIABLE" banner is about
 * <em>addresses</em>, not sizes, and is printed in exact mode too.
 *
 * <p><strong>{@code @Sequential} is required, with evidence.</strong> Both
 * {@code VM.current()} and {@code InstrumentationSupport.instance()} are unsynchronised lazy
 * singletons over static fields, and the exact-mode path performs a dynamic <em>self-attach</em>
 * (a process-global side effect that writes and attaches an agent jar). Parent Surefire runs
 * test classes concurrently ({@code junit.jupiter.execution.parallel.mode.classes.default=concurrent},
 * {@code pom.xml:356-357}), so two JOL-using classes could race that initialisation. Every
 * JOL-using class in this feature carries {@code @Sequential}.
 *
 * <p>This class is deliberately untagged for {@code stress} / {@code measurement}: it MUST run
 * in the default {@code ./mvnw verify} (contract item 3), and it needs no corpus.
 */
@Sequential
@DisplayName("342 JOL exact-mode probe (fail-closed gate)")
final class SnapshotColumnHeapJolProbeTest {

    /**
     * The private field on {@code org.openjdk.jol.vm.HotspotUnsafe} that {@code sizeOf(Object)}
     * branches on. Named from the resolved jar, not assumed.
     */
    static final String WITNESS_FIELD = "instrumentation";

    /**
     * The fail-closed witness assertion. Throws {@link AssertionError} unless {@code oracle}
     * positively exhibits exact mode.
     *
     * <p>Three ways to fail, all loud:
     *
     * <ol>
     *   <li>no field named {@link #WITNESS_FIELD} anywhere in the hierarchy — a jol-core version
     *       change moved the branch, so this probe no longer proves anything and must break
     *       rather than silently pass;
     *   <li>that field is not an {@link Instrumentation} — same reason;
     *   <li>the field is {@code null} — {@code sizeOf} takes the {@code CurrentLayouter} branch,
     *       i.e. <strong>estimate mode</strong>.
     * </ol>
     *
     * <p>Called by {@code SnapshotColumnHeapWalker}'s static initialiser as well as by this
     * probe, so no census byte can be produced on a JVM where the gate would fail
     * (contract item 4). The direction test-helper → test class is intentional: the witness is
     * this contract's subject and lives with the contract's test.
     */
    static void requireExactMode(Object oracle) {
        Field witness = null;
        for (Class<?> c = oracle.getClass(); c != null && witness == null; c = c.getSuperclass()) {
            try {
                witness = c.getDeclaredField(WITNESS_FIELD);
            } catch (NoSuchFieldException notHere) {
                // keep walking the hierarchy
            }
        }
        if (witness == null) {
            throw new AssertionError("JOL exact-mode gate FAILED CLOSED: no field named '"
                    + WITNESS_FIELD + "' on " + oracle.getClass().getName()
                    + " or its supertypes. The jol-core version this probe was written against"
                    + " (0.17) branches sizeOf() on that field; a jar whose layout moved must"
                    + " break this probe loudly, never pass it silently. Re-read"
                    + " HotspotUnsafe.sizeOf and update contracts/jol-exact-mode-probe.md.");
        }
        if (!Instrumentation.class.equals(witness.getType())) {
            throw new AssertionError("JOL exact-mode gate FAILED CLOSED: field '" + WITNESS_FIELD
                    + "' on " + witness.getDeclaringClass().getName() + " is a "
                    + witness.getType().getName() + ", not a " + Instrumentation.class.getName()
                    + ". This is not the field sizeOf() branches on.");
        }
        Object value;
        try {
            witness.setAccessible(true);
            value = witness.get(oracle);
        } catch (RuntimeException | IllegalAccessException e) {
            throw new AssertionError("JOL exact-mode gate FAILED CLOSED: could not read field '"
                    + WITNESS_FIELD + "' on " + witness.getDeclaringClass().getName()
                    + " reflectively; the witness cannot be established.", e);
        }
        if (value == null) {
            throw new AssertionError("JOL is in ESTIMATE MODE: " + witness.getDeclaringClass().getName()
                    + "." + WITNESS_FIELD + " is null, so sizeOf() reconstructs sizes from"
                    + " CurrentLayouter instead of asking the JVM. Feature 342 MUST NOT publish"
                    + " estimated bytes (spec FR-002, research Decision 1). Remediation (the single"
                    + " permitted one): module-local Surefire <argLine> in"
                    + " retrieval-graph-snapshot/pom.xml adding -Djdk.attach.allowAttachSelf=true"
                    + " --add-opens java.base/java.lang=ALL-UNNAMED while RETAINING @{argLine} and"
                    + " ${lucene.jvm.args}. If it still fails after that: STOP and reopen FR-002.");
        }
    }

    /** Reads the witness field's value; assumes {@link #requireExactMode} already passed. */
    private static Instrumentation witnessValue(Object oracle) throws Exception {
        Field f = oracle.getClass().getDeclaredField(WITNESS_FIELD);
        f.setAccessible(true);
        return (Instrumentation) f.get(oracle);
    }

    /**
     * FR-011 provenance only: reads a private boolean layout flag off the JOL oracle. Returns
     * {@code "unreadable(<name>)"} rather than throwing — a provenance line must never be the
     * thing that fails the gate, and a missing flag name is visible in the recorded output.
     */
    private static String booleanField(Object oracle, String name) {
        try {
            Field f = oracle.getClass().getDeclaredField(name);
            f.setAccessible(true);
            return String.valueOf(f.getBoolean(oracle));
        } catch (ReflectiveOperationException | RuntimeException e) {
            return "unreadable(" + name + ")";
        }
    }

    private static long align(long size, int alignment) {
        return ((size + alignment - 1) / alignment) * alignment;
    }

    @Test
    @DisplayName("the shallow-size oracle is in exact mode under this Surefire JVM")
    void shallowSizeOracleIsInExactModeUnderThisSurefireJvm() throws Exception {
        VirtualMachine oracle = VM.current();

        // THE GATE. An AssertionError here fails the build, which is the whole contract:
        // estimate mode must stop the feature, not annotate it.
        requireExactMode(oracle);

        // Corroboration that the exact BRANCH is the one actually taken: sizeOf() must equal
        // the JVM's own Instrumentation answer, aligned. A non-null witness paired with a
        // layouter-derived size would be caught here.
        Instrumentation instrumentation = witnessValue(oracle);
        Object[] probe = new Object[3];
        assertThat(oracle.sizeOf(probe))
                .isEqualTo(align(instrumentation.getObjectSize(probe), oracle.objectAlignment()));

        // FR-011 layout provenance for ANALYSIS.md. Printed, not asserted: these are the
        // parameters every byte figure depends on, and pinning them as assertions would
        // false-fail a legitimate JVM change instead of recording it.
        System.out.println("342 FR-011 provenance"
                + " | jol=org.openjdk.jol:jol-core:0.17"
                + " | oracleClass=" + oracle.getClass().getName()
                + " | exactMode=true"
                + " | jvm=" + System.getProperty("java.vm.vendor") + " " + System.getProperty("java.vm.name")
                + " " + System.getProperty("java.vm.version")
                + " | java.version=" + System.getProperty("java.version")
                + " | objectAlignment=" + oracle.objectAlignment()
                + " | addressSize=" + oracle.addressSize()
                + " | classPointerSize=" + oracle.classPointerSize()
                + " | objectHeaderSize=" + oracle.objectHeaderSize()
                + " | arrayHeaderSize=" + oracle.arrayHeaderSize()
                + " | compressedOops=" + booleanField(oracle, "compressedOopsEnabled")
                + " | compressedClassPointers=" + booleanField(oracle, "compressedKlassOopsEnabled")
                + " | maxHeapBytes=" + Runtime.getRuntime().maxMemory());
    }

    // ---------------------------------------------------------------------------------------
    // T005 — probe sabotage. The gate itself is the unit under test here: an oracle that is in
    // estimate mode, or a jar whose witness moved, MUST fail. A probe that passes in estimate
    // mode certifies the very number it exists to doubt.
    // ---------------------------------------------------------------------------------------

    /** Stands in for a {@code HotspotUnsafe} that never obtained Instrumentation. */
    @SuppressWarnings("unused")
    private static final class EstimateModeOracle {
        private final Instrumentation instrumentation = null;
    }

    /** Stands in for a future jol-core whose sizeOf() branch no longer uses that field. */
    private static final class WitnessLessOracle {
    }

    /** Stands in for a jar where the name survived but the type (and therefore the branch) did not. */
    @SuppressWarnings("unused")
    private static final class WrongTypeWitnessOracle {
        private final String instrumentation = "not an Instrumentation";
    }

    @Test
    @DisplayName("sabotage: a null Instrumentation witness fails the build as estimate mode")
    void estimateModeOracleFailsTheBuild() {
        assertThatThrownBy(() -> requireExactMode(new EstimateModeOracle()))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("ESTIMATE MODE")
                .hasMessageContaining("MUST NOT publish")
                .hasMessageContaining("-Djdk.attach.allowAttachSelf=true");
    }

    @Test
    @DisplayName("sabotage: a missing witness field fails closed, never open")
    void missingWitnessFieldFailsClosed() {
        assertThatThrownBy(() -> requireExactMode(new WitnessLessOracle()))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("FAILED CLOSED")
                .hasMessageContaining(WITNESS_FIELD)
                .hasMessageContaining(WitnessLessOracle.class.getName());
    }

    @Test
    @DisplayName("sabotage: a witness field of the wrong type fails closed")
    void wrongTypeWitnessFieldFailsClosed() {
        assertThatThrownBy(() -> requireExactMode(new WrongTypeWitnessOracle()))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("FAILED CLOSED")
                .hasMessageContaining("is a java.lang.String");
    }
}
