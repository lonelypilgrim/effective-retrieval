package io.effective.retrieval.core.runtime.negative;

import java.util.Comparator;

/**
 * Feature 166 — one supporting fact for a {@link NegativeConstraint}. A pure projection of a persisted
 * artifact/link: {@code type} is the artifact/link kind (namespaced STRING), {@code id} the stable
 * artifact/link id, {@code file}/{@code line} the source location (null when unavailable), and {@code detail}
 * an optional short note (e.g. {@code "statementId=selectActiveUsers"}).
 *
 * <p>Evidence rows within a constraint are sorted by the {@link #ORDER} tuple {@code (type, id, file, line)}
 * with null file/line sorting last (R4/FR-012); the first row after that sort is the constraint's PRIMARY
 * evidence.
 *
 * @param type   the artifact/link kind, e.g. {@code mybatis.statement} (required, non-blank)
 * @param id     the stable artifact/link id (required, non-blank)
 * @param file   project-root-relative source path, or null
 * @param line   1-based source line, or null (sorts last)
 * @param detail an optional short note, or null
 */
public record ConstraintEvidence(
        String type,
        String id,
        String file,
        Integer line,
        String detail
) {

    /** Deterministic evidence order: {@code (type, id, file, line)}; null file/line sort last (R4). */
    public static final Comparator<ConstraintEvidence> ORDER =
            Comparator.comparing(ConstraintEvidence::type)
                    .thenComparing(ConstraintEvidence::id)
                    .thenComparing(ConstraintEvidence::file,
                            Comparator.nullsLast(Comparator.naturalOrder()))
                    .thenComparing(ConstraintEvidence::line,
                            Comparator.nullsLast(Comparator.naturalOrder()));

    public ConstraintEvidence {
        type = required(type, "type");
        id = required(id, "id");
    }

    private static String required(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(label + " is required");
        }
        return value.trim();
    }
}
