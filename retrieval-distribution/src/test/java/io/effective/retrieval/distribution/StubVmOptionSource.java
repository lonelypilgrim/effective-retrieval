package io.effective.retrieval.distribution;

import io.effective.retrieval.distribution.JvmMemoryGate.Observation;
import io.effective.retrieval.distribution.JvmMemoryGate.State;
import java.util.HashMap;
import java.util.Map;

/**
 * Feature 368 — the injected {@link VmOptionSource} every in-process test drives.
 *
 * <p>{@code VmOptionSource.platform()} is FORBIDDEN in in-process tests (G4.1): Surefire's
 * {@code argLine} carries no {@code -Xmx}, so a harness reading the real JVM inherits the host's
 * ergonomic heap and User Story 3 scenario 1's "exactly one advisory line per absent flag" gains a heap
 * line on a small host. FR-003 made the source injectable precisely so that count stays exact instead of
 * being relaxed — the stronger of the two available answers.
 */
final class StubVmOptionSource implements VmOptionSource {

    private final Map<String, Observation> observations = new HashMap<>();
    private long runtimeMaxMemoryBytes = 17_179_869_184L;
    private RuntimeException runtimeFailure;
    private Error errorFailure;

    static StubVmOptionSource withHeap(long maxHeapBytes, String origin) {
        StubVmOptionSource stub = new StubVmOptionSource();
        stub.present(JvmMemoryGate.OPTION_MAX_HEAP_SIZE, String.valueOf(maxHeapBytes), origin);
        stub.present(JvmMemoryGate.OPTION_MAX_RAM_PERCENTAGE, "25.0", "DEFAULT");
        return stub;
    }

    StubVmOptionSource present(String name, String value, String origin) {
        observations.put(name, new Observation(name, State.PRESENT, value, origin));
        return this;
    }

    StubVmOptionSource absent(String name) {
        observations.put(name, new Observation(name, State.ABSENT, null, null));
        return this;
    }

    StubVmOptionSource unknown(String name) {
        observations.put(name, new Observation(name, State.UNKNOWN, null, null));
        return this;
    }

    StubVmOptionSource flagsOff() {
        return present(JvmMemoryGate.FLAG_COMPACT_OBJECT_HEADERS, "false", "DEFAULT")
                .present(JvmMemoryGate.FLAG_STRING_DEDUPLICATION, "false", "DEFAULT");
    }

    StubVmOptionSource flagsOn() {
        return present(JvmMemoryGate.FLAG_COMPACT_OBJECT_HEADERS, "true", "VM_CREATION")
                .present(JvmMemoryGate.FLAG_STRING_DEDUPLICATION, "true", "VM_CREATION");
    }

    /** SC-013(b): the source throws something that is NOT IllegalArgumentException. */
    StubVmOptionSource throwing(RuntimeException failure) {
        this.runtimeFailure = failure;
        return this;
    }

    /** SC-013(c): and the Error arm, which a `catch (Exception)` would miss entirely. */
    StubVmOptionSource throwing(Error failure) {
        this.errorFailure = failure;
        return this;
    }

    @Override
    public Observation get(String name) {
        if (runtimeFailure != null) {
            throw runtimeFailure;
        }
        if (errorFailure != null) {
            throw errorFailure;
        }
        return observations.getOrDefault(name, new Observation(name, State.UNKNOWN, null, null));
    }

    @Override
    public long runtimeMaxMemoryBytes() {
        return runtimeMaxMemoryBytes;
    }

    StubVmOptionSource runtimeMaxMemory(long bytes) {
        this.runtimeMaxMemoryBytes = bytes;
        return this;
    }
}
