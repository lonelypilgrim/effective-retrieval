package io.effective.retrieval.plugin.liquibase;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.plugin.sdk.FilePatternSelector;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * Feature 106: discovers Liquibase XML changelogs, parses them read-only/offline (Option A via
 * {@link LiquibaseChangelogParser}), and materializes {@code db.table} + {@code liquibase.changeset}
 * artifacts. The {@code changeset.creates_table} links are emitted in the plugin's link pass from the
 * changeset artifacts' {@code createdTableIds} field (no re-parse).
 *
 * <p>File selection (feature 098): only entry-point changelogs whose path is accepted are parsed; because the
 * library resolves {@code <include>} itself (bypassing {@code accepts}), each parsed changeSet is dropped
 * unless its defining file ({@code getFilePath()}) is also accepted — so an excluded/secret file pulled in by
 * an include contributes nothing. Exactly-once is delivered by stable ids + per-run id dedup (a child reached
 * both directly and via an include re-produces byte-identical artifacts).
 */
final class LiquibaseArtifactExtractor {
    private static final String GENERATION_ID = "artifacts-1";
    private static final Pattern DATABASE_CHANGELOG_ROOT =
            Pattern.compile("<\\s*databaseChangeLog\\b", Pattern.CASE_INSENSITIVE);
    private static final int ROOT_SNIFF_LIMIT = 64 * 1024;
    // Feature 100: default filePatterns for entry-point discovery walk (I-6: changeSetAccept unchanged).
    private static final FilePatternSelector DEFAULT_FILE_PATTERN_SELECTOR =
            FilePatternSelector.defaultOf(List.of("*.xml"));

    private final LiquibaseChangelogParser parser = new LiquibaseChangelogParser();

    record Result(List<Artifact> artifacts, List<Diagnostic> diagnostics) {
    }

    Result extract(Path projectRoot, LiquibaseConfig config, Predicate<String> accept) {
        return extract(projectRoot, config, accept, List.of(projectRoot));
    }

    Result extract(Path projectRoot, LiquibaseConfig config, Predicate<String> accept, List<Path> discoveryRoots) {
        return extract(projectRoot, config, accept, accept, discoveryRoots);
    }

    /**
     * Feature 099: entry points are real files about to be read, so {@code accept} may be a path-aware
     * (filesystem-checked) predicate. Parsed changeSet file paths are LIBRARY-resolved (often
     * resource-root-relative via searchPath, e.g. {@code org/openmrs/tables.xml}) and may not exist
     * relative to the project root — {@code changeSetAccept} must therefore be a pure selector check.
     */
    Result extract(Path projectRoot, LiquibaseConfig config, Predicate<String> accept,
            Predicate<String> changeSetAccept, List<Path> discoveryRoots) {
        Map<String, Artifact> artifactsById = new LinkedHashMap<>();
        List<Diagnostic> diagnostics = new ArrayList<>();
        int[] parseFailures = {0};
        int[] blankNames = {0};

        // Feature 108: resolve the configured searchPath resource roots, dropping escaping/non-existent ones
        // (least-privilege) and emitting ONE aggregate liquibase.malformed_settings WARN if any were skipped
        // (shape-level OR filesystem-level). Owned here because the extractor holds projectRoot + diagnostics.
        List<Path> searchRoots = resolveSearchRoots(projectRoot, config, diagnostics);

        // Feature 100: resolve the filePatterns selector from config for entry-point discovery (I-6).
        boolean filePatternsExplicitlyConfigured = !config.filePatterns().isEmpty();
        FilePatternSelector filePatternSelector = resolveFilePatternSelector(config, diagnostics);

        List<String> discoveredEntryPoints = entryPoints(projectRoot, config, accept, discoveryRoots,
                filePatternSelector);
        // FR-020 (F-1): if filePatterns was EXPLICITLY configured AND the discovery walk matched zero
        // files (before content sniff) across all scanned roots, emit ONE aggregate WARN.
        // Applies to discovery mode only — explicit changelogs bypass filePatterns entirely (I-6).
        if (filePatternsExplicitlyConfigured && !config.hasExplicitChangelogs()) {
            int totalNameMatches = countNameMatchingFiles(projectRoot, discoveryRoots, filePatternSelector);
            if (!discoveryRoots.isEmpty() && totalNameMatches == 0) {
                diagnostics.add(zeroMatchDiagnostic(config.filePatterns()));
            }
        }
        for (String entryPoint : discoveredEntryPoints) {
            LiquibaseChangelogParser.ParseResult parsed = parser.parse(projectRoot, entryPoint, searchRoots);
            if (parsed.failed()) {
                parseFailures[0]++;
                if (parseFailures[0] <= 1) {
                    diagnostics.add(parseFailure(entryPoint, parsed.failureReason()));
                }
                continue;
            }
            materialize(parsed.changelog(), changeSetAccept, artifactsById, blankNames);
        }

        appendBudgetedTail(diagnostics, LiquibaseDiagnosticCodes.PARSE_FAILURE, parseFailures[0]);
        appendBudgetedTail(diagnostics, LiquibaseDiagnosticCodes.BLANK_TABLE_NAME, blankNames[0]);
        return new Result(new ArrayList<>(artifactsById.values()), diagnostics);
    }

