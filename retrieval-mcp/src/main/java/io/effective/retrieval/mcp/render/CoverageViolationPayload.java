package io.effective.retrieval.mcp.render;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 345 (T040/T041, FR-026) — the ONE bounded projection of {@code index.coverage_violation}
 * that both the MCP concise payload and the CLI operational payload render.
 *
 * <h2>Why it is shared rather than written twice</h2>
 *
 * <p>FR-026 requires the two surfaces to use IDENTICAL key names. Two independent map builders satisfy
 * their own tests and drift apart on the first rename, and the drift is invisible until an operator
 * compares two payloads by hand. Building both from this one method makes parity structural: the key
 * names are the {@code details} vocabulary of {@code IndexDiagnosticCodes}, plus {@code code}.
 *
 * <h2>Why it is an ALLOW-LIST and not a copy of {@code details}</h2>
 *
 * <p>{@code Diagnostic.details()} is a free-form map any plugin populates, and it has never reached the
 * wire — so nothing on this path redacts it. The repo's own
 * {@code ValidationSummaryEntrypointTest} indexes a diagnostic whose details carry a secret token and a
 * private key and asserts the served payload contains neither. A generic {@code details} projection
 * would therefore ship a credential leak the first time any plugin put one there. This class copies
 * ONLY the five keys {@code contracts/diagnostic-codes.md} pins for the coverage violation, all of
 * which are produced by {@code CoverageVerdictEvaluator} in core and none of which a plugin can
 * influence. A key added to the violation's {@code details} is invisible here until it is added to
 * {@link #ALLOWED_KEYS} on purpose.
 *
 * <h2>Bounding</h2>
 *
 * <p>Strings are capped at {@value #MAX_STRING}, the extractor roster at {@value #MAX_EXTRACTORS} rows,
 * and each row's path sample at {@value #MAX_SAMPLE_PATHS} — the same limit the census persists, so a
 * well-formed census is never truncated twice and a malformed one still cannot blow the response
 * budget.
 *
 * @since 345
 */
public final class CoverageViolationPayload {

    /** Matches the neighbouring {@code truncate(diagnostic.message(), 512)} bound in the MCP payload. */
    public static final int MAX_STRING = 512;

    /** A tree with more violating extractors than this is a configuration problem, not a report. */
    public static final int MAX_EXTRACTORS = 25;

    /** {@code CoverageCensus.PATH_SAMPLE_LIMIT}; duplicated here so core-runtime stays off this path. */
    public static final int MAX_SAMPLE_PATHS = 25;

    /** The exact {@code details} keys published, in payload order. Nothing else is copied. */
    private static final List<String> ALLOWED_KEYS = List.of(
            IndexDiagnosticCodes.COVERAGE_DETAIL_VIOLATION_KIND,
            IndexDiagnosticCodes.COVERAGE_DETAIL_GENERATION_ARTIFACT_COUNT,
            IndexDiagnosticCodes.COVERAGE_DETAIL_NUMERATOR,
            IndexDiagnosticCodes.COVERAGE_DETAIL_DENOMINATOR,
            IndexDiagnosticCodes.COVERAGE_DETAIL_EXTRACTORS);

    /** The per-extractor row keys published. Same rule: an allow-list, never a copy. */
    private static final List<String> ALLOWED_ROW_KEYS = List.of(
            IndexDiagnosticCodes.COVERAGE_DETAIL_PLUGIN_ID,
            IndexDiagnosticCodes.COVERAGE_DETAIL_MATCHED_FILE_COUNT,
            IndexDiagnosticCodes.COVERAGE_DETAIL_ARTIFACT_COUNT,
            IndexDiagnosticCodes.COVERAGE_DETAIL_RUN_STATUS,
            IndexDiagnosticCodes.COVERAGE_DETAIL_SAMPLE_PATHS);

    private CoverageViolationPayload() {
    }

    /**
     * The generation's coverage VERDICT, projected and bounded — or {@code null} when it has none.
     *
     * <p>Two codes are verdicts, and both must reach the concise wire. {@code index.coverage_violation}
     * is the measured FR-014/FR-015 demotion; {@code index.census_missing} is FR-037's — a run under this
     * feature that dropped its own census. Concise payloads omit {@code diagnostics[]} entirely, so a
     * verdict that is not projected here has NO stable machine-readable code on the surface agents poll:
     * an FR-037 poll showed {@code freshness INVALID} with {@code completeness} and {@code censusSummary}
     * both {@code UNKNOWN} and nothing naming the cause, leaving the two {@code INVALID} kinds to be
     * inferred from {@code UNKNOWN} versus {@code 0.0000}. SC-017 is written for every {@code INVALID}
     * generation, not only the FR-015 kind.
     *
     * <p>The measured verdict WINS when both are somehow present: it carries strictly more information,
     * and the choice is made by scanning for it first rather than by list position, so the projection is
     * not order-dependent on a status assembled from more than one source. The evaluator emits exactly
     * one of the two, so in production only one pass ever matches.
     *
     * <p>{@code index.coverage_empty_extractor} is deliberately NOT here: FR-009 makes it an
     * OBSERVATION a healthy generation can carry several of, and projecting one as the generation's
     * violation would tell every such project it had failed.
     *
     * <p>Null rather than an empty object: FR-026's violation clause is CONDITIONAL, and an empty object
     * would read as "a violation with no details" rather than "no violation". An FR-037 payload is
     * {@code code} alone — there is nothing measured to report, which is exactly what it says.
     */
    public static Map<String, Object> of(List<Diagnostic> diagnostics) {
        if (diagnostics == null) {
            return null;
        }
        Map<String, Object> measured = project(diagnostics, IndexDiagnosticCodes.COVERAGE_VIOLATION);
        return measured != null ? measured : project(diagnostics, IndexDiagnosticCodes.CENSUS_MISSING);
    }

    private static Map<String, Object> project(List<Diagnostic> diagnostics, String code) {
        for (Diagnostic diagnostic : diagnostics) {
            if (diagnostic == null || !code.equals(diagnostic.code())) {
                continue;
            }
            Map<String, Object> details =
                    diagnostic.details() == null ? Map.of() : diagnostic.details();
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("code", diagnostic.code());
            for (String key : ALLOWED_KEYS) {
                if (!details.containsKey(key)) {
                    continue;
                }
                payload.put(key, IndexDiagnosticCodes.COVERAGE_DETAIL_EXTRACTORS.equals(key)
                        ? extractorRows(details.get(key))
                        : scalar(details.get(key)));
            }
            return Collections.unmodifiableMap(payload);
        }
        return null;
    }

    /**
     * The stable human rendering of {@link #of}'s payload, for the CLI's operator-facing status line.
     *
     * <p>Explicit rather than {@code Map.toString()}. The map's iteration order is deterministic only
     * because it happens to be a {@code LinkedHashMap}, so the shape of an operator-facing line was
     * pinned by nothing and would have changed silently with the map type. It is also the one rendering
     * where a null must stay VISIBLE: {@code matchedFileCount} is deliberately null for an
     * undeterminable type domain (FR-013), and a renderer that dropped null-valued keys would turn "we
     * could not determine this" into "we did not look".
     *
     * @return {@code null} for a {@code null} payload, so the caller's "no verdict, no clause" test is
     *         the same test it makes on {@link #of}
     */
    public static String render(Map<String, Object> payload) {
        if (payload == null) {
            return null;
        }
        StringBuilder out = new StringBuilder();
        for (Map.Entry<String, Object> entry : payload.entrySet()) {
            if (!out.isEmpty()) {
                out.append("; ");
            }
            out.append(entry.getKey()).append('=').append(renderValue(entry.getValue()));
        }
        return out.toString();
    }

    private static String renderValue(Object value) {
        if (value instanceof List<?> items) {
            StringBuilder out = new StringBuilder("[");
            for (Object item : items) {
                if (out.length() > 1) {
                    // Extractor ROWS are separated by " | " and a row's own fields by ", ", so a
                    // two-extractor roster cannot be misread as one row with twice the fields.
                    out.append(item instanceof Map<?, ?> ? " | " : ", ");
                }
                out.append(item instanceof Map<?, ?> row ? renderRow(row) : String.valueOf(item));
            }
            return out.append(']').toString();
        }
        return String.valueOf(value);
    }

    private static String renderRow(Map<?, ?> row) {
        StringBuilder out = new StringBuilder();
        for (Map.Entry<?, ?> entry : row.entrySet()) {
            if (!out.isEmpty()) {
                out.append(", ");
            }
            out.append(entry.getKey()).append('=').append(renderValue(entry.getValue()));
        }
        return out.toString();
    }

    private static List<Object> extractorRows(Object raw) {
        if (!(raw instanceof List<?> rows)) {
            return List.of();
        }
        List<Object> bounded = new ArrayList<>();
        for (Object row : rows.subList(0, Math.min(rows.size(), MAX_EXTRACTORS))) {
            if (!(row instanceof Map<?, ?> map)) {
                continue;
            }
            Map<String, Object> boundedRow = new LinkedHashMap<>();
            for (String key : ALLOWED_ROW_KEYS) {
                if (!map.containsKey(key)) {
                    continue;
                }
                Object value = map.get(key);
                boundedRow.put(key, IndexDiagnosticCodes.COVERAGE_DETAIL_SAMPLE_PATHS.equals(key)
                        ? samplePaths(value)
                        : scalar(value));
            }
            // unmodifiableMap, not Map.copyOf: an extractor row's matchedFileCount is deliberately NULL
            // for an undeterminable domain (FR-013), and Map.copyOf rejects null values.
            bounded.add(Collections.unmodifiableMap(boundedRow));
        }
        return Collections.unmodifiableList(bounded);
    }

    private static List<String> samplePaths(Object raw) {
        if (!(raw instanceof List<?> paths)) {
            return List.of();
        }
        List<String> bounded = new ArrayList<>();
        for (Object path : paths.subList(0, Math.min(paths.size(), MAX_SAMPLE_PATHS))) {
            bounded.add(truncate(String.valueOf(path)));
        }
        return Collections.unmodifiableList(bounded);
    }

    private static Object scalar(Object value) {
        return value instanceof String text ? truncate(text) : value;
    }

    private static String truncate(String value) {
        if (value == null) {
            return null;
        }
        return value.length() <= MAX_STRING ? value : value.substring(0, MAX_STRING);
    }
}
