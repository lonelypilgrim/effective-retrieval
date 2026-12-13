package io.effective.retrieval.plugin.mybatis;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

record MyBatisStatementMetadata(String sqlType, List<String> tables, String locking) {

    static final List<String> SQL_TYPE_VALUES = List.of(
            "SELECT", "INSERT", "UPDATE", "DELETE", "MERGE", "CALL", "UNKNOWN");

    private static final Pattern LOCK_PATTERN = Pattern.compile(
            "\\b(FOR\\s+UPDATE|FOR\\s+SHARE|LOCK\\s+IN\\s+SHARE\\s+MODE)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    static MyBatisStatementMetadata from(String elementName, String sql) {
        String sqlType = sqlTypeFromElement(elementName);
        List<String> tables = sql == null || sql.isBlank() ? List.of() : tablesFromSql(sql);
        String locking = sql == null || sql.isBlank() ? null : lockingFromSql(sql);
        if ("UNKNOWN".equals(sqlType)) {
            // For unparseable / unsupported statements, tables and locking are
            // also unknown — return empty tables list and no locking key per
            // FR-017.
            return new MyBatisStatementMetadata("UNKNOWN", List.of(), null);
        }
        return new MyBatisStatementMetadata(sqlType, tables, locking);
    }

    void writeInto(Map<String, Object> fields) {
        fields.put("sqlType", sqlType);
        fields.put("tables", tables);
        if (locking != null) {
            fields.put("locking", locking);
        }
    }

    static String sqlTypeFromElement(String elementName) {
        if (elementName == null) {
            return "UNKNOWN";
        }
        String upper = elementName.toUpperCase(Locale.ROOT);
        return switch (upper) {
            case "SELECT", "INSERT", "UPDATE", "DELETE" -> upper;
            default -> "UNKNOWN";
        };
    }

    private static List<String> tablesFromSql(String sql) {
        // First-original-case-encountered, deduplicated case-insensitively,
        // then sorted alphabetically (case-insensitive).
        Map<String, String> seen = new LinkedHashMap<>();
        for (Pattern pattern : List.of(
                MyBatisTableLinkExtractor.FROM_TABLE,
                MyBatisTableLinkExtractor.JOIN_TABLE,
                MyBatisTableLinkExtractor.UPDATE_TABLE,
                MyBatisTableLinkExtractor.INSERT_TABLE,
                MyBatisTableLinkExtractor.DELETE_TABLE)) {
            Matcher matcher = pattern.matcher(sql);
            while (matcher.find()) {
                String bare = bareIdentifier(matcher);
                if (bare == null || bare.isEmpty()) {
                    continue;
                }
                seen.putIfAbsent(bare.toLowerCase(Locale.ROOT), bare);
            }
        }
        Map<String, String> sorted = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (String value : seen.values()) {
            sorted.putIfAbsent(value.toLowerCase(Locale.ROOT), value);
        }
        return new ArrayList<>(sorted.values());
    }

    private static String bareIdentifier(Matcher matcher) {
        // Pattern is QUALIFIED_IDENTIFIER which has 3 groups: catalog.schema.table
        // OR schema.table OR just table. The right-most non-null group is the
        // bare table identifier.
        String third = matcher.group(3);
        if (third != null) {
            return stripQuotes(third);
        }
        String second = matcher.group(2);
        if (second != null) {
            return stripQuotes(second);
        }
        return stripQuotes(matcher.group(1));
    }

    private static String stripQuotes(String raw) {
        if (raw == null || raw.length() < 2) {
            return raw;
        }
        char first = raw.charAt(0);
        char last = raw.charAt(raw.length() - 1);
        if ((first == '`' && last == '`')
                || (first == '"' && last == '"')
                || (first == '[' && last == ']')) {
            return raw.substring(1, raw.length() - 1);
        }
        return raw;
    }

    static String lockingFromSql(String sql) {
        Matcher matcher = LOCK_PATTERN.matcher(sql);
        if (!matcher.find()) {
            return null;
        }
        return WHITESPACE.matcher(matcher.group(1).trim()).replaceAll(" ").toUpperCase(Locale.ROOT);
    }
}
