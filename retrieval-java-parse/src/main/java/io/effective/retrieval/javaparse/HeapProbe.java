package io.effective.retrieval.javaparse;

/**
 * Feature 484, research R12 (FR-005a, FR-005b, FR-010a): the heap readings the parse cache depends
 * on. Production uses {@link #runtime()}; tests inject their own readings, so budgets and pressure
 * releases are exact on any test JVM and collector.
 */
public interface HeapProbe {

    /** The maximum heap the budget is derived from. Must be positive. */
    long maxHeapBytes();

    /** Heap occupied now: the current usage of the tenured pools (FR-005a). */
    long occupiedHeapBytes();

    /**
     * The number of stop-the-world full collections so far, or {@code -1} when the running collector
     * reports none, which leaves the pressure release inactive (FR-005b).
     */
    long fullCollections();

    /** The running JVM's readings. */
    static HeapProbe runtime() {
        return RuntimeHeapProbe.INSTANCE;
    }

    /** A fixed maximum heap, nothing occupied, and no full-collection signal. */
    static HeapProbe fixed(long maxHeapBytes) {
        return new HeapProbe() {
            @Override
            public long maxHeapBytes() {
                return maxHeapBytes;
            }

            @Override
            public long occupiedHeapBytes() {
                return 0;
            }

            @Override
            public long fullCollections() {
                return -1;
            }
        };
    }
}
