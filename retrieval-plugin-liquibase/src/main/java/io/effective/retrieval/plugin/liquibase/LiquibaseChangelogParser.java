package io.effective.retrieval.plugin.liquibase;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import liquibase.GlobalConfiguration;
import liquibase.Scope;
import liquibase.change.Change;
import liquibase.change.core.CreateTableChange;
import liquibase.changelog.ChangeLogParameters;
import liquibase.changelog.ChangeSet;
import liquibase.changelog.DatabaseChangeLog;
import liquibase.parser.ChangeLogParser;
import liquibase.parser.ChangeLogParserFactory;
import liquibase.resource.CompositeResourceAccessor;
import liquibase.resource.DirectoryResourceAccessor;
import liquibase.resource.ResourceAccessor;

/**
 * Feature 106: Option A — read-only/offline Liquibase changelog parsing via the Liquibase library.
 *
 * <p>Parses a changelog with {@code SECURE_PARSING=true} (the library default; an external DTD/entity
 * reference therefore throws rather than resolving over the network — proven by the no-network/XXE
 * regression test) using a {@link CompositeResourceAccessor} composing one {@link DirectoryResourceAccessor}
 * per resolved root: the project root FIRST, then each configured (already-validated, in-project) resource
 * root in declared order (feature 108). Resource-root-relative {@code <include>} paths therefore resolve
 * across the composed search path (first match wins via insertion order). Least-privilege: only the project
 * root + the validated in-project resource roots are read; escaping roots are rejected upstream by the
 * extractor before they reach here. It NEVER constructs a {@code Database}/{@code JdbcConnection} and never
 * executes/migrates/generates SQL. {@code <include>} composition is resolved by the library; each change set
 * is attributed to its <em>defining</em> file via {@link ChangeSet#getFilePath()}.
 *
 * <p>The library exposes no XML line numbers, so {@link ChangelogLineLocator} resolves 1-based evidence
 * lines from each defining file's raw text (evidence precision only; a miss falls back to the file-level
 * line 1, never an invented line — constitution Evidence rule).
 */
final class LiquibaseChangelogParser {

    /** Outcome of parsing one entry-point changelog. */
    record ParseResult(ParsedChangelog changelog, String failureReason) {
        boolean failed() {
            return failureReason != null;
        }
    }

    /**
     * Parse {@code entryPointRelativePath} (project-root-relative) under the project root only — convenience
     * for the 106 single-root behavior (byte-identical to a one-root composite). Delegates to
     * {@link #parse(Path, String, List)} with no extra search roots.
     */
    ParseResult parse(Path projectRoot, String entryPointRelativePath) {
        return parse(projectRoot, entryPointRelativePath, List.of());
    }

    /**
     * Parse {@code entryPointRelativePath} under a {@link CompositeResourceAccessor} composing the project
     * root FIRST then each {@code searchRoots} entry (already-validated absolute, in-project directories) in
     * order, with secure parsing. Returns a {@link ParseResult} carrying either the parsed model or a failure
     * reason (never throws for a malformed changelog: one bad changelog must not abort the run). {@code
     * SECURE_PARSING=true} is set as a {@code Scope} value here, independent of the accessor — so the
     * no-network/XXE guarantee holds regardless of how many read roots are composed (feature 108, FR-007).
     */
    ParseResult parse(Path projectRoot, String entryPointRelativePath, List<Path> searchRoots) {
        Map<String, Object> scopeValues = new HashMap<>();
        scopeValues.put(GlobalConfiguration.SECURE_PARSING.getKey(), Boolean.TRUE);
        try {
            return Scope.child(scopeValues,
                    () -> parseInScope(projectRoot, entryPointRelativePath, searchRoots));
        } catch (Exception ex) {
            return new ParseResult(null, rootReason(ex));
        }
    }

