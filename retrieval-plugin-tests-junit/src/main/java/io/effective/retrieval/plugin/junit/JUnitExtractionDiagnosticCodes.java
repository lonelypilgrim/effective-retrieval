package io.effective.retrieval.plugin.junit;

import io.effective.retrieval.core.api.model.ProfileDiagnosticCodes;

/**
 * Feature 103 — diagnostic codes the tests-junit artifact extractor can emit. The fallback/missing
 * codes REUSE the shared core-owned {@code profile.*} namespace (same as java-source/spring/jpa); the
 * "configured roots produced zero tests" code is plugin-owned in the {@code tests.*} namespace, since
 * {@link ProfileDiagnosticCodes} is closed and plugins may not extend it. The pre-existing
 * {@code tests.production_target_unresolved} (emitted by the link extractor) is declared on the
 * descriptor alongside these.
 */
public final class JUnitExtractionDiagnosticCodes {

    /** No {@code java.test} roots configured; the conventional {@code src/test/java} was used. */
    public static final String SOURCE_ROOT_FALLBACK = ProfileDiagnosticCodes.SOURCE_ROOT_FALLBACK;

    /** A configured {@code java.test} root is absent on disk or escapes the project root; skipped. */
    public static final String SOURCE_ROOT_MISSING = ProfileDiagnosticCodes.SOURCE_ROOT_MISSING;

    /** Configured {@code java.test} roots collectively produced zero {@code test.junit.method}. */
    public static final String TEST_ROOTS_EMPTY = "tests.test_roots_empty";

    /**
     * Feature 219 — a test source file could not be parsed (syntax error or read failure) at the
     * configured language level; the file is skipped and the remaining files still produce artifacts.
     */
    public static final String PARSE_FAILED = "tests.parse_failed";

    /**
     * Feature 259 lane (a) — the plugin detected a test-shaped class (a configured test-base suffix) whose
     * base class could not be resolved in the indexed roots, so some inherited test→code links may be
     * missing. This is the GENERIC recall-incompleteness marker the core caveat
     * ({@code test_coverage.recall_lower_bound}) matches on by suffix — it carries NO framework name in the
     * core matching path (Principle I / FR-018).
     */
    public static final String RECALL_INCOMPLETE = "tests.recall_incomplete";

    private JUnitExtractionDiagnosticCodes() {
    }
}
