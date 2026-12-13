package io.effective.retrieval.core.api.model;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

public record DatabaseTableIdentity(
        DatabaseIdentifierComponent catalog,
        DatabaseIdentifierComponent schema,
        DatabaseIdentifierComponent table,
        String qualifierSource
) {
    private static final String PREFIX = "db.table:";

    public DatabaseTableIdentity {
        catalog = Objects.requireNonNull(catalog, "catalog");
        schema = Objects.requireNonNull(schema, "schema");
        table = Objects.requireNonNull(table, "table");
        if (table.isMissing()) {
            throw new IllegalArgumentException("table is required");
        }
        qualifierSource = qualifierSource == null || qualifierSource.isBlank() ? "missing" : qualifierSource.trim();
    }

    public static DatabaseTableIdentity of(
            DatabaseIdentifierComponent catalog,
            DatabaseIdentifierComponent schema,
            DatabaseIdentifierComponent table,
            String qualifierSource
    ) {
        return new DatabaseTableIdentity(catalog, schema, table, qualifierSource);
    }

    public static DatabaseTableIdentity unqualified(String table, String qualifierSource) {
        return of(DatabaseIdentifierComponent.missing(), DatabaseIdentifierComponent.missing(),
                DatabaseIdentifierComponent.unquoted(table), qualifierSource);
    }

    public static DatabaseTableIdentity qualified(String catalog, String schema, String table, String qualifierSource) {
        DatabaseIdentifierComponent catalogComponent = catalog == null || catalog.isBlank()
                ? DatabaseIdentifierComponent.missing()
                : DatabaseIdentifierComponent.fromRaw(catalog);
        DatabaseIdentifierComponent schemaComponent = schema == null || schema.isBlank()
                ? DatabaseIdentifierComponent.missing()
                : DatabaseIdentifierComponent.fromRaw(schema);
        return of(catalogComponent, schemaComponent, DatabaseIdentifierComponent.fromRaw(table), qualifierSource);
    }

    public static DatabaseTableIdentity parse(String id, String qualifierSource) {
        String value = Objects.requireNonNull(id, "id").trim();
        if (!value.startsWith(PREFIX)) {
            throw new IllegalArgumentException("database table id must start with db.table:");
        }
        String[] parts = value.substring(PREFIX.length()).split(";", -1);
        if (parts.length != 3) {
            throw new IllegalArgumentException("database table id must contain catalog, schema, and table");
        }
        return of(
                component(parts[0], "catalog"),
                component(parts[1], "schema"),
                component(parts[2], "table"),
                qualifierSource);
    }

    public String id() {
        return PREFIX
                + "catalog=" + catalog.encoded()
                + ";schema=" + schema.encoded()
                + ";table=" + table.encoded();
    }

    public String legacyId() {
        return PREFIX + table.normalized();
    }

    public String qualifiedName() {
        StringBuilder name = new StringBuilder();
        appendComponent(name, catalog);
        appendComponent(name, schema);
        appendComponent(name, table);
        return name.toString();
    }

    public Map<String, Object> fields() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("legacyId", legacyId());
        fields.put("tableOriginal", table.original());
        fields.put("tableNormalized", table.normalized());
        fields.put("tableQuoted", table.quoted());
        addQualifier(fields, "schema", schema);
        addQualifier(fields, "catalog", catalog);
        fields.put("qualifierSource", qualifierSource);
        return Map.copyOf(fields);
    }

    private static DatabaseIdentifierComponent component(String part, String key) {
        String prefix = key + "=";
        if (!part.startsWith(prefix)) {
            throw new IllegalArgumentException("database table id component must start with " + prefix);
        }
        DatabaseIdentifierComponent component = DatabaseIdentifierComponent.parse(part.substring(prefix.length()));
        if ("table".equals(key) && component.isMissing()) {
            throw new IllegalArgumentException("table is required");
        }
        return component;
    }

    private static void addQualifier(Map<String, Object> fields, String key, DatabaseIdentifierComponent component) {
        if (!component.isMissing()) {
            fields.put(key + "Original", component.original());
            fields.put(key + "Normalized", component.normalized());
        }
        fields.put(key + "Quoted", component.quoted());
        fields.put(key + "Missing", component.isMissing());
    }

    private static void appendComponent(StringBuilder name, DatabaseIdentifierComponent component) {
        if (component.isMissing()) {
            return;
        }
        if (name.length() > 0) {
            name.append('.');
        }
        name.append(component.original());
    }
}
