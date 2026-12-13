package io.effective.retrieval.plugin.jpa;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.structure.StructureSection;
import io.effective.retrieval.core.api.model.structure.StructureSectionItem;
import io.effective.retrieval.core.api.plugin.StructureContext;
import io.effective.retrieval.core.api.plugin.StructureProvider;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Feature 109 (US1) — domain-aware {@link StructureProvider} for {@code db.table} artifacts. A
 * {@code db.table} is produced by three plugins (jpa-hibernate, sql-schema, liquibase), but the
 * structure is a pure function of the table's OWN fields — sourced from the shared core-api
 * {@code DatabaseTableIdentity.fields()} shape ({@code schemaOriginal}/{@code catalogOriginal}/
 * {@code *Missing}), plus the additive {@code tableProvenance} and (Liquibase/SQL only)
 * {@code columnCount} — so ONE provider keyed on {@code "db.table"} correctly enriches a table
 * regardless of which plugin minted it (only public core-api types, no cross-plugin import).
 *
 * <p>Emits a single fixed-order {@code identity} section, omitting absent items. NEVER echoes the
 * encoded artifact id (it carries the {@code @missing} sentinel), {@code searchableText}, or raw
 * content. Pure function of the artifact's own fields — no graph access, no I/O (SPI contract).
 */
public final class DbTableStructureProvider implements StructureProvider {

    @Override
    public String pluginId() {
        return "jpa-hibernate";
    }

    @Override
    public Set<String> supportedKinds() {
        return Set.of("db.table");
    }

    @Override
    public List<StructureSection> sections(Artifact artifact, StructureContext ctx) {
        Map<String, Object> fields = artifact.fields();
        int cap = ctx.maxItemsPerSection();
        List<StructureSectionItem> identity = new ArrayList<>();
        // Fixed order; each add respects the cap and omits an absent/blank value.
        addFact(identity, cap, "tableName", artifact.name());
        addFact(identity, cap, "qualifiedName", artifact.qualifiedName());
        // schemaOriginal/catalogOriginal are present ONLY when the component is not missing
        // (DatabaseTableIdentity.fields()); reading them avoids any @missing-sentinel leak.
        addFact(identity, cap, "schema", str(fields, "schemaOriginal"));
        addFact(identity, cap, "catalog", str(fields, "catalogOriginal"));
        addFact(identity, cap, "tableProvenance", str(fields, "tableProvenance"));
        addFact(identity, cap, "columnCount", numeric(fields.get("columnCount")));

        if (identity.isEmpty()) {
            return List.of();
        }
        return List.of(StructureSection.of("identity", "Identity", identity));
    }

    private static void addFact(List<StructureSectionItem> items, int cap, String label, String value) {
        if (items.size() >= cap || value == null || value.isBlank()) {
            return;
        }
        items.add(StructureSectionItem.of(label, "fact", value));
    }

    /** Renders the column count only when present and numeric (Liquibase/SQL); else null (omitted). */
    private static String numeric(Object value) {
        if (value instanceof Number number) {
            return String.valueOf(number.longValue());
        }
        if (value instanceof String text) {
            try {
                return String.valueOf(Long.parseLong(text.trim()));
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static String str(Map<String, Object> fields, String key) {
        Object value = fields.get(key);
        return value == null ? null : String.valueOf(value);
    }
}
