package io.effective.retrieval.plugin.properties;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.MigrationRiskFields;
import io.effective.retrieval.core.api.model.ProjectProfileRootKinds;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.sdk.FilePatternSelector;
import io.effective.retrieval.core.api.plugin.sdk.PluginRootResolver;
import io.effective.retrieval.core.api.plugin.sdk.SecretValueRedactor;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Feature 067 — emits one {@code config.property} artifact per property key found in {@code
 * .properties} files under the project's resource roots, with REAL 1-based line evidence and
 * project-root-relative paths. Generic: NO hardcoded keys/paths. Replaces the prototype stub that
 * hardcoded evidence to line {@code 1,1}.
 */
public class PropertiesArtifactExtractor {

    static final String MALFORMED_DIAGNOSTIC = "properties.malformed";
    private static final String PRODUCER = "properties";
    private static final String GENERATION_ID = "artifacts-1";
    private static final String PLUGIN_ID = "properties";
    private static final String MIGRATION_RISK_RULE_KEY = "properties.legacy-java-version";
    private static final Set<String> JAVA_VERSION_KEYS = Set.of(
            "java.version",
            "maven.compiler.source",
            "maven.compiler.target",
            "maven.compiler.release");
    private static final Pattern LEGACY_ONE_DOT_VERSION = Pattern.compile("1\\.(\\d+)(?:\\D.*)?");
    private static final Pattern LEADING_MAJOR_VERSION = Pattern.compile("(\\d+)(?:\\D.*)?");
    // Maven-standard resource roots; properties live under resources, not java source roots.
    private static final List<String> RESOURCE_ROOTS = List.of("src/main/resources", "src/test/resources");

    static final int MALFORMED_DIAGNOSTIC_LIMIT = 25;

    // G1: property VALUE indexing with mandatory key-pattern redaction (least-privilege).
    static final String REDACTED = SecretValueRedactor.REDACTED;
    static final int MAX_VALUE_LENGTH = SecretValueRedactor.DEFAULT_MAX_VALUE_LENGTH;

    public List<Artifact> extract(Path projectRoot, ExtractionContext context) {
        return extract(projectRoot, context, false);
    }

    List<Artifact> extractWithMigrationRisks(Path projectRoot, ExtractionContext context) {
        return extract(projectRoot, context, true);
    }

    private List<Artifact> extract(Path projectRoot, ExtractionContext context, boolean includeMigrationRisks) {
        if (projectRoot == null || !Files.isDirectory(projectRoot)) {
            return List.of();
        }
        if (context != null) {
            // Bound malformed-line diagnostics on pathological files (mirrors the JUnit plugin).
            context.budgetDiagnostics(MALFORMED_DIAGNOSTIC, MALFORMED_DIAGNOSTIC_LIMIT);
        }
        List<Artifact> artifacts = new ArrayList<>();
        Set<String> emittedRiskIds = new HashSet<>();
        List<Path> roots = PluginRootResolver.resolve(context == null ? null : context.projectProfile(), PLUGIN_ID,
                projectRoot, RESOURCE_ROOTS, context == null ? null : context::emit,
                ProjectProfileRootKinds.RESOURCE_MAIN,
                ProjectProfileRootKinds.RESOURCE_TEST);
        // Feature 098/100: project-wide file selection (accept-all when unset / context null → back-compat).
        // Feature 100 (FR-016): use pathAwareAcceptor (shared helper) instead of inlined lambda.
        java.util.function.Predicate<String> accept = context == null
                ? relativePath -> true
                : context.pathAwareAcceptor(projectRoot);
        // FR-020 (F-1): filePatterns is LOCKED to *.properties in v1 (not user-overridable, C-1).
        // If operator explicitly configures pluginSettings.properties.filePatterns, detect zero-match
        // and emit one bounded aggregate WARN (declared code: properties.no_roots_match).
        boolean filePatternsExplicitlyConfigured = isFilePatternsConfigured(context);
        FilePatternSelector filePatternSelector = resolveFilePatternSelector(context);
        // G1: resolved once per extract() (not per line/file) so identical inputs are byte-identical.
        List<Pattern> redactPatterns = redactKeyPatterns(context);
        int totalMatchingFiles = 0;
        for (Path root : roots) {
            // Zero-match detection walk only when the operator actually configured the knob —
            // never pay an extra per-root walk on the default path.
            if (filePatternsExplicitlyConfigured) {
                totalMatchingFiles += countMatchingFiles(root, filePatternSelector);
            }
            for (Path file : propertiesFiles(root, projectRoot, accept)) {
                read(projectRoot, file, artifacts, context, emittedRiskIds, includeMigrationRisks, redactPatterns);
            }
        }
        if (filePatternsExplicitlyConfigured && !roots.isEmpty() && totalMatchingFiles == 0
                && context != null) {
            List<String> configuredPatterns = configuredFilePatterns(context);
            context.emit(zeroMatchDiagnostic(configuredPatterns));
        }
        return artifacts;
    }

