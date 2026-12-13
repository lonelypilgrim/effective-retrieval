package io.effective.retrieval.javaparse;

import com.github.javaparser.ParserConfiguration.LanguageLevel;
import io.effective.retrieval.core.api.plugin.ParseRunState;
import java.util.Objects;

/**
 * Feature 241 (data-model): the resolved parse configuration for an indexing run — the chosen
 * {@link LanguageLevel}, the {@link LanguageLevelSource} signal it came from, and the per-run
 * {@link ParseRunState} handle that backs the single-parse cache. The cache key is
 * {@code absolute path + resolvedLevel} (see {@link ParseService}).
 *
 * <p>The JavaParser {@link LanguageLevel} is internal to {@code retrieval-java-parse}; it never
 * crosses back into core or out to extractor callers except through this library.
 */
public final class ParseContext {

    private final LanguageLevel resolvedLevel;
    private final LanguageLevelSource source;
    private final ParseRunState runState;
    private final int parseCacheMaxEntries;
    private final long parseUncacheMinBytes;
    private final long parseMaxFileBytes;
    private final double parseCacheHeapShare;
    private final long maxHeapBytes;
    private final long budgetCeilingSourceBytes;
    private final boolean pressureReleaseAvailable;
    private final AstCompaction compaction;
    private final int retainedBytesPerSourceByte;

    public ParseContext(LanguageLevel resolvedLevel, LanguageLevelSource source, ParseRunState runState) {
        this(resolvedLevel, source, runState, JavaParseSettings.DEFAULT_PARSE_CACHE_MAX_ENTRIES);
    }

    public ParseContext(LanguageLevel resolvedLevel, LanguageLevelSource source, ParseRunState runState,
            int parseCacheMaxEntries) {
        this(resolvedLevel, source, runState, parseCacheMaxEntries,
                JavaParseSettings.DEFAULT_PARSE_UNCACHE_MIN_BYTES,
                JavaParseSettings.DEFAULT_PARSE_MAX_FILE_BYTES);
    }

    public ParseContext(LanguageLevel resolvedLevel, LanguageLevelSource source, ParseRunState runState,
            int parseCacheMaxEntries, long parseUncacheMinBytes, long parseMaxFileBytes) {
        this(resolvedLevel, source, runState, parseCacheMaxEntries, parseUncacheMinBytes, parseMaxFileBytes,
                JavaParseSettings.DEFAULT_PARSE_CACHE_HEAP_SHARE, Runtime.getRuntime().maxMemory());
    }

    /**
     * Feature 484: as the full constructor, with this process's compactor
     * ({@link AstCompaction#forProcess()}).
     */
    public ParseContext(LanguageLevel resolvedLevel, LanguageLevelSource source, ParseRunState runState,
            int parseCacheMaxEntries, long parseUncacheMinBytes, long parseMaxFileBytes,
            double parseCacheHeapShare, long maxHeapBytes, boolean pressureReleaseAvailable) {
        this(resolvedLevel, source, runState, parseCacheMaxEntries, parseUncacheMinBytes, parseMaxFileBytes,
                parseCacheHeapShare, maxHeapBytes, pressureReleaseAvailable, AstCompaction.forProcess());
    }

    /** Feature 484: as the full constructor, with the pressure release not announced. */
    public ParseContext(LanguageLevel resolvedLevel, LanguageLevelSource source, ParseRunState runState,
            int parseCacheMaxEntries, long parseUncacheMinBytes, long parseMaxFileBytes,
            double parseCacheHeapShare, long maxHeapBytes) {
        this(resolvedLevel, source, runState, parseCacheMaxEntries, parseUncacheMinBytes, parseMaxFileBytes,
                parseCacheHeapShare, maxHeapBytes, false);
    }