    /**
     * Resolve each configured {@code searchPath} entry under {@code projectRoot}
     * ({@code toAbsolutePath().normalize()}), dropping entries that escape the project root or do not exist
     * as a directory (least-privilege). Counts shape-level malformation ({@code searchPathMalformed}) too.
     * Emits EXACTLY ONE budgeted {@code liquibase.malformed_settings} WARN per run when {@code skipped > 0}
     * (single aggregate; NOT routed through {@link #appendBudgetedTail}). Never throws.
     */
    private List<Path> resolveSearchRoots(Path projectRoot, LiquibaseConfig config,
            List<Diagnostic> diagnostics) {
        Path base = projectRoot.toAbsolutePath().normalize();
        List<Path> resolved = new ArrayList<>();
        int skipped = config.searchPathMalformed() ? 1 : 0;
        for (String entry : config.searchPath()) {
            Path candidate = base.resolve(entry).toAbsolutePath().normalize();
            if (!candidate.startsWith(base) || !Files.isDirectory(candidate)) {
                skipped++;
                continue;
            }
            // The project root is ALREADY the first accessor root; adding it again (e.g. searchPath: ["."])
            // would make every project-root-relative include ambiguous ("Found 2 files"). Skip duplicates so
            // the composite stays unambiguous. Not counted as a malformation — it is a harmless no-op.
            if (candidate.equals(base) || resolved.contains(candidate)) {
                continue;
            }
            resolved.add(candidate);
        }
        if (skipped > 0) {
            diagnostics.add(new Diagnostic(LiquibaseDiagnosticCodes.MALFORMED_SETTINGS,
                    DiagnosticSeverity.WARN,
                    skipped + " liquibase.searchPath setting/entry(ies) were malformed or unsafe and were "
                            + "skipped (non-list, blank, escaping the project root, or non-existent)",
                    List.of(), null, List.of(),
                    "Use a list of existing project-root-relative resource-root paths under pluginSettings."
                            + "liquibase.searchPath", GENERATION_ID, LiquibaseDiagnosticCodes.PRODUCER,
                    Map.of("skippedCount", skipped)));
        }
        return resolved;
    }

    private void materialize(ParsedChangelog changelog, Predicate<String> accept,
            Map<String, Artifact> artifactsById, int[] blankNames) {
        for (ParsedChangelog.ParsedChangeSet changeSet : changelog.changeSets()) {
            // Drop changeSets whose defining file is excluded/secret (library-followed <include> bypass).
            if (!accept.test(changeSet.file())) {
                continue;
            }
            List<String> createdTableIds = new ArrayList<>();
            List<Integer> createdTableLines = new ArrayList<>();
            // Feature 108: the created tables' faithful display names, deduplicated in LOCK-STEP with the ids
            // (same membership) so a table-name query reaches the changeset (FR-001/FR-002/FR-004).
            List<String> createdTableNames = new ArrayList<>();
            for (ParsedChangelog.ParsedCreateTable createTable : changeSet.createTables()) {
                Artifact table = LiquibaseTableArtifactFactory.tableArtifact(createTable, changeSet.file(),
                        GENERATION_ID);
                if (table == null) {
                    blankNames[0]++;
                    continue;
                }
                artifactsById.putIfAbsent(table.id(), table);
                if (!createdTableIds.contains(table.id())) {
                    createdTableIds.add(table.id());
                    createdTableLines.add(createTable.line());
                    // The db.table artifact's name is DatabaseTableIdentity.table().original() — the faithful
                    // human display name (NOT the uppercased id). Threaded straight through (D1).
                    createdTableNames.add(table.name());
                }
            }
            Artifact changesetArtifact = LiquibaseChangesetArtifactFactory.changesetArtifact(
                    changeSet, createdTableIds, createdTableLines, createdTableNames, GENERATION_ID);
            artifactsById.putIfAbsent(changesetArtifact.id(), changesetArtifact);
        }
    }