    private ParseResult parseInScope(Path projectRoot, String entryPointRelativePath, List<Path> searchRoots) {
        // Project root first, then each validated resource root in declared order. An include path resolving
        // under exactly one root matches unambiguously; if the SAME path resolves under two roots the library
        // fails deterministically ("Found N files") rather than silently guessing (verified; FR-012).
        List<Path> roots = new ArrayList<>();
        roots.add(projectRoot);
        roots.addAll(searchRoots);
        List<DirectoryResourceAccessor> accessors = new ArrayList<>();
        try {
            for (Path root : roots) {
                accessors.add(new DirectoryResourceAccessor(root));
            }
            ResourceAccessor accessor =
                    new CompositeResourceAccessor(accessors.toArray(new ResourceAccessor[0]));
            ChangeLogParser parser = ChangeLogParserFactory.getInstance()
                    .getParser(entryPointRelativePath, accessor);
            DatabaseChangeLog log = parser.parse(entryPointRelativePath, new ChangeLogParameters(), accessor);
            return new ParseResult(toModel(projectRoot, log), null);
        } catch (Exception ex) {
            return new ParseResult(null, rootReason(ex));
        } finally {
            for (DirectoryResourceAccessor accessor : accessors) {
                closeQuietly(accessor);
            }
        }
    }

    private static void closeQuietly(AutoCloseable closeable) {
        try {
            closeable.close();
        } catch (Exception ignored) {
            // Closing a read-only directory accessor never fails meaningfully; ignore.
        }
    }

    private ParsedChangelog toModel(Path projectRoot, DatabaseChangeLog log) {
        Map<String, ChangelogLineLocator> locators = new HashMap<>();
        List<ParsedChangelog.ParsedChangeSet> changeSets = new ArrayList<>();
        for (ChangeSet changeSet : log.getChangeSets()) {
            String file = normalize(changeSet.getFilePath());
            ChangelogLineLocator locator = locators.computeIfAbsent(file, f -> locatorFor(projectRoot, f));
            int changeSetLine = locator.changeSetLine(changeSet.getId(), changeSet.getAuthor());
            List<ParsedChangelog.ParsedCreateTable> createTables = new ArrayList<>();
            // Feature 145: created names (raw, for the minus-set) + every referenced table name across all
            // changes (incl. a createTable's own getTableName), captured generically via ChangeTableReferences.
            List<String> createdNames = new ArrayList<>();
            List<String> referencedRaw = new ArrayList<>();
            for (Change change : changeSet.getChanges()) {
                if (change instanceof CreateTableChange createTable) {
                    int line = locator.createTableLine(createTable.getTableName(), changeSetLine);
                    createTables.add(new ParsedChangelog.ParsedCreateTable(
                            createTable.getTableName(),
                            createTable.getSchemaName(),
                            createTable.getCatalogName(),
                            createTable.getColumns() == null ? 0 : createTable.getColumns().size(),
                            line));
                    if (createTable.getTableName() != null && !createTable.getTableName().isBlank()) {
                        createdNames.add(createTable.getTableName());
                    }
                }
                referencedRaw.addAll(ChangeTableReferences.tableNames(change));
            }
            // referenced = referencedRaw minus created, de-duplicated on first appearance, order preserved
            // (research.md R2). LinkedHashSet tracks dedup; the published list is insertion-ordered.
            List<String> referencedTables = new ArrayList<>();
            Set<String> seen = new LinkedHashSet<>();
            for (String name : referencedRaw) {
                if (!createdNames.contains(name) && seen.add(name)) {
                    referencedTables.add(name);
                }
            }
            changeSets.add(new ParsedChangelog.ParsedChangeSet(
                    changeSet.getAuthor(), changeSet.getId(), file, changeSetLine, createTables,
                    referencedTables));
        }
        return new ParsedChangelog(changeSets);
    }

    private ChangelogLineLocator locatorFor(Path projectRoot, String relativeFile) {
        Path candidate = projectRoot.resolve(relativeFile).normalize();
        try {
            if (Files.isRegularFile(candidate)) {
                return new ChangelogLineLocator(Files.readString(candidate));
            }
        } catch (IOException ignored) {
            // Fall through to an empty locator (lines fall back to 1).
        }
        return new ChangelogLineLocator("");
    }

    private static String normalize(String path) {
        return path == null ? "" : path.replace('\\', '/');
    }

    private static String rootReason(Throwable ex) {
        Throwable current = ex;
        while (current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        String message = current.getMessage();
        return current.getClass().getSimpleName() + (message == null ? "" : ": " + message);
    }
}
