package io.effective.retrieval.plugin.liquibase;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import liquibase.change.Change;

/**
 * Feature 145: extracts the table names a Liquibase {@link Change} REFERENCES, by invoking a fixed,
 * curated set of zero-argument {@code String} table-name accessors reflectively (research.md R1).
 *
 * <p>Generic and forward-compatible: any current, future, or custom change exposing one of these
 * conventional accessors is covered without a per-class {@code instanceof} allow-list — which is also why
 * it captures {@code AddLookupTableChange}'s {@code getExistingTableName}/{@code getNewTableName} pair and
 * {@code DropAllForeignKeyConstraintsChange}'s base-only accessor that a three-role taxonomy missed. The
 * curated name set targets ONLY table-name accessors, so it never picks up column names, schema names, or
 * SQL bodies. Liquibase API types stay inside the plugin (constitution Principle I).
 */
final class ChangeTableReferences {

    /**
     * Fixed accessor probe order. This is also the within-change token order, so extraction is fully
     * deterministic (no reflective wildcard scan).
     */
    private static final List<String> TABLE_NAME_ACCESSORS = List.of(
            "getTableName", "getBaseTableName", "getReferencedTableName",
            "getOldTableName", "getNewTableName", "getExistingTableName");

    private ChangeTableReferences() {
    }

    /**
     * The non-blank, faithfully-cased table names exposed by {@code change}'s known accessors, in fixed
     * accessor order. Null/blank accessor values are skipped; a missing accessor or any reflective failure
     * contributes nothing (deterministic, offline-safe — never throws).
     */
    static List<String> tableNames(Change change) {
        List<String> names = new ArrayList<>();
        for (String accessor : TABLE_NAME_ACCESSORS) {
            String value = invoke(change, accessor);
            if (value != null && !value.isBlank()) {
                names.add(value);
            }
        }
        return names;
    }

    private static String invoke(Change change, String accessor) {
        try {
            Method method = change.getClass().getMethod(accessor);
            if (method.getReturnType() != String.class || method.getParameterCount() != 0) {
                return null;
            }
            Object value = method.invoke(change);
            return value instanceof String s ? s : null;
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return null;
        }
    }
}