    /** Returns true iff the profile has an explicit {@code filePatterns} entry for this plugin. */
    @SuppressWarnings("unchecked")
    private static boolean isFilePatternsConfigured(ExtractionContext context) {
        if (context == null) return false;
        var profile = context.projectProfile();
        if (profile == null) return false;
        Map<String, Object> pluginSettings = profile.pluginSettings();
        if (pluginSettings == null) return false;
        Object settings = pluginSettings.get(PLUGIN_ID);
        if (!(settings instanceof Map<?, ?> m)) return false;
        return ((Map<String, Object>) m).containsKey("filePatterns");
    }

    /** Returns the explicitly configured filePatterns list (for diagnostic detail). */
    private static List<String> configuredFilePatterns(ExtractionContext context) {
        return stringListSetting(context, "filePatterns");
    }

    /**
     * Generic reader for {@code pluginSettings.properties.<subKey>} as a {@code list<string>}.
     * Blank/whitespace-only entries are filtered out (treated as absent) so an operator cannot
     * silently defeat a downstream fallback (e.g. {@link #redactKeyPatterns(ExtractionContext)}) with
     * a whitespace-only entry.
     */
    @SuppressWarnings("unchecked")
    private static List<String> stringListSetting(ExtractionContext context, String subKey) {
        if (context == null) return List.of();
        var profile = context.projectProfile();
        if (profile == null) return List.of();
        Map<String, Object> pluginSettings = profile.pluginSettings();
        if (pluginSettings == null) return List.of();
        Object settings = pluginSettings.get(PLUGIN_ID);
        if (!(settings instanceof Map<?, ?> m)) return List.of();
        Object raw = ((Map<String, Object>) m).get(subKey);
        if (!(raw instanceof List<?> rawList)) return List.of();
        return rawList.stream()
                .filter(e -> e instanceof String s && !s.isBlank())
                .map(e -> (String) e)
                .toList();
    }

    /** Resolved redact patterns: profile override (case-insensitive) or the built-in defaults. */
    private static List<Pattern> redactKeyPatterns(ExtractionContext context) {
        return SecretValueRedactor.resolveKeyPatterns(stringListSetting(context, "redactKeyPatterns")).patterns();
    }

    /** Redact-by-key (deterministic), else length-cap. Never inspects value content for secrets. */
    private static String scrubValue(String key, String value, List<Pattern> redactPatterns) {
        return SecretValueRedactor.scrub(key, value, redactPatterns);
    }

    /**
     * Resolves the FilePatternSelector for properties files.
     * filePatterns is LOCKED to *.properties in v1 — always returns the default selector.
     */
    private static FilePatternSelector resolveFilePatternSelector(ExtractionContext context) {
        return FilePatternSelector.defaultOf(List.of("*.properties"));
    }

