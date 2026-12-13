package io.effective.retrieval.core.api.model;

import java.util.List;

/**
 * Feature 149: closed diagnostic-code namespace for the {@code get_code_fragment} tool (the
 * {@code fragment.*} family). Owned by the fragment service — NOT a plugin (no plugin is involved)
 * and NOT {@code source.*} (that namespace is source-content search). Lives in core-api so both
 * {@code retrieval-core-runtime} (the service) and {@code retrieval-mcp}/{@code retrieval-cli}
 * (the tool/command) reference the same constants.
 *
 * <p>Producer for all fragment diagnostics is {@link #PRODUCER} ({@code "get-code-fragment"}).
 *
 * @since 149
 */
public final class FragmentDiagnosticCodes {

    /** ERROR: no artifact found in the active index for the given {@code artifactId}. */
    public static final String ARTIFACT_NOT_FOUND = "fragment.artifact_not_found";

    /** ERROR: the supplied {@code evidenceIndex} is negative or {@code >= evidence().size()}. */
    public static final String EVIDENCE_INDEX_OUT_OF_RANGE = "fragment.evidence_index_out_of_range";

    /**
     * ERROR: the chosen evidence yields no usable path (the {@code SourceLocationDeriver} result is
     * {@code UNKNOWN}/{@code NONE}). Never emitted via empty-evidence check — {@link Artifact} forbids
     * empty evidence ({@code evidence().isEmpty()} is always {@code false}).
     */
    public static final String NO_LOCATION = "fragment.no_location";

    /** ERROR: the resolved source file is missing on disk (deleted/moved since the index was built). */
    public static final String FILE_NOT_FOUND = "fragment.file_not_found";

    /** ERROR: the resolved source file is binary (not UTF-8 text). */
    public static final String UNREADABLE = "fragment.unreadable";

    /**
     * ERROR: the resolved file path escapes the bound project root (symlink/path-traversal rejection).
     * Uses a DEDICATED code rather than reusing {@link #FILE_NOT_FOUND} — the input is an
     * {@code artifactId}, not a user-supplied path, so there is no existence-leak surface.
     */
    public static final String UNSAFE_PATH = "fragment.unsafe_path";

    /**
     * WARN (success): the stored line range is now past EOF (file shrank since the index was built).
     * The response still carries content (clamped to the end of the file); this code is a warning on a
     * successful result, not an error-only outcome.
     */
    public static final String RANGE_OUT_OF_BOUNDS = "fragment.range_out_of_bounds";

    /** Producer name carried by every fragment diagnostic. */
    public static final String PRODUCER = "get-code-fragment";

    private static final List<String> ALL = List.of(
            ARTIFACT_NOT_FOUND,
            EVIDENCE_INDEX_OUT_OF_RANGE,
            NO_LOCATION,
            FILE_NOT_FOUND,
            UNREADABLE,
            UNSAFE_PATH,
            RANGE_OUT_OF_BOUNDS
    );

    private FragmentDiagnosticCodes() {
        throw new UnsupportedOperationException("FragmentDiagnosticCodes is a utility class");
    }

    /**
     * Returns an immutable list of all 7 {@code fragment.*} codes in declaration order.
     *
     * @return all fragment diagnostic codes
     */
    public static List<String> all() {
        return ALL;
    }
}
