package io.effective.retrieval.plugin.ofbiz;

/**
 * Feature 256 — a single parsed {@code <entity>} or {@code <view-entity>} declaration from an
 * OFBiz {@code entitymodel*.xml} file (plugin-internal; data-model §2).
 *
 * @param entityName  the {@code entity-name} attribute (required)
 * @param tableName   the {@code table-name} attribute (optional explicit override; {@code null} else)
 * @param packageName the {@code package-name} attribute ({@code null} when absent)
 * @param isView      {@code true} when the element is a {@code <view-entity>}
 * @param sourcePath  the project-root-relative entitymodel path
 * @param line        the element's 1-based start line: its start tag's opening {@code <} line
 *                    (feature 504)
 * @param tagEndLine  the line of the start tag's {@code >}, which diagnostics keep reporting
 *                    (feature 504, as for ids: a discriminator that does not move)
 */
public record OfbizEntityModel(
        String entityName,
        String tableName,
        String packageName,
        boolean isView,
        String sourcePath,
        int line,
        int tagEndLine) {

    /** A declaration whose start tag is on one line ({@code tagEndLine == line}). */
    public OfbizEntityModel(String entityName, String tableName, String packageName, boolean isView,
            String sourcePath, int line) {
        this(entityName, tableName, packageName, isView, sourcePath, line, line);
    }

    /**
     * The physical table name for a NON-view entity: the explicit {@code table-name} verbatim when
     * present, else the {@link OfbizTableIdentity#javaNameToDbName} derivation of the entity-name.
     * Undefined for views (which mint no table).
     */
    public String physicalTableName() {
        if (tableName != null && !tableName.isBlank()) {
            return tableName;
        }
        return OfbizTableIdentity.javaNameToDbName(entityName);
    }
}