    /** Counts files matching the name selector across discovery roots (for zero-match detection). */
    private static int countNameMatchingFiles(Path projectRoot, List<Path> discoveryRoots,
            FilePatternSelector filePatternSelector) {
        Path base = projectRoot.toAbsolutePath().normalize();
        List<Path> roots = discoveryRoots == null || discoveryRoots.isEmpty()
                ? List.of(projectRoot)
                : discoveryRoots;
        int count = 0;
        for (Path root : roots) {
            if (root == null) continue;
            Path normalizedRoot = root.toAbsolutePath().normalize();
            if (!normalizedRoot.startsWith(base) || !Files.isDirectory(normalizedRoot)) continue;
            try (var stream = Files.walk(normalizedRoot)) {
                count += (int) stream.filter(Files::isRegularFile)
                        .filter(path -> filePatternSelector.matches(path.getFileName().toString()))
                        .count();
            } catch (IOException ex) {
                // silently skip unreadable directories
            }
        }
        return count;
    }

    /** FR-020 (F-1): one bounded aggregate WARN when configured filePatterns matched zero files. */
    private static Diagnostic zeroMatchDiagnostic(List<String> configuredPatterns) {
        java.util.Map<String, Object> details = new java.util.LinkedHashMap<>();
        details.put("key", "pluginSettings." + LiquibaseDiagnosticCodes.PRODUCER + ".filePatterns");
        details.put("configuredPatterns", configuredPatterns);
        return new Diagnostic(
                LiquibaseDiagnosticCodes.PRODUCER + ".no_roots_match",
                DiagnosticSeverity.WARN,
                "configured filePatterns matched zero files under the resolved roots",
                List.of(), "retrieval-profile.yml", List.of(),
                "Verify that pluginSettings." + LiquibaseDiagnosticCodes.PRODUCER
                        + ".filePatterns glob patterns match your actual file names; "
                        + "check the resolved roots are correct.",
                GENERATION_ID, LiquibaseDiagnosticCodes.PRODUCER, details);
    }

    private static FilePatternSelector resolveFilePatternSelector(
            LiquibaseConfig config, List<Diagnostic> diagnostics) {
        List<String> patterns = config.filePatterns();
        if (patterns.isEmpty()) return DEFAULT_FILE_PATTERN_SELECTOR;
        FilePatternSelector override = FilePatternSelector.of(
                LiquibaseDiagnosticCodes.PRODUCER, patterns, diagnostics::add);
        return override != null ? override : DEFAULT_FILE_PATTERN_SELECTOR;
    }

    private List<String> entryPoints(
            Path projectRoot, LiquibaseConfig config, Predicate<String> accept, List<Path> discoveryRoots,
            FilePatternSelector filePatternSelector) {
        if (config.hasExplicitChangelogs()) {
            List<String> explicit = new ArrayList<>();
            for (String changelog : config.changelogs()) {
                if (accept.test(changelog) && Files.isRegularFile(projectRoot.resolve(changelog))) {
                    explicit.add(changelog);
                }
            }
            return explicit;
        }
        return discoverChangelogs(projectRoot, discoveryRoots, accept, filePatternSelector);
    }

