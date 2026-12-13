package io.effective.retrieval.javaparse;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.logging.Logger;

/**
 * Feature 484: the run's parse cache. Admission is first-fit, without eviction.
 *
 * <p>Indexing is plugin-major: about a dozen extractors each walk every Java file in turn. An LRU
 * smaller than the file set therefore never hits, because a sequential scan evicts every unit before
 * the next pass reaches it. Feature 347's 512-entry LRU, plus its wipe before every file of 64 KiB or
 * more, gave the second through last plugins about zero hits on any real project.
 *
 * <p>This cache admits a successfully parsed unit while both of these hold:
 * <ul>
 *   <li>its source bytes fit the remaining byte budget (FR-005);</li>
 *   <li>the optional entry cap (FR-007) is not reached.</li>
 * </ul>
 * It keeps every admitted unit until the run-state release. A unit that does not fit is returned to
 * its caller and not retained, and a later, smaller file can still be admitted. Parse failures are
 * never admitted. Size-refusal markers are always recorded and count toward neither limit (FR-001).
 *
 * <p>The counters live here, on the shared slot object, rather than on {@link ParseService}, which
 * is rebuilt on every {@code forRun}. {@link #release()} is the slot's release action. It empties the
 * map itself, because a supplied release action replaces core's generic clear, and a live service
 * still aliases this map (347 FR-016). It then writes the FR-009a receipt at FINE.
 *
 * <p><b>Budget and pressure release (research R12).</b> The budget is a share of the heap left free
 * when this cache is created, read once from the run's {@link HeapProbe}. If the probe then reports a
 * full collection, the next parse request (a hit, a refusal answer or a backend parse) removes every
 * resident successful unit, keeps the refusal markers, and closes admission for the rest of the run
 * (FR-005b, 2026-11-22 clarification). Output cannot change: a removed
 * unit is re-parsed in the same comment mode on its next request.
 *
 * <p>Not thread-safe. The coordinator's extractor loops are sequential (see {@link ParseService}).
 * The probe's reads are MXBean calls and are safe from this thread.
 */
final class AdmissionParsedUnitCache extends LinkedHashMap<String, ParsedUnit> {

    /** The plugin's JDK logger. Silent by default; FINE is enabled only for measurement runs. */
    static final Logger LOG = Logger.getLogger(ParseService.class.getName());

    private final long budgetSourceBytes;
    private final int entryCap;
    private final long occupiedHeapBytes;
    private final HeapProbe probe;
    private final long fullCollectionsBaseline;
    private boolean pressureReleased;
    private long releasedUnits;
    private long admittedUnits;
    private long admittedSourceBytes;
    private long requests;
    private long hits;
    private long backendParses;
    private long refusalAnswers;
    private long notAdmitted;
    private long failures;
    private boolean released;

    /** A cache without a pressure release: occupancy 0, no probe. */
    AdmissionParsedUnitCache(long budgetSourceBytes, int entryCap) {
        this(budgetSourceBytes, entryCap, 0, null);
    }

    /**
     * @param budgetSourceBytes the effective budget, already derived from {@code occupiedHeapBytes}
     * @param occupiedHeapBytes the occupancy reading the budget came from, for the receipt
     * @param probe the run's probe; its full-collection count is read now as the baseline. {@code null}
     *     or a count below 0 leaves the pressure release inactive.
     */
    AdmissionParsedUnitCache(long budgetSourceBytes, int entryCap, long occupiedHeapBytes, HeapProbe probe) {
        super(16, 0.75f, false);
        this.budgetSourceBytes = Math.max(0, budgetSourceBytes);
        this.entryCap = Math.max(0, entryCap);
        this.occupiedHeapBytes = Math.max(0, occupiedHeapBytes);
        this.probe = probe;
        this.fullCollectionsBaseline = probe == null ? -1 : probe.fullCollections();
    }

    /** A request answered by a resident successful unit. */
    void countHit() {
        requests++;
        hits++;
    }

    /** A request answered by a size-refusal marker, existing or created by this request. */
    void countRefusalAnswer() {
        requests++;
        refusalAnswers++;
    }

    /** A request handed to the parser. Counted before the parse, which may still throw. */
    void countBackendParse() {
        requests++;
        backendParses++;
    }

