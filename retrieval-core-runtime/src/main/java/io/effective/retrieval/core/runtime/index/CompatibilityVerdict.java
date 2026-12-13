package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Feature 174 (FR-002/FR-003/R2, data-model): the deterministic compatibility verdict — a pure comparison
 * of the current-build expected fingerprint against the stored fingerprint.
 *
 * <p>The verdict keys ONLY on the two version dimensions ({@code engineIndexSchemaVersion} +
 * {@code luceneMajorMinor}); {@code producerBuild} is a provenance detail and is NEVER a verdict input — so
 * a same-build re-package (or a null reactor {@code Implementation-Version}) cannot cause a false
 * INCOMPATIBLE (I2 / SC-005 zero-drift).
 *
 * <p>{@link Category#CORRUPT_METADATA} is NEVER produced by {@link #evaluate}; it is set by callers — the
 * FR-014 best-effort manifest-read envelope and the FR-004 post-open Lucene-open/graph-snapshot-load
 * fallback (the v1 graph-snapshot-rejection path routes here too, C2 — there is NO {@code SNAPSHOT_FORMAT}
 * category in v1).
 */
public enum CompatibilityVerdict {
    ;

    /** The deterministic compatibility category. */
    public enum Category {
        /** Both version dimensions equal — readable; the happy/silent path (FR-012). */
        COMPATIBLE,
        /** The stored fingerprint is absent/partial (a pre-feature manifest) — unknown provenance. */
        MISSING_METADATA,
        /** A version-dimension differs and the stored value is not strictly newer. */
        VERSION_MISMATCH,
        /** The stored engineIndexSchemaVersion parses as strictly greater than current (future build). */
        NEWER_BUILD,
        /** Set by callers (FR-014 envelope / FR-004 fallback), never by {@link #evaluate}. */
        CORRUPT_METADATA
    }

    /**
     * Pure verdict over the two version dimensions. {@code storedOrNull == null} ⇒ MISSING_METADATA. Both
     * dimensions equal ⇒ COMPATIBLE (regardless of producerBuild). A strictly-greater stored engine schema
     * (numeric when both parse as ints) ⇒ NEWER_BUILD. Any other version-dimension difference ⇒
     * VERSION_MISMATCH.
     */
    public static Category evaluate(CompatibilityFingerprint current, CompatibilityFingerprint storedOrNull) {
        Objects.requireNonNull(current, "current fingerprint");
        if (storedOrNull == null) {
            return Category.MISSING_METADATA;
        }
        boolean engineEqual = Objects.equals(current.engineIndexSchemaVersion(),
                storedOrNull.engineIndexSchemaVersion());
        boolean luceneEqual = Objects.equals(current.luceneMajorMinor(), storedOrNull.luceneMajorMinor());
        if (engineEqual && luceneEqual) {
            return Category.COMPATIBLE;
        }
        // The engine index-schema version is a small integer-ish string ("1"). Compare numerically when both
        // parse as ints; a strictly-greater stored value means a FUTURE build wrote it (NEWER_BUILD). All
        // other differences (older engine schema, OR any Lucene major/minor delta) are VERSION_MISMATCH.
        Integer currentEngine = parseIntOrNull(current.engineIndexSchemaVersion());
        Integer storedEngine = parseIntOrNull(storedOrNull.engineIndexSchemaVersion());
        if (currentEngine != null && storedEngine != null && storedEngine > currentEngine) {
            return Category.NEWER_BUILD;
        }
        return Category.VERSION_MISMATCH;
    }

    private static Integer parseIntOrNull(String value) {
        if (value == null) {
            return null;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    /**
     * Feature 174 (SC-004): the ONE canonical builder for the INCOMPATIBLE {@link Diagnostic} — the lifted
     * {@code index.incompatible_index} code, the 9-key {@code details} map, and the remediation — shared
     * VERBATIM by the {@code loadStoredIndex} pre-open gate ({@code RetrievalService}) and the
     * manifest-derived fast path ({@code ManifestStatusReader}). Both sites differ only in the OUTER
     * {@code RetrievalStatus} wrapper and the {@code producer} attribution; the inner detail must stay
     * field-for-field identical across surfaces (FR-008/SC-004), so it is constructed here once.
     *
     * @param category       the incompatibility category detail value
     * @param component       the incompatible component detail value
     * @param source          the detection-source detail value
     * @param expectedEngine  the current-build engine index-schema version
     * @param foundEngine     the stored engine index-schema version ({@code ""} when absent)
     * @param expectedLucene  the current-build Lucene major.minor
     * @param foundLucene     the stored Lucene major.minor ({@code ""} when absent)
     * @param foundProducer   the stored producer-build provenance ({@code ""} when absent)
     * @param message         the human-readable INCOMPATIBLE message
     * @param producer        the surface attribution (e.g. {@code core-runtime} vs {@code manifest-status-reader})
     */
    public static Diagnostic incompatibleDiagnostic(String category, String component, String source,
            String expectedEngine, String foundEngine, String expectedLucene, String foundLucene,
            String foundProducer, String message, String producer) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put(IndexDiagnosticCodes.INCOMPATIBLE_DETAIL_CATEGORY, category);
        details.put(IndexDiagnosticCodes.INCOMPATIBLE_DETAIL_COMPONENT, component);
        details.put(IndexDiagnosticCodes.INCOMPATIBLE_DETAIL_SOURCE, source);
        details.put(IndexDiagnosticCodes.INCOMPATIBLE_DETAIL_EXPECTED_ENGINE, nullToEmpty(expectedEngine));
        details.put(IndexDiagnosticCodes.INCOMPATIBLE_DETAIL_FOUND_ENGINE, nullToEmpty(foundEngine));
        details.put(IndexDiagnosticCodes.INCOMPATIBLE_DETAIL_EXPECTED_LUCENE, nullToEmpty(expectedLucene));
        details.put(IndexDiagnosticCodes.INCOMPATIBLE_DETAIL_FOUND_LUCENE, nullToEmpty(foundLucene));
        details.put(IndexDiagnosticCodes.INCOMPATIBLE_DETAIL_FOUND_PRODUCER, nullToEmpty(foundProducer));
        details.put(IndexDiagnosticCodes.INCOMPATIBLE_DETAIL_REMEDIATION,
                IndexDiagnosticCodes.INCOMPATIBLE_REMEDIATION_TEXT);
        return new Diagnostic(IndexDiagnosticCodes.INCOMPATIBLE_INDEX,
                DiagnosticSeverity.WARN, message, List.of(), null, List.of(),
                IndexDiagnosticCodes.INCOMPATIBLE_REMEDIATION_TEXT, "not-indexed", producer, details);
    }

    /**
     * Feature 174: the deterministic {@code verdict → category} mapping shared by both INCOMPATIBLE emit
     * sites (the {@code CORRUPT_METADATA} caller-set category maps to the {@code corrupt} detail value).
     */
    public static String categoryDetail(Category verdict) {
        return switch (verdict) {
            case MISSING_METADATA -> IndexDiagnosticCodes.INCOMPATIBLE_CATEGORY_MISSING_METADATA;
            case NEWER_BUILD -> IndexDiagnosticCodes.INCOMPATIBLE_CATEGORY_NEWER_BUILD;
            case VERSION_MISMATCH -> IndexDiagnosticCodes.INCOMPATIBLE_CATEGORY_VERSION_MISMATCH;
            default -> IndexDiagnosticCodes.INCOMPATIBLE_CATEGORY_CORRUPT;
        };
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