    /** Counts files under root whose filename matches the selector (for zero-match detection). */
    private static int countMatchingFiles(Path root, FilePatternSelector selector) {
        if (!Files.isDirectory(root)) return 0;
        try (var stream = Files.walk(root)) {
            return (int) stream.filter(Files::isRegularFile)
                    .filter(p -> selector.matches(p.getFileName().toString()))
                    .count();
        } catch (IOException ex) {
            return 0;
        }
    }

    /** FR-020 (F-1): one bounded aggregate WARN when configured filePatterns matched zero files. */
    private static Diagnostic zeroMatchDiagnostic(List<String> configuredPatterns) {
        java.util.LinkedHashMap<String, Object> details = new java.util.LinkedHashMap<>();
        details.put("key", "pluginSettings." + PLUGIN_ID + ".filePatterns");
        details.put("configuredPatterns", configuredPatterns);
        return new Diagnostic(
                PLUGIN_ID + ".no_roots_match",
                DiagnosticSeverity.WARN,
                "configured filePatterns matched zero files under the resolved roots",
                List.of(), "retrieval-profile.yml", List.of(),
                "Verify that pluginSettings." + PLUGIN_ID
                        + ".filePatterns glob patterns match your actual file names; "
                        + "check the resolved roots are correct.",
                GENERATION_ID, PRODUCER, details);
    }

