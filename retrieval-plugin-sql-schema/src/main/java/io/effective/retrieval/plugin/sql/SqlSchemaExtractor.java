package io.effective.retrieval.plugin.sql;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DatabaseTableIdentity;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class SqlSchemaExtractor {
    private static final int OWNER_PATTERN_CAP = 64 * 1024;
    // Feature 509 (FR-002, plan D2): IF NOT EXISTS is skipped, so the table that follows is the one named.
    // A bare `CREATE TABLE IF (...)` fails the optional group and keeps today's id. QUALIFIED adds no outer
    // group, so groups 1-3 remain the three name components identity(...) reads.
    private static final Pattern CREATE_TABLE = Pattern.compile(
            "\\bCREATE\\s+TABLE\\s+(?:IF\\s+NOT\\s+EXISTS\\s+)?" + SqlScriptStatements.QUALIFIED,
            Pattern.CASE_INSENSITIVE);
    private static final Pattern CREATE_TABLE_KEYWORD = Pattern.compile("\\bCREATE\\s+TABLE\\b", Pattern.CASE_INSENSITIVE);

    public List<Artifact> extract(Path projectRoot) {
        return extractWithDiagnostics(projectRoot, SqlSchemaConfig.DEFAULT).artifacts();
    }

    public List<Diagnostic> diagnostics(Path projectRoot) {
        return extractWithDiagnostics(projectRoot, SqlSchemaConfig.DEFAULT).diagnostics();
    }

    public List<Artifact> extract(Path projectRoot, SqlSchemaConfig config) {
        return extractWithDiagnostics(projectRoot, config).artifacts();
    }

    public List<Diagnostic> diagnostics(Path projectRoot, SqlSchemaConfig config) {
        return extractWithDiagnostics(projectRoot, config).diagnostics();
    }

    public SqlSchemaExtractionResult extractWithDiagnostics(Path projectRoot, SqlSchemaConfig config) {
        return extractWithDiagnostics(projectRoot, config, relativePath -> true);
    }

    // Feature 098: project-wide file selection (ExtractionContext.accepts) applied in addition to the
    // plugin's own config.excludePatterns; both filter files before any read.
    public SqlSchemaExtractionResult extractWithDiagnostics(Path projectRoot, SqlSchemaConfig config,
            java.util.function.Predicate<String> accept) {
        Path resolvedRoot = resolveProjectRoot(projectRoot);
        List<Artifact> artifacts = new ArrayList<>();
        List<Diagnostic> diagnostics = new ArrayList<>();
        int[] ownerCapHits = {0};

        ResolvedRoots resolved = resolveRoots(resolvedRoot, config);
        if (resolved.resolved().isEmpty()) {
            if (!config.equals(SqlSchemaConfig.DEFAULT)) {
                diagnostics.add(noRootsMatchDiagnostic(config));
            }
            return new SqlSchemaExtractionResult(artifacts, diagnostics, 0);
        }

        List<PathMatcher> excludeMatchers = compileExcludeMatchers(config.excludePatterns());
        for (SqlFile file : sqlFiles(resolvedRoot, resolved.resolved(), config, excludeMatchers, accept)) {
            List<SqlScriptArtifactFactory.ScriptStatement> scriptStatements = new ArrayList<>();
            for (SqlStatement statement : statements(file)) {
                String matcherInput = applyOwnerPattern(statement.maskedText(),
                        config.ownerVariablePattern(), ownerCapHits);
                Matcher matcher = CREATE_TABLE.matcher(matcherInput);
                boolean createTableFound = matcher.find();
                if (createTableFound) {
                    DatabaseTableIdentity identity = SqlScriptStatements.identity(matcher, 1);
                    scriptStatements.add(new SqlScriptArtifactFactory.ScriptStatement(
                            SqlScriptStatements.CREATE_TABLE, identity, List.of(), null, statement.lineStart(),
                            scriptLineEnd(file, statement), statement.terminated()));
                    Confidence confidence = statement.terminated() ? Confidence.EXACT : Confidence.INFERRED;
                    Evidence evidence = new Evidence("sql-schema", file.relativePath(), statement.lineStart(),
                            statement.lineEnd(), statement.originalText().trim(), "DDL table declaration", confidence,
                            EvidencePrecision.EXACT_RANGE);
                    // Feature 102: additive tableProvenance="ddl" hint (id and count unchanged); keeps
                    // the field self-describing alongside the jpa-hibernate "mapping" producer.
                    java.util.Map<String, Object> tableFields =
                            new java.util.LinkedHashMap<>(identity.fields());
                    tableFields.put("tableProvenance", "ddl");
                    artifacts.add(new Artifact(ArtifactIds.databaseTable(identity), "db.table", "root",
                            identity.table().original(), qualifiedName(identity),
                            "Database table " + qualifiedName(identity), statement.originalText(),
                            file.relativePath(), java.util.Map.copyOf(tableFields), "sql-schema", "artifacts-1",
                            List.of(evidence)));
                }
                if (!createTableFound) {
                    classify(file, statement, matcherInput, scriptStatements, diagnostics);
                }
                if (CREATE_TABLE_KEYWORD.matcher(matcherInput).find() && !createTableFound) {
                    diagnostics.add(diagnostic("sql.parse_failure", "SQL table declaration could not be parsed",
                            "Check CREATE TABLE syntax", file, statement, "parse_failure"));
                } else if (!statement.terminated() && createTableFound) {
                    diagnostics.add(diagnostic("sql.reduced_precision",
                            "SQL table declaration has reduced-precision evidence",
                            "Terminate the SQL statement or verify the inferred range", file, statement,
                            "unterminated_statement"));
                }
            }
            SqlScriptArtifactFactory.build(file.relativePath(), scriptStatements).ifPresent(artifacts::add);
            if (file.masked().unterminated()) {
                SqlStatement wholeFile = new SqlStatement(file.sql(), file.masked().text(), 0, file.sql().length(),
                        1, Math.max(1, lineOf(file, Math.max(0, file.sql().length() - 1))), false);
                diagnostics.add(diagnostic("sql.parse_failure", "SQL file contains an unterminated comment or string",
                        "Fix the unterminated SQL comment or string", file, wholeFile, "unterminated_lexical_region"));
            }
        }
        return new SqlSchemaExtractionResult(artifacts, diagnostics, ownerCapHits[0]);
    }

    private record ResolvedRoots(List<Path> resolved) {
    }

    private ResolvedRoots resolveRoots(Path projectRoot, SqlSchemaConfig config) {
        LinkedHashSet<Path> unique = new LinkedHashSet<>();
        for (String entry : config.roots()) {
            Path candidate = projectRoot.resolve(entry).normalize();
            if (Files.exists(candidate)) {
                unique.add(candidate);
            }
        }
        return new ResolvedRoots(new ArrayList<>(unique));
    }

    private List<PathMatcher> compileExcludeMatchers(List<String> patterns) {
        List<PathMatcher> matchers = new ArrayList<>(patterns.size());
        for (String pattern : patterns) {
            matchers.add(FileSystems.getDefault().getPathMatcher("glob:" + pattern));
        }
        return matchers;
    }

    private List<SqlFile> sqlFiles(Path projectRoot, List<Path> resolvedRoots,
                                   SqlSchemaConfig config, List<PathMatcher> excludeMatchers,
                                   java.util.function.Predicate<String> accept) {
        LinkedHashSet<Path> visited = new LinkedHashSet<>();
        for (Path root : resolvedRoots) {
            try (var stream = Files.walk(root)) {
                stream.filter(Files::isRegularFile)
                        .filter(path -> matchesExtension(path, config.extensions()))
                        .filter(path -> !matchesExclude(projectRoot, path, excludeMatchers))
                        .filter(path -> accept.test(projectRoot.relativize(path).toString().replace('\\', '/')))
                        .map(path -> path.toAbsolutePath().normalize())
                        .forEach(visited::add);
            } catch (IOException ex) {
                throw new IllegalStateException(ex);
            }
        }
        return visited.stream()
                .sorted(Comparator.comparing(Path::toString))
                .map(path -> read(projectRoot, path))
                .toList();
    }

    private boolean matchesExtension(Path path, List<String> extensions) {
        String fileName = path.getFileName().toString().toLowerCase();
        for (String ext : extensions) {
            if (fileName.endsWith(ext)) {
                return true;
            }
        }
        return false;
    }

    private boolean matchesExclude(Path projectRoot, Path candidate, List<PathMatcher> matchers) {
        if (matchers.isEmpty()) {
            return false;
        }
        String relative = projectRoot.relativize(candidate).toString().replace('\\', '/');
        Path normalized = Path.of(relative);
        for (PathMatcher matcher : matchers) {
            if (matcher.matches(normalized)) {
                return true;
            }
        }
        return false;
    }

    private String applyOwnerPattern(String maskedText, Pattern ownerPattern, int[] capHits) {
        if (ownerPattern == null) {
            return maskedText;
        }
        if (maskedText.length() > OWNER_PATTERN_CAP) {
            capHits[0]++;
            return maskedText;
        }
        return ownerPattern.matcher(maskedText).replaceAll("");
    }

    private Diagnostic noRootsMatchDiagnostic(SqlSchemaConfig config) {
        String message = "No configured sql-schema roots match an existing directory under the project root. Configured roots: "
                + config.roots();
        return new Diagnostic(
                SqlSchemaDiagnosticCodes.NO_ROOTS_MATCH,
                DiagnosticSeverity.WARN,
                message,
                List.of(),
                SqlSchemaDiagnosticCodes.SETTINGS_SOURCE_LOCATION,
                List.of(),
                SqlSchemaDiagnosticCodes.NO_ROOTS_MATCH_RECOVERY_HINT,
                SqlSchemaDiagnosticCodes.GENERATION_ID,
                SqlSchemaDiagnosticCodes.PRODUCER
        );
    }

    private SqlFile read(Path root, Path file) {
        try {
            String sql = Files.readString(file);
            Path rootForRelativize = file.isAbsolute() ? root.toAbsolutePath().normalize() : root;
            String relative = rootForRelativize.relativize(file).toString().replace('\\', '/');
            return new SqlFile(relative, sql, mask(sql));
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private List<SqlStatement> statements(SqlFile file) {
        List<SqlStatement> statements = new ArrayList<>();
        String masked = file.masked().text();
        String original = file.sql();
        int start = 0;
        int lineStart = 1;
        boolean inDoubleQuotedIdentifier = false;
        boolean inBacktickIdentifier = false;
        boolean inBracketIdentifier = false;
        for (int index = 0; index < masked.length(); index++) {
            char current = masked.charAt(index);
            if (current == '"' && !inBacktickIdentifier && !inBracketIdentifier) {
                inDoubleQuotedIdentifier = !inDoubleQuotedIdentifier;
            } else if (current == '`' && !inDoubleQuotedIdentifier && !inBracketIdentifier) {
                inBacktickIdentifier = !inBacktickIdentifier;
            } else if (current == '[' && !inDoubleQuotedIdentifier && !inBacktickIdentifier) {
                inBracketIdentifier = true;
            } else if (current == ']' && inBracketIdentifier) {
                inBracketIdentifier = false;
            }
            if (masked.charAt(index) == ';' && !inDoubleQuotedIdentifier && !inBacktickIdentifier
                    && !inBracketIdentifier) {
                addStatement(file, statements, start, index + 1, lineStart, true);
                lineStart = lineOf(file, index) + 1;
                start = index + 1;
            }
        }
        if (start < masked.length() && !file.sql().substring(start).isBlank()) {
            addStatement(file, statements, start, masked.length(), lineStart, false);
        }
        return statements;
    }

    private void addStatement(
            SqlFile file,
            List<SqlStatement> statements,
            int start,
            int end,
            int lineStart,
            boolean terminated
    ) {
        String original = file.sql().substring(start, end);
        String masked = file.masked().text().substring(start, end);
        if (masked.isBlank()) {
            return;
        }
        int firstContent = 0;
        while (firstContent < masked.length() && Character.isWhitespace(masked.charAt(firstContent))) {
            firstContent++;
        }
        int effectiveStart = start + firstContent;
        int lineEnd = lineOf(file, Math.max(effectiveStart, end - 1));
        statements.add(new SqlStatement(original.substring(firstContent), masked.substring(firstContent),
                effectiveStart, end, lineOf(file, effectiveStart), lineEnd, terminated));
    }

    private MaskedSql mask(String sql) {
        StringBuilder masked = new StringBuilder(sql);
        boolean unterminated = false;
        for (int index = 0; index < sql.length(); index++) {
            char current = sql.charAt(index);
            if (current == '-' && index + 1 < sql.length() && sql.charAt(index + 1) == '-') {
                masked.setCharAt(index, ' ');
                masked.setCharAt(index + 1, ' ');
                index += 2;
                while (index < sql.length() && sql.charAt(index) != '\n') {
                    masked.setCharAt(index, ' ');
                    index++;
                }
                index--;
            } else if (current == '/' && index + 1 < sql.length() && sql.charAt(index + 1) == '*') {
                masked.setCharAt(index, ' ');
                masked.setCharAt(index + 1, ' ');
                index += 2;
                boolean closed = false;
                while (index < sql.length()) {
                    if (sql.charAt(index) == '*' && index + 1 < sql.length() && sql.charAt(index + 1) == '/') {
                        masked.setCharAt(index, ' ');
                        masked.setCharAt(index + 1, ' ');
                        index++;
                        closed = true;
                        break;
                    }
                    if (sql.charAt(index) != '\n') {
                        masked.setCharAt(index, ' ');
                    }
                    index++;
                }
                unterminated = unterminated || !closed;
            } else if (current == '\'') {
                masked.setCharAt(index, ' ');
                boolean closed = false;
                index++;
                while (index < sql.length()) {
                    char inString = sql.charAt(index);
                    if (inString != '\n') {
                        masked.setCharAt(index, ' ');
                    }
                    if (inString == '\'' && index + 1 < sql.length() && sql.charAt(index + 1) == '\'') {
                        masked.setCharAt(index + 1, ' ');
                        index += 2;
                        continue;
                    }
                    if (inString == '\'') {
                        closed = true;
                        break;
                    }
                    index++;
                }
                unterminated = unterminated || !closed;
            }
        }
        return new MaskedSql(masked.toString(), unterminated);
    }

    private Diagnostic diagnostic(
            String code,
            String message,
            String action,
            SqlFile file,
            SqlStatement statement,
            String reason
    ) {
        Evidence evidence = new Evidence("sql-schema", file.relativePath(), statement.lineStart(), statement.lineEnd(),
                statement.originalText().trim(), reason, Confidence.INFERRED, EvidencePrecision.EXACT_RANGE);
        return new Diagnostic(code, DiagnosticSeverity.WARN, message, List.of(), file.relativePath(), List.of(evidence),
                action, "artifacts-1", "sql-schema", Map.of("reason", reason, "sourcePath", file.relativePath(),
                "lineStart", statement.lineStart(), "lineEnd", statement.lineEnd()));
    }

    /** Feature 509 (FR-001, FR-006): an ALTER TABLE, CREATE INDEX or MERGE statement joins the file's script. */
    private void classify(SqlFile file, SqlStatement statement, String matcherInput,
            List<SqlScriptArtifactFactory.ScriptStatement> scriptStatements, List<Diagnostic> diagnostics) {
        SqlScriptStatements.classify(matcherInput).ifPresent(outcome -> {
            switch (outcome) {
                case SqlScriptStatements.Recognised r -> scriptStatements.add(new SqlScriptArtifactFactory.ScriptStatement(
                        r.verb(), r.target(), r.references(), r.indexName(), statement.lineStart(),
                        scriptLineEnd(file, statement), statement.terminated()));
                case SqlScriptStatements.Unparsed u -> diagnostics.add(diagnostic("sql.parse_failure",
                        "SQL statement target could not be parsed",
                        "Check the table name of the ALTER TABLE, CREATE INDEX or MERGE statement", file, statement,
                        "unparsed_statement_target"));
            }
        });
    }

    /**
     * Feature 509: the line of the statement's last non-blank character. {@link SqlStatement#lineEnd()} of an
     * unterminated final statement counts the file's trailing newline; the db.table evidence keeps that
     * (byte identity, SC-002), and the script's ranges do not.
     */
    private static int scriptLineEnd(SqlFile file, SqlStatement statement) {
        int last = statement.end() - 1;
        while (last > statement.start() && Character.isWhitespace(file.sql().charAt(last))) {
            last--;
        }
        return Math.max(statement.lineStart(), lineOf(file, last));
    }

    static String qualifiedName(DatabaseTableIdentity identity) {
        List<String> components = new ArrayList<>();
        if (!identity.catalog().isMissing()) {
            components.add(identity.catalog().original());
        }
        if (!identity.schema().isMissing()) {
            components.add(identity.schema().original());
        }
        components.add(identity.table().original());
        return String.join(".", components);
    }

    /**
     * The 1-based line holding {@code offset}: one plus the newlines at or before it. Feature 509 (SC-005)
     * replaced a scan from the file's start on every call, quadratic in a file's statement count, with a
     * binary search over the file's newline offsets; the result is unchanged.
     */
    private static int lineOf(SqlFile file, int offset) {
        int limit = Math.min(offset, file.sql().length() - 1);
        int found = Arrays.binarySearch(file.newlines(), limit);
        return 1 + (found >= 0 ? found + 1 : -(found + 1));
    }

    private static int[] newlines(String text) {
        int count = 0;
        for (int index = 0; index < text.length(); index++) {
            if (text.charAt(index) == '\n') {
                count++;
            }
        }
        int[] offsets = new int[count];
        for (int index = 0, next = 0; index < text.length(); index++) {
            if (text.charAt(index) == '\n') {
                offsets[next++] = index;
            }
        }
        return offsets;
    }

    private Path resolveProjectRoot(Path projectRoot) {
        if (Files.exists(projectRoot)) {
            return projectRoot;
        }
        Path parentRelative = Path.of("..").resolve(projectRoot).normalize();
        return Files.exists(parentRelative) ? parentRelative : projectRoot;
    }

    private record SqlFile(String relativePath, String sql, MaskedSql masked, int[] newlines) {
        SqlFile(String relativePath, String sql, MaskedSql masked) {
            this(relativePath, sql, masked, SqlSchemaExtractor.newlines(sql));
        }
    }

    private record MaskedSql(String text, boolean unterminated) {
    }

    private record SqlStatement(
            String originalText,
            String maskedText,
            int start,
            int end,
            int lineStart,
            int lineEnd,
            boolean terminated
    ) {
    }
}
