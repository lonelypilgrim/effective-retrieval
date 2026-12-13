package io.effective.retrieval.plugin.sql;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

public record SqlSchemaConfig(
        List<String> roots,
        List<String> extensions,
        List<String> excludePatterns,
        Pattern ownerVariablePattern
) {
    public static final SqlSchemaConfig DEFAULT =
            new SqlSchemaConfig(List.of("db"), List.of(".sql"), List.of(), null);

    public SqlSchemaConfig {
        roots = List.copyOf(roots == null ? List.of() : roots);
        extensions = List.copyOf(extensions == null ? List.of() : extensions);
        excludePatterns = List.copyOf(excludePatterns == null ? List.of() : excludePatterns);
    }

    public static SqlSchemaConfig fromSettings(
            Map<String, Object> pluginSettings,
            Path projectRoot,
            Consumer<Diagnostic> diagnosticSink
    ) {
        if (pluginSettings == null) {
            return DEFAULT;
        }
        if (!pluginSettings.containsKey(SqlSchemaDiagnosticCodes.SETTINGS_KEY)) {
            return DEFAULT;
        }
        Object raw = pluginSettings.get(SqlSchemaDiagnosticCodes.SETTINGS_KEY);
        if (raw == null) {
            return DEFAULT;
        }
        if (!(raw instanceof Map<?, ?> nested)) {
            diagnosticSink.accept(malformed("sql-schema",
                    "pluginSettings.sql-schema is " + simpleType(raw) + "; expected Map.",
                    SqlSchemaDiagnosticCodes.SQL_SCHEMA_TOP_RECOVERY_HINT));
            return DEFAULT;
        }
        List<String> roots = parseRoots(nested.get("roots"), nested.containsKey("roots"),
                projectRoot, diagnosticSink);
        List<String> extensions = parseExtensions(nested.get("extensions"),
                nested.containsKey("extensions"), diagnosticSink);
        List<String> excludePatterns = parseExcludePatterns(nested.get("excludePatterns"),
                nested.containsKey("excludePatterns"), diagnosticSink);
        Pattern ownerVariablePattern = parseOwnerPattern(nested.get("ownerVariablePattern"),
                nested.containsKey("ownerVariablePattern"), diagnosticSink);
        return new SqlSchemaConfig(roots, extensions, excludePatterns, ownerVariablePattern);
    }

    private static List<String> parseRoots(Object raw, boolean keyPresent, Path projectRoot,
                                           Consumer<Diagnostic> sink) {
        if (!keyPresent || raw == null) {
            return DEFAULT.roots();
        }
        if (!(raw instanceof List<?> list)) {
            sink.accept(malformed("roots",
                    "pluginSettings.sql-schema.roots is " + simpleType(raw) + "; expected List<String>.",
                    SqlSchemaDiagnosticCodes.ROOTS_RECOVERY_HINT));
            return DEFAULT.roots();
        }
        if (list.isEmpty()) {
            sink.accept(malformed("roots",
                    "pluginSettings.sql-schema.roots is an empty list; expected List<String> with at least one entry.",
                    SqlSchemaDiagnosticCodes.ROOTS_RECOVERY_HINT));
            return DEFAULT.roots();
        }
        List<String> coerced = new ArrayList<>(list.size());
        for (Object element : list) {
            if (!(element instanceof String s) || s.isBlank()) {
                sink.accept(malformed("roots",
                        "pluginSettings.sql-schema.roots contains a non-string element; expected List<String>.",
                        SqlSchemaDiagnosticCodes.ROOTS_RECOVERY_HINT));
                return DEFAULT.roots();
            }
            coerced.add(s);
        }
        Path normalizedRoot = projectRoot.toAbsolutePath().normalize();
        for (String entry : coerced) {
            Path resolved = projectRoot.resolve(entry).toAbsolutePath().normalize();
            if (!resolved.startsWith(normalizedRoot)) {
                sink.accept(malformed("roots",
                        "pluginSettings.sql-schema.roots contains path '" + entry
                                + "' that escapes the project root; expected List<String> of project-root-relative paths.",
                        SqlSchemaDiagnosticCodes.ROOTS_RECOVERY_HINT));
                return DEFAULT.roots();
            }
        }
        return coerced;
    }

    private static List<String> parseExtensions(Object raw, boolean keyPresent,
                                                Consumer<Diagnostic> sink) {
        if (!keyPresent || raw == null) {
            return DEFAULT.extensions();
        }
        if (!(raw instanceof List<?> list)) {
            sink.accept(malformed("extensions",
                    "pluginSettings.sql-schema.extensions is " + simpleType(raw) + "; expected List<String>.",
                    SqlSchemaDiagnosticCodes.EXTENSIONS_RECOVERY_HINT));
            return DEFAULT.extensions();
        }
        if (list.isEmpty()) {
            sink.accept(malformed("extensions",
                    "pluginSettings.sql-schema.extensions is an empty list; expected List<String> with at least one entry.",
                    SqlSchemaDiagnosticCodes.EXTENSIONS_RECOVERY_HINT));
            return DEFAULT.extensions();
        }
        List<String> coerced = new ArrayList<>(list.size());
        for (Object element : list) {
            if (!(element instanceof String s) || s.isBlank()) {
                sink.accept(malformed("extensions",
                        "pluginSettings.sql-schema.extensions contains a non-string element; expected List<String>.",
                        SqlSchemaDiagnosticCodes.EXTENSIONS_RECOVERY_HINT));
                return DEFAULT.extensions();
            }
            if (!s.startsWith(".")) {
                sink.accept(malformed("extensions",
                        "pluginSettings.sql-schema.extensions contains '" + s
                                + "' which does not begin with '.'; expected List<String> of extensions like \".sql\".",
                        SqlSchemaDiagnosticCodes.EXTENSIONS_RECOVERY_HINT));
                return DEFAULT.extensions();
            }
            coerced.add(s.toLowerCase());
        }
        return coerced;
    }

    private static List<String> parseExcludePatterns(Object raw, boolean keyPresent,
                                                     Consumer<Diagnostic> sink) {
        if (!keyPresent || raw == null) {
            return DEFAULT.excludePatterns();
        }
        if (!(raw instanceof List<?> list)) {
            sink.accept(malformed("excludePatterns",
                    "pluginSettings.sql-schema.excludePatterns is " + simpleType(raw) + "; expected List<String>.",
                    SqlSchemaDiagnosticCodes.EXCLUDE_PATTERNS_RECOVERY_HINT));
            return DEFAULT.excludePatterns();
        }
        List<String> coerced = new ArrayList<>(list.size());
        for (Object element : list) {
            if (!(element instanceof String s) || s.isBlank()) {
                sink.accept(malformed("excludePatterns",
                        "pluginSettings.sql-schema.excludePatterns contains a non-string element; expected List<String>.",
                        SqlSchemaDiagnosticCodes.EXCLUDE_PATTERNS_RECOVERY_HINT));
                return DEFAULT.excludePatterns();
            }
            try {
                FileSystems.getDefault().getPathMatcher("glob:" + s);
            } catch (IllegalArgumentException ex) {
                sink.accept(malformed("excludePatterns",
                        "pluginSettings.sql-schema.excludePatterns contains '" + s
                                + "' which is not a valid glob pattern: " + ex.getMessage(),
                        SqlSchemaDiagnosticCodes.EXCLUDE_PATTERNS_RECOVERY_HINT));
                return DEFAULT.excludePatterns();
            }
            coerced.add(s);
        }
        return coerced;
    }

    private static Pattern parseOwnerPattern(Object raw, boolean keyPresent,
                                             Consumer<Diagnostic> sink) {
        if (!keyPresent || raw == null) {
            return null;
        }
        if (!(raw instanceof String s)) {
            sink.accept(malformed("ownerVariablePattern",
                    "pluginSettings.sql-schema.ownerVariablePattern is " + simpleType(raw) + "; expected String.",
                    SqlSchemaDiagnosticCodes.OWNER_VARIABLE_PATTERN_RECOVERY_HINT));
            return null;
        }
        try {
            return Pattern.compile(s);
        } catch (PatternSyntaxException ex) {
            sink.accept(malformed("ownerVariablePattern",
                    "pluginSettings.sql-schema.ownerVariablePattern is '" + s
                            + "' which does not compile as a Java regular expression: " + ex.getDescription(),
                    SqlSchemaDiagnosticCodes.OWNER_VARIABLE_PATTERN_RECOVERY_HINT));
            return null;
        }
    }

    private static Diagnostic malformed(String key, String message, String recoveryHint) {
        return new Diagnostic(
                SqlSchemaDiagnosticCodes.MALFORMED_SETTINGS,
                DiagnosticSeverity.WARN,
                message,
                List.of(),
                SqlSchemaDiagnosticCodes.SETTINGS_SOURCE_LOCATION,
                List.of(),
                recoveryHint,
                SqlSchemaDiagnosticCodes.GENERATION_ID,
                SqlSchemaDiagnosticCodes.PRODUCER
        );
    }

    private static String simpleType(Object raw) {
        if (raw instanceof List<?>) {
            return "List";
        }
        if (raw instanceof Map<?, ?>) {
            return "Map";
        }
        return raw.getClass().getSimpleName();
    }
}