    /**
     * Feature 484: the full constructor. The budget ceiling is derived here, once, from the maximum
     * heap alone, so the INFO record is the same for identical runs:
     * {@code floor(maxHeapBytes × parseCacheHeapShare ÷ retainedBytesPerSourceByte())}. Feature 486:
     * {@code compaction} is the run's compactor; the ratio follows its mode, and every parse service
     * of the run builds its backend from it (research R5).
     * The cache's effective budget is {@link #budgetFor(long)} at the occupancy read when the cache is
     * created (research R12). {@code pressureReleaseAvailable} says whether the run's heap probe
     * reports full collections (FR-005b), for the INFO record.
     *
     * @throws IllegalArgumentException when {@code maxHeapBytes} is not positive, or the share is
     *     outside {@code (0, 0.9]}. Both are caller errors: operator input is validated, with a WARN
     *     and the default, by {@link JavaParseSettings}.
     */
    ParseContext(LanguageLevel resolvedLevel, LanguageLevelSource source, ParseRunState runState,
            int parseCacheMaxEntries, long parseUncacheMinBytes, long parseMaxFileBytes,
            double parseCacheHeapShare, long maxHeapBytes, boolean pressureReleaseAvailable,
            AstCompaction compaction) {
        if (maxHeapBytes <= 0) {
            throw new IllegalArgumentException("maxHeapBytes must be positive: " + maxHeapBytes);
        }
        if (!(parseCacheHeapShare > 0 && parseCacheHeapShare <= JavaParseSettings.MAX_PARSE_CACHE_HEAP_SHARE)) {
            throw new IllegalArgumentException("parseCacheHeapShare must be in (0, "
                    + JavaParseSettings.MAX_PARSE_CACHE_HEAP_SHARE + "]: " + parseCacheHeapShare);
        }
        this.parseCacheHeapShare = parseCacheHeapShare;
        this.maxHeapBytes = maxHeapBytes;
        this.pressureReleaseAvailable = pressureReleaseAvailable;
        this.compaction = Objects.requireNonNull(compaction, "compaction");
        this.retainedBytesPerSourceByte = ParseService.retainedBytesPerSourceByte(compaction.mode());
        this.budgetCeilingSourceBytes = budgetFor(0);
        this.parseUncacheMinBytes = Math.max(0, parseUncacheMinBytes);
        this.parseMaxFileBytes = Math.max(0, parseMaxFileBytes);
        this.resolvedLevel = Objects.requireNonNull(resolvedLevel, "resolvedLevel");
        this.source = Objects.requireNonNull(source, "source");
        this.runState = Objects.requireNonNull(runState, "runState");
        this.parseCacheMaxEntries = Math.max(0, parseCacheMaxEntries);
    }

    public LanguageLevel resolvedLevel() {
        return resolvedLevel;
    }

    public LanguageLevelSource source() {
        return source;
    }

    public ParseRunState runState() {
        return runState;
    }

    /**
     * Feature 484: the cap on admitted units for this run ({@code 0} = no entry cap; the byte budget
     * always applies). Nothing is ever evicted.
     */
    public int parseCacheMaxEntries() {
        return parseCacheMaxEntries;
    }

    /** Feature 484: the share of {@link #maxHeapBytes()} the cache budget is derived from. */
    public double parseCacheHeapShare() {
        return parseCacheHeapShare;
    }

    /** Feature 484: the maximum heap the budget was derived from (the running JVM's, unless injected). */
    public long maxHeapBytes() {
        return maxHeapBytes;
    }

    /**
     * Feature 484: the most source bytes the cache may ever hold resident this run: the budget at
     * occupancy 0. This is what the INFO record carries (FR-009).
     */
    public long budgetCeilingSourceBytes() {
        return budgetCeilingSourceBytes;
    }

    /**
     * Feature 484, research R12 (FR-005): the budget over the heap left free,
     * {@code floor(max(0, maxHeapBytes − occupiedHeapBytes) × share ÷ retainedBytesPerSourceByte())}.
     * Occupancy at or above the maximum heap, or negative, gives 0 and the ceiling respectively.
     * FR-005c: occupancy above {@link ParseService#OCCUPANCY_CUTOFF_SHARE} of the maximum heap gives 0;
     * exactly that share still gets the formula.
     */
    public long budgetFor(long occupiedHeapBytes) {
        if (occupiedHeapBytes > maxHeapBytes * ParseService.OCCUPANCY_CUTOFF_SHARE) {
            return 0;
        }
        long free = Math.max(0, maxHeapBytes - Math.max(0, occupiedHeapBytes));
        return (long) Math.floor(free * parseCacheHeapShare / retainedBytesPerSourceByte);
    }

    /** Feature 486: the run's compactor, fixed when the context was resolved. */
    AstCompaction compaction() {
        return compaction;
    }

    /**
     * Feature 486 (research R5): retained heap bytes per source byte for this run's trees, by the
     * compaction mode: {@link ParseService#RETAINED_BYTES_PER_SOURCE_BYTE_COMPACTED} or
     * {@link ParseService#RETAINED_BYTES_PER_SOURCE_BYTE_UNCOMPACTED}.
     */
    public int retainedBytesPerSourceByte() {
        return retainedBytesPerSourceByte;
    }

    /** Feature 484 (FR-005b): whether the run's heap probe reports full collections. */
    public boolean pressureReleaseAvailable() {
        return pressureReleaseAvailable;
    }

    /**
     * The comment-attribution threshold (feature 484 narrowed it from 347's uncache rule; the key's
     * name is historical). Files at or above it are parsed without comment attribution. {@code 0}
     * attributes comments on every file. It has no effect on caching.
     */
    public long parseUncacheMinBytes() {
        return parseUncacheMinBytes;
    }

    /** Size at or above which a file is not parsed at all. {@code 0} means never refuse. */
    public long parseMaxFileBytes() {
        return parseMaxFileBytes;
    }
}
