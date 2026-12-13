package io.effective.retrieval.javaparse;

/**
 * Feature 241: stable diagnostic codes emitted by the parse seam (contracts/parse-service.md,
 * contracts/diagnostics.md). Codes are additive (contract-change ledger #4) and machine-readable.
 */
public final class JavaParseDiagnosticCodes {

    /** INFO: the resolved Java language level + the signal it came from (FR-001). */
    public static final String LANGUAGE_LEVEL = "java.parse.language-level";

    /** WARN: the level came from the running-JDK fallback and may over-accept syntax (FR-020). */
    public static final String LANGUAGE_LEVEL_HOST_FALLBACK = "java.parse.language-level.host-fallback";

    /** WARN: a requested/derived level is unsupported by the backend; defensive fallback applied (FR-019). */
    public static final String UNSUPPORTED_LANGUAGE_LEVEL = "java.parse.unsupported_language_level";

    /**
     * INFO: the run's parse-cache configuration (feature 484): first-fit admission without eviction,
     * the derived source-byte budget, the heap share, retained bytes per source byte, and the entry
     * cap. Configuration only; the run's counts are in the FINE release receipt.
     */
    public static final String PARSE_CACHE = "java.parse.parse-cache";

    /** INFO: a source file exceeded the parse size cap and was not handed to JavaParser. */
    public static final String FILE_TOO_LARGE = "java.parse.file-too-large";

    /**
     * Feature 379 (US4): one run-level INFO receipt per run stating what the parse cap cost, with
     * {@code capBytes}, {@code capEnabled}, {@code refusedCount} and {@code refusedBytes}. Present on
     * every run, including runs that refused nothing and runs with the cap disabled.
     */
    public static final String FILE_TOO_LARGE_SUMMARY = "java.parse.file-too-large.summary";

    /** WARN: a profile requested a backend other than {@code javaparser} (FR-015). */
    public static final String UNSUPPORTED_BACKEND = "java.parse.unsupported_backend";

    /** WARN: a {@code java-parse} settings key was malformed/wrong-typed; the key fell back to default (FR-012). */
    public static final String MALFORMED_SETTINGS = "java.parse.malformed_settings";

    /** INFO: the ASM bytecode enricher is active for the run (FR-011/FR-014). */
    public static final String ASM_ENABLED = "java.parse.asm.enabled";

    /** INFO: the ASM enricher did not run; {@code details.reason} explains why (FR-011/FR-014). */
    public static final String ASM_SKIPPED = "java.parse.asm.skipped";

    /** INFO: the same class FQN exists in multiple bytecode roots; precedence chose one (FR-018). */
    public static final String ASM_ROOT_COLLISION = "java.parse.asm.root-collision";

    /**
     * INFO (347 FR-028a): a bytecode root held versioned {@code META-INF/versions/N/} class entries
     * that were NOT catalogued. Before 347 the eager index read them, so a versioned variant could
     * shadow — or collide with — its base class. Cataloguing skips them, which is the better answer
     * (the base class is what a source-level graph means) but it IS a change in enriched supertype
     * facts on a multi-release jar, and this feature's whole rule is that no such change is silent.
     */
    public static final String ASM_MULTI_RELEASE_SKIPPED = "java.parse.asm.multi-release-skipped";

    /** INFO: bytecode-root/class discovery hit its bound and ignored the excess (FR-018). */
    public static final String ASM_ROOTS_CAPPED = "java.parse.asm.roots-capped";

    /** WARN: a source file is newer than its compiled {@code .class}; bytecode facts may be stale (FR-008). */
    public static final String ASM_STALE = "java.parse.asm.stale";

    /** INFO: a symbol-solver resolution was satisfied only by host (running-JDK) reflection (FR-010b). */
    public static final String SYMBOL_SOLVER_RUNTIME_JDK_ONLY = "java.parse.symbol-solver.runtime-jdk-only";

    /** INFO (242 FR-020): a caller's invoke bucket has &gt;1 distinct target; no bytecode retarget. */
    public static final String CALL_AMBIGUOUS = "java.parse.call.ambiguous";

    /** INFO (242 FR-009): the caller class's bytecode is stale; bytecode call resolution skipped. */
    public static final String CALL_BYTECODE_SKIPPED = "java.parse.call.bytecode-skipped";

    // Feature 302 (FR-010): why line anchoring did NOT decide an ambiguous call bucket. Present on
    // EVERY emission of CALL_AMBIGUOUS and on NO other diagnostic — in particular not on the
    // method-reference (245) or lambda-body (246) diagnostics, which this feature fences out (FR-009).

    /** Detail key carrying one of the four exhaustive {@code LINE_ANCHORING_*} values below. */
    public static final String LINE_ANCHORING = "lineAnchoring";

    /** The query carried no source range, or the range was malformed. */
    public static final String LINE_ANCHORING_NO_QUERY_POSITION = "no-query-position";

    /** A range was supplied, but no invoke in the bucket carries a line (e.g. compiled {@code -g:none}). */
    public static final String LINE_ANCHORING_UNAVAILABLE = "unavailable";

    /** A range was supplied and lines exist, but none falls inside it. */
    public static final String LINE_ANCHORING_NO_INVOKE_IN_RANGE = "no-invoke-in-range";

    /** A range was supplied and two or more DISTINCT targets fall inside it. */
    public static final String LINE_ANCHORING_NOT_UNIQUE = "not-unique";

    // Feature 260 (FR-013): external-dependency-root admission codes, in the plugin-owned
    // `java-parse.*` namespace (hyphenated namespace segment, NOT the closed io/profile/xml namespaces;
    // distinct from the legacy dotted `java.parse.*` codes above).

    /** WARN (260 FR-003): a dependency-jar/bytecode-root candidate was denied (outside every gate). */
    public static final String EXTERNAL_ROOT_DENIED = "java-parse.external_root_denied";

    /** WARN (260 FR-002/008): a declared external root was rejected; {@code reason} explains why. */
    public static final String EXTERNAL_ROOT_UNUSABLE = "java-parse.external_root_unusable";

    /** INFO (260 FR-009): bounded summary of declared-root admission (admitted/dropped/jarsResolved). */
    public static final String EXTERNAL_ROOTS_SUMMARY = "java-parse.external_roots_summary";

    /** INFO (260 FR-010): residual external-target dangling links + the recovery declaration. */
    public static final String EXTERNAL_TARGETS_UNRESOLVED = "java-parse.external_targets_unresolved";

    /** INFO (286 FR-004): an auto-detected compiled-output root was admitted by the guard and indexed. */
    public static final String COMPILED_ROOT_AUTODETECTED = "java-parse.compiled_root_autodetected";

    /**
     * INFO (315 FR-007): bounded summary of the in-tree dependency jars auto-discovery admitted. The
     * jar lane was previously silent while the compiled-output DIRECTORY lane emitted
     * {@link #COMPILED_ROOT_AUTODETECTED} per root, so nothing in the stream distinguished "no jars
     * were found" from "jars were found and admitted". Emitted at most once per run, and never with a
     * zero count — absence stays absence.
     */
    public static final String DEPENDENCY_JARS_AUTODETECTED = "java-parse.dependency_jars_autodetected";

    /** The producer id stamped on parse-seam diagnostics. */
    public static final String PRODUCER = "java-parse";

    private JavaParseDiagnosticCodes() {
    }
}