    private List<Path> propertiesFiles(Path root, Path projectRoot, java.util.function.Predicate<String> accept) {
        try (var stream = Files.walk(root)) {
            return stream.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(".properties"))
                    .filter(path -> accept.test(projectRoot.relativize(path).toString()))
                    .sorted()
                    .toList();
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private void read(Path projectRoot, Path file, List<Artifact> artifacts, ExtractionContext context,
            Set<String> emittedRiskIds, boolean includeMigrationRisks, List<Pattern> redactPatterns) {
        String relativePath = projectRoot.relativize(file).toString();
        List<String> lines;
        try {
            lines = Files.readAllLines(file, StandardCharsets.ISO_8859_1);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i).strip();
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("!")) {
                continue;
            }
            int lineNumber = i + 1;
            int separator = separatorIndex(line);
            // A bare key with no separator is a valid property (empty value), per java.util.Properties.
            String key = separator < 0 ? line : line.substring(0, separator).strip();
            if (key.isEmpty()) {
                // Separator present but no key (e.g. "=value") — genuinely malformed.
                if (context != null) {
                    context.emitBudgeted(malformed(relativePath, lineNumber));
                }
                continue;
            }
            String value = separator < 0 ? "" : line.substring(separator + 1).strip();
            // G1: the value is scrubbed (redacted-by-key or length-capped) before it is ever appended
            // to searchableText or exposed as a field. Evidence.snippet() stays key-only (see below).
            String scrubbed = scrubValue(key, value, redactPatterns);
            String searchableText = scrubbed.isEmpty() ? key : key + " " + scrubbed;
            // Evidence snippet/summary/name/qualifiedName remain key-only — never the raw or scrubbed value.
            Evidence evidence = new Evidence(PRODUCER, relativePath, lineNumber, lineNumber,
                    key, "Configuration property declaration", Confidence.EXACT,
                    EvidencePrecision.EXACT_LINE);
            Map<String, Object> fields = new java.util.LinkedHashMap<>();
            fields.put("key", key);
            fields.put("value", scrubbed);
            // Feature 290 (T010/FR-001/002/010/011): classify on the SCRUBBED value (redaction-safe,
            // INV-3) and stamp the curated "role" field. searchableText (below) is UNCHANGED — role
            // never enters BM25 text (INV-2).
            fields.put("role", PropertyRoleClassifier.classify(key, relativePath, scrubbed));
            Artifact property = new Artifact(ArtifactIds.configProperty(key), "config.property", "root", key, key,
                    "Configuration property " + key, searchableText, relativePath,
                    fields, PRODUCER, GENERATION_ID, List.of(evidence));
            artifacts.add(property);
            if (includeMigrationRisks) {
                Artifact risk = versionConstraintRisk(property, key, value, emittedRiskIds);
                if (risk != null) {
                    artifacts.add(risk);
                }
            }
        }
    }

    private Artifact versionConstraintRisk(Artifact property, String key, String value, Set<String> emittedRiskIds) {
        if (!JAVA_VERSION_KEYS.contains(key)) {
            return null;
        }
        Integer major = parseMajorVersion(value);
        if (major == null || major >= 17) {
            return null;
        }
        String riskId = ArtifactIds.migrationRisk(MigrationRiskFields.CATEGORY_VERSION_CONSTRAINT,
                property.id(), MIGRATION_RISK_RULE_KEY);
        if (!emittedRiskIds.add(riskId)) {
            return null;
        }
        String severity = major < 11 ? MigrationRiskFields.SEVERITY_MEDIUM : MigrationRiskFields.SEVERITY_LOW;
        Map<String, Object> detail = Map.of("key", key, "majorVersion", major);
        Map<String, Object> fields = new java.util.LinkedHashMap<>();
        fields.put(MigrationRiskFields.CATEGORY, MigrationRiskFields.CATEGORY_VERSION_CONSTRAINT);
        fields.put(MigrationRiskFields.SEVERITY, severity);
        fields.put(MigrationRiskFields.TITLE, "Legacy Java version constraint migration risk");
        fields.put(MigrationRiskFields.SOURCE_ARTIFACT_ID, property.id());
        fields.put(MigrationRiskFields.RULE_KEY, MIGRATION_RISK_RULE_KEY);
        fields.put(MigrationRiskFields.DETAIL, detail);
        Evidence sourceEvidence = property.evidence().getFirst();
        Evidence evidence = new Evidence(PRODUCER, property.sourceLocation(), sourceEvidence.lineStart(),
                sourceEvidence.lineEnd(), key, "Legacy Java version constraint", Confidence.EXACT,
                EvidencePrecision.EXACT_RANGE);
        return new Artifact(riskId, MigrationRiskFields.KIND, property.module(),
                MigrationRiskFields.CATEGORY_VERSION_CONSTRAINT,
                property.id() + ":" + MIGRATION_RISK_RULE_KEY,
                "Migration risk for Java version constraint " + key,
                "migration risk Java version constraint VERSION_CONSTRAINT " + key
                        + " major " + major + " " + property.id(),
                property.sourceLocation(), fields, PRODUCER, GENERATION_ID, List.of(evidence));
    }

    private static Integer parseMajorVersion(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.strip();
        if (trimmed.isEmpty() || trimmed.contains("${")) {
            return null;
        }
        Matcher legacy = LEGACY_ONE_DOT_VERSION.matcher(trimmed);
        if (legacy.matches()) {
            return parseInt(legacy.group(1));
        }
        Matcher leading = LEADING_MAJOR_VERSION.matcher(trimmed);
        if (leading.matches()) {
            return parseInt(leading.group(1));
        }
        return null;
    }

    private static Integer parseInt(String value) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static int separatorIndex(String line) {
        int equals = line.indexOf('=');
        int colon = line.indexOf(':');
        if (equals < 0) {
            return colon;
        }
        if (colon < 0) {
            return equals;
        }
        return Math.min(equals, colon);
    }

    private Diagnostic malformed(String relativePath, int lineNumber) {
        return new Diagnostic(MALFORMED_DIAGNOSTIC, DiagnosticSeverity.WARN,
                "Malformed property line (separator with no key) at " + relativePath + ":" + lineNumber,
                List.of(), relativePath, List.of(),
                "Use key=value or key:value, or comment the line with # or !.",
                GENERATION_ID, PRODUCER, Map.of("path", relativePath, "line", lineNumber));
    }
}