    /**
     * Settles a backend parse's result. A failure is counted as a failure and never offered for
     * admission. A success that does not fit is counted as not admitted. The {@code else} is
     * load-bearing: without it a failure would count twice, and {@code failures + notAdmitted} could
     * exceed {@code backendParses}.
     */
    void settle(String key, ParsedUnit unit, long sourceBytes) {
        checkPressure();
        if (!unit.success()) {
            failures++;
        } else if (!admit(key, unit, sourceBytes)) {
            notAdmitted++;
        }
    }

    /**
     * FR-005b: the first time the probe's full-collection count is above the baseline, remove every
     * resident successful unit and close admission. Refusal markers stay, so a refused file is still
     * never parsed and its once-per-path INFO is not repeated. Fires at most once per run. Called at
     * the start of every request ({@link ParseService#parse}), so a run whose last full collection
     * comes after its last backend parse still releases, and again in {@link #settle} before
     * admission.
     */
    void checkPressure() {
        if (pressureReleased || released || fullCollectionsBaseline < 0) {
            return;
        }
        if (probe.fullCollections() <= fullCollectionsBaseline) {
            return;
        }
        long removed = 0;
        for (Iterator<ParsedUnit> it = values().iterator(); it.hasNext(); ) {
            if (it.next().success()) {
                it.remove();
                removed++;
            }
        }
        releasedUnits = removed;
        pressureReleased = true;
    }

    /** First-fit admission (FR-001). Returns whether {@code unit} is now resident. */
    boolean admit(String key, ParsedUnit unit, long sourceBytes) {
        if (released || pressureReleased || !unit.success()) {
            return false;
        }
        if (entryCap > 0 && admittedUnits >= entryCap) {
            return false;
        }
        // A zero budget (FR-005c cutoff, or occupancy at the heap) admits nothing, an empty file
        // included: 0 + 0 > 0 is false.
        if (budgetSourceBytes <= 0 || admittedSourceBytes + sourceBytes > budgetSourceBytes) {
            return false;
        }
        put(key, unit);
        admittedUnits++;
        admittedSourceBytes += sourceBytes;
        return true;
    }

    /** Records a size-refusal marker. Markers count toward neither the budget nor the cap. */
    void recordRefusal(String key, ParsedUnit marker) {
        if (!released) {
            put(key, marker);
        }
    }

    @Override
    protected boolean removeEldestEntry(Map.Entry<String, ParsedUnit> eldest) {
        return false;
    }

    /**
     * The slot's release action. In order: take the receipt, empty the map, refuse further
     * admission, then log the receipt. The map is emptied before logging so that a logging failure
     * cannot leave units pinned. A second call is a no-op.
     */
    void release() {
        if (released) {
            return;
        }
        String receipt = receipt();
        clear();
        released = true;
        LOG.fine(receipt);
    }

    /** The FR-009a receipt line ({@code contracts/parse-cache-receipt.md}). */
    String receipt() {
        return "java-parse parse-cache receipt: requests=" + requests
                + " hits=" + hits
                + " backendParses=" + backendParses
                + " refusalAnswers=" + refusalAnswers
                + " admittedUnits=" + admittedUnits
                + " admittedSourceBytes=" + admittedSourceBytes
                + " notAdmitted=" + notAdmitted
                + " failures=" + failures
                + " budgetSourceBytes=" + budgetSourceBytes
                + " entryCap=" + entryCap
                + " occupiedHeapBytes=" + occupiedHeapBytes
                + " pressureReleases=" + (pressureReleased ? 1 : 0)
                + " releasedUnits=" + releasedUnits;
    }

    long budgetSourceBytes() {
        return budgetSourceBytes;
    }

    int entryCap() {
        return entryCap;
    }

    long admittedUnits() {
        return admittedUnits;
    }

    long admittedSourceBytes() {
        return admittedSourceBytes;
    }

    long requests() {
        return requests;
    }

    long hits() {
        return hits;
    }

    long backendParses() {
        return backendParses;
    }

    long refusalAnswers() {
        return refusalAnswers;
    }

    long notAdmitted() {
        return notAdmitted;
    }

    long failures() {
        return failures;
    }

    boolean released() {
        return released;
    }

    long occupiedHeapBytes() {
        return occupiedHeapBytes;
    }

    long pressureReleases() {
        return pressureReleased ? 1 : 0;
    }

    long releasedUnits() {
        return releasedUnits;
    }
}