    private List<String> discoverChangelogs(Path projectRoot, List<Path> discoveryRoots, Predicate<String> accept,
            FilePatternSelector filePatternSelector) {
        Path base = projectRoot.toAbsolutePath().normalize();
        List<Path> roots = discoveryRoots == null || discoveryRoots.isEmpty()
                ? List.of(projectRoot)
                : discoveryRoots;
        Set<String> changelogs = new LinkedHashSet<>();
        for (Path root : roots) {
            if (root == null) {
                continue;
            }
            Path normalizedRoot = root.toAbsolutePath().normalize();
            if (!normalizedRoot.startsWith(base) || !Files.isDirectory(normalizedRoot)) {
                continue;
            }
            try (var stream = Files.walk(normalizedRoot)) {
                stream.filter(Files::isRegularFile)
                        .filter(path -> filePatternSelector.matches(path.getFileName().toString()))
                        .map(path -> base.relativize(path.toAbsolutePath().normalize()).toString()
                                .replace('\\', '/'))
                        .filter(accept)
                        .filter(relative -> looksLikeChangelog(projectRoot.resolve(relative)))
                        .forEach(changelogs::add);
            } catch (IOException ex) {
                throw new IllegalStateException("Failed to scan for Liquibase changelogs", ex);
            }
        }
        return changelogs.stream().sorted().toList();
    }

    /** Cheap signature pre-check so non-changelog {@code .xml} is skipped without parse_failure spam. */
    private boolean looksLikeChangelog(Path file) {
        try {
            return DATABASE_CHANGELOG_ROOT.matcher(readHead(file)).find();
        } catch (IOException ex) {
            return false;
        }
    }

    private String readHead(Path file) throws IOException {
        // Read only a bounded prefix (root-element sniff) so a huge XML is not fully loaded just to skip it.
        try (var in = Files.newInputStream(file)) {
            byte[] head = new byte[ROOT_SNIFF_LIMIT];
            int read = 0;
            int n;
            while (read < head.length && (n = in.read(head, read, head.length - read)) != -1) {
                read += n;
            }
            return new String(head, 0, read, StandardCharsets.UTF_8);
        }
    }

    private Diagnostic parseFailure(String file, String reason) {
        // Feature 338: the changelog failed to parse, so no line was ever located — the 1 below is a
        // whole-file placeholder standing in for "somewhere in this file", not a located line.
        Evidence evidence = new Evidence(LiquibaseDiagnosticCodes.PRODUCER, file, 1, null, "",
                "parse_failure", Confidence.INFERRED, EvidencePrecision.FILE_LEVEL);
        return new Diagnostic(LiquibaseDiagnosticCodes.PARSE_FAILURE, DiagnosticSeverity.WARN,
                "Liquibase changelog could not be parsed: " + reason, List.of(), file, List.of(evidence),
                "Check the changelog is valid Liquibase XML and uses only local schemas", GENERATION_ID,
                LiquibaseDiagnosticCodes.PRODUCER, Map.of("reason", reason, "sourcePath", file));
    }

    // Aggregate-tail diagnostic: when more than one occurrence happened, append one summary diagnostic with
    // the omitted count so large repos do not drown agents in per-file/per-element warnings (098/028 budget).
    private void appendBudgetedTail(List<Diagnostic> diagnostics, String code, int total) {
        if (code.equals(LiquibaseDiagnosticCodes.BLANK_TABLE_NAME) && total > 0) {
            diagnostics.add(new Diagnostic(code, DiagnosticSeverity.WARN,
                    total + " createTable element(s) had a blank tableName and were skipped", List.of(), null,
                    List.of(), "Provide a non-blank tableName", GENERATION_ID,
                    LiquibaseDiagnosticCodes.PRODUCER, Map.of("count", total)));
        } else if (code.equals(LiquibaseDiagnosticCodes.PARSE_FAILURE) && total > 1) {
            diagnostics.add(new Diagnostic(code, DiagnosticSeverity.WARN,
                    (total - 1) + " additional changelog(s) failed to parse", List.of(), null, List.of(),
                    "Check the changelogs are valid Liquibase XML", GENERATION_ID,
                    LiquibaseDiagnosticCodes.PRODUCER, Map.of("omittedCount", total - 1)));
        }
    }
}
