package io.effective.retrieval.javaparse;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * Feature 241 (FR-011/FR-012/FR-015, contracts/java-parse-settings.md): typed reader for the optional
 * {@code java-parse} project-profile settings block. Mirrors {@code JavaSourceSettings}/{@code
 * StrutsSettings}: read from the narrowed sub-map {@code pluginSettings.java-parse}, parse each knob to
 * its typed value with a default, and emit exactly one {@code java.parse.malformed_settings} WARN per
 * malformed/wrong-typed key naming the key + its defaulted fallback (never abort indexing).
 *
 * <p>An absent block ⇒ everything auto-resolves: {@code languageLevel=auto}, {@code backend=javaparser},
 * {@code enrichers.asm=AUTO}, {@code enrichers.symbolSolver} unset (so the legacy
 * {@code java-source.symbolSolver} is honored downstream), empty root/jar lists ⇒ auto-discovery.
 *
 * <p>Knobs:
 * <ul>
 *   <li>{@code languageLevel} — {@code "auto"} or an explicit level token; default {@code "auto"}.</li>
 *   <li>{@code backend} — only {@code "javaparser"} is supported (an unsupported value is rejected
 *       downstream by {@link ParseService} with {@code java.parse.unsupported_backend}); default
 *       {@code "javaparser"}.</li>
 *   <li>{@code enrichers.asm} — {@code "auto"}/{@code "on"}/{@code "off"}; default {@code AUTO}.</li>
 *   <li>{@code enrichers.symbolSolver} — {@code "on"}/{@code "off"}; ABSENT when the key is not set, so
 *       the legacy {@code java-source.symbolSolver} can be honored silently (no precedence diagnostic).</li>
 *   <li>{@code parseUncacheMinBytes} — the comment-attribution threshold: files at/above this size
 *       are parsed without comment attribution; {@code 0} attributes comments on every file. The name
 *       is historical: since feature 484 it has no effect on caching (no wipe, no exclusion).</li>
 *   <li>{@code parseMaxFileBytes} — files at/above this size are not parsed; {@code 0} = never
 *       refuse (feature 347).</li>
 *   <li>{@code bytecodeRoots} / {@code dependencyJars} — lists of path strings; empty ⇒ auto-discovery.</li>
 *   <li>{@code parseCacheMaxEntries} — cap on the number of parsed units the run's cache admits;
 *       {@code 0} = no entry cap; default {@value #DEFAULT_PARSE_CACHE_MAX_ENTRIES}. The byte budget
 *       always applies too, and nothing is ever evicted (feature 484). No setting restores a
 *       heap-unbounded cache.</li>
 *   <li>{@code parseCacheHeapShare} — the share of the maximum heap the cache's source-byte budget
 *       is derived from; valid {@code (0, 0.9]}; default {@value #DEFAULT_PARSE_CACHE_HEAP_SHARE}
 *       (feature 484).</li>
 * </ul>
 */
public final class JavaParseSettings {

    /** The {@code pluginSettings} key for the parse-seam block. */
    public static final String KEY = "java-parse";

    static final String SOURCE_LOCATION = "retrieval-profile.yml";
    static final String GENERATION_ID = "artifacts-1";

    static final String DEFAULT_LANGUAGE_LEVEL = "auto";
    static final String DEFAULT_BACKEND = JavaParserBackend.ID;
    /**
     * Cap on admitted parse-cache units. Sentinel {@code 0} means <b>no entry cap</b>: the byte
     * budget still applies. Feature 484 changed both the meaning and the default (it was a 512-entry
     * LRU, and {@code 0} meant heap-unbounded; no setting restores that). The smallest positive bound,
     * {@code 1}, keeps a single unit, deliberately NOT a second sentinel.
     */
    public static final int DEFAULT_PARSE_CACHE_MAX_ENTRIES = 0;

    /**
     * The comment-attribution threshold: files at or above this size are parsed without comment
     * attribution (347 FR-014). Sentinel {@code 0} attributes comments on every file. The key's name
     * is historical: feature 484 removed its caching role, so it neither clears the cache nor keeps a
     * unit out of it.
     */
    public static final long DEFAULT_PARSE_UNCACHE_MIN_BYTES = 64L * 1024;

    /**
     * Feature 484: the share of the maximum heap the parse cache's source-byte budget is derived
     * from. Measured 2026-11-22 (FR-006, research R7, task T031): of the candidates 0.4–0.7, only 0.4
     * keeps CAMEL 3.7.4 and 3.15.0 within every SC-003 bound at {@code -Xmx4g}; from 0.5 up, old-gen
     * occupancy after GC exceeds both 85% of the heap and the pre-change figure. See
     * {@code specs/484-scan-resistant-parse-cache/measurements/heap-share.json}. Pinned by
     * {@code ParseCacheConstantsPinTest}.
     */
    public static final double DEFAULT_PARSE_CACHE_HEAP_SHARE = 0.4;

    /** Feature 484: the largest accepted {@code parseCacheHeapShare}. */
    public static final double MAX_PARSE_CACHE_HEAP_SHARE = 0.9;

    /**
     * Files at or above this size are not handed to the parser. Sentinel {@code 0} means
     * <b>never refuse</b> — the historical unbounded-size behaviour, including the absence of the
     * refusal diagnostic.
     *
     * <p>512 KiB since feature 379's pre-registered cap ladder returned {@code RAISE-DEFAULT} at
     * 524288 bytes on camel and nifi at {@code -Xmx4g}: every pass condition met, no new refusal, peak
     * RSS and wall time within bounds ({@code specs/379-parse-skip-cap-recall-recovery/measurements/
     * verdict.json}). Feature 347 introduced the cap at 128 KiB without isolating its effect.
     */
    public static final long DEFAULT_PARSE_MAX_FILE_BYTES = 512L * 1024;

    /** Per-enricher activation posture. */
    public enum EnricherActivation {
        AUTO,
        ON,
        OFF
    }

    private final String languageLevel;
    private final String backend;
    private final EnricherActivation asmActivation;
    private final Optional<Boolean> symbolSolverOverride;
    private final List<String> bytecodeRoots;
    private final List<String> dependencyJars;
    private final List<String> externalDependencyRoots;
    private final int parseCacheMaxEntries;
    private final long parseUncacheMinBytes;
    private final long parseMaxFileBytes;
    private final double parseCacheHeapShare;

    private JavaParseSettings(String languageLevel, String backend, EnricherActivation asmActivation,
            Optional<Boolean> symbolSolverOverride, List<String> bytecodeRoots, List<String> dependencyJars,
            List<String> externalDependencyRoots, int parseCacheMaxEntries, long parseUncacheMinBytes,
            long parseMaxFileBytes, double parseCacheHeapShare) {
        this.languageLevel = languageLevel;
        this.backend = backend;
        this.asmActivation = asmActivation;
        this.symbolSolverOverride = symbolSolverOverride;
        this.bytecodeRoots = List.copyOf(bytecodeRoots);
        this.dependencyJars = List.copyOf(dependencyJars);
        this.externalDependencyRoots = List.copyOf(externalDependencyRoots);
        this.parseCacheMaxEntries = parseCacheMaxEntries;
        this.parseUncacheMinBytes = parseUncacheMinBytes;
        this.parseMaxFileBytes = parseMaxFileBytes;
        this.parseCacheHeapShare = parseCacheHeapShare;
    }

    /** All-auto defaults (absent/empty block). */
    public static final JavaParseSettings DEFAULT = new JavaParseSettings(DEFAULT_LANGUAGE_LEVEL,
            DEFAULT_BACKEND, EnricherActivation.AUTO, Optional.empty(), List.of(), List.of(), List.of(),
            DEFAULT_PARSE_CACHE_MAX_ENTRIES, DEFAULT_PARSE_UNCACHE_MIN_BYTES, DEFAULT_PARSE_MAX_FILE_BYTES,
            DEFAULT_PARSE_CACHE_HEAP_SHARE);

    /** The {@code java-parse.languageLevel} value ({@code "auto"} when unset/malformed). */
    public String languageLevel() {
        return languageLevel;
    }

    /** The {@code java-parse.languageLevel} value when explicit (not {@code "auto"}), else empty. */
    public Optional<String> explicitLanguageLevel() {
        return DEFAULT_LANGUAGE_LEVEL.equalsIgnoreCase(languageLevel) ? Optional.empty()
                : Optional.of(languageLevel);
    }

    /** The {@code java-parse.backend} value ({@code "javaparser"} when unset/malformed). */
    public String backend() {
        return backend;
    }

    /** The {@code java-parse.enrichers.asm} activation posture (AUTO when unset/malformed). */
    public EnricherActivation asmActivation() {
        return asmActivation;
    }

    /**
     * The {@code java-parse.enrichers.symbolSolver} override, or empty when the key is ABSENT so the
     * legacy {@code java-source.symbolSolver} is honored silently.
     */
    public Optional<Boolean> symbolSolverOverride() {
        return symbolSolverOverride;
    }

    /** Explicit {@code java-parse.bytecodeRoots} path strings; empty ⇒ auto-discovery. */
    public List<String> bytecodeRoots() {
        return bytecodeRoots;
    }

    /** Explicit {@code java-parse.dependencyJars} path strings; empty ⇒ auto-discovery. */
    public List<String> dependencyJars() {
        return dependencyJars;
    }

    /**
     * Feature 260 (FR-001/A8): the OPTIONAL allowlist of external dependency-jar root directories
     * ({@code java-parse.externalDependencyRoots}). Empty (absent or {@code []}) ⇒ no roots in effect, so
     * out-of-projectRoot jar/bytecode paths are denied (default-deny). Declared absolute directories under
     * which out-of-tree dependency jars may be read by the {@link io.effective.retrieval.javaparse.enrich.ExternalRootGuard}.
     */
    public List<String> externalDependencyRoots() {
        return externalDependencyRoots;
    }

    /**
     * {@code java-parse.parseCacheMaxEntries}: the cap on admitted {@code ParsedUnit}s. {@code 0} is
     * no entry cap (the byte budget still applies). Default {@value #DEFAULT_PARSE_CACHE_MAX_ENTRIES}.
     */
    public int parseCacheMaxEntries() {
        return parseCacheMaxEntries;
    }

    /**
     * {@code java-parse.parseCacheHeapShare}: the heap share the cache budget is derived from, in
     * {@code (0, 0.9]}. Default {@value #DEFAULT_PARSE_CACHE_HEAP_SHARE}.
     */
    public double parseCacheHeapShare() {
        return parseCacheHeapShare;
    }

    /**
     * {@code java-parse.parseUncacheMinBytes}: the comment-attribution threshold. Files at or above
     * this size are parsed without comment attribution; {@code 0} attributes comments on every file.
     * The name is historical: it no longer controls caching. Default
     * {@value #DEFAULT_PARSE_UNCACHE_MIN_BYTES}.
     */
    public long parseUncacheMinBytes() {
        return parseUncacheMinBytes;
    }

    /**
     * {@code java-parse.parseMaxFileBytes}: files at or above this size are not parsed. {@code 0}
     * means never refuse. Default {@value #DEFAULT_PARSE_MAX_FILE_BYTES}.
     */
    public long parseMaxFileBytes() {
        return parseMaxFileBytes;
    }

    /**
     * Parse the {@code java-parse} block from a profile. {@code diagnosticSink} receives one
     * {@code java.parse.malformed_settings} WARN per malformed key.
     */
    @SuppressWarnings("unchecked")
    public static JavaParseSettings from(ProjectProfile profile, Consumer<Diagnostic> diagnosticSink) {
        Consumer<Diagnostic> sink = diagnosticSink == null ? d -> { } : diagnosticSink;
        if (profile == null || profile.pluginSettings() == null || profile.pluginSettings().isEmpty()) {
            return DEFAULT;
        }
        Object raw = profile.pluginSettings().get(KEY);
        if (raw == null) {
            return DEFAULT;
        }
        if (!(raw instanceof Map<?, ?> map)) {
            emit(sink, KEY, simpleType(raw), "a Map", "<all defaults>",
                    "Set pluginSettings.java-parse to a Map of java-parse settings; using defaults.");
            return DEFAULT;
        }
        Map<String, Object> block = (Map<String, Object>) map;

        String languageLevel = parseString(block, "languageLevel", DEFAULT_LANGUAGE_LEVEL, sink);
        String backend = parseString(block, "backend", DEFAULT_BACKEND, sink);

        Map<String, Object> enrichers = parseEnrichers(block, sink);
        EnricherActivation asm = parseAsmActivation(enrichers, sink);
        Optional<Boolean> symbolSolver = parseSymbolSolver(enrichers, sink);

        List<String> bytecodeRoots = parseStringList(block, "bytecodeRoots", sink);
        List<String> dependencyJars = parseStringList(block, "dependencyJars", sink);
        List<String> externalDependencyRoots = parseStringList(block, "externalDependencyRoots", sink);
        int parseCacheMaxEntries = parseNonNegativeInt(block, "parseCacheMaxEntries",
                DEFAULT_PARSE_CACHE_MAX_ENTRIES, "a non-negative integer (0 = no entry cap)", sink);
        double parseCacheHeapShare = parseShare(block, "parseCacheHeapShare", DEFAULT_PARSE_CACHE_HEAP_SHARE, sink);
        long parseUncacheMinBytes = parseNonNegativeLong(block, "parseUncacheMinBytes",
                DEFAULT_PARSE_UNCACHE_MIN_BYTES, sink);
        long parseMaxFileBytes = parseNonNegativeLong(block, "parseMaxFileBytes",
                DEFAULT_PARSE_MAX_FILE_BYTES, sink);
        // FR-012a: the uncache threshold must sit strictly below the parse cap, or the band between
        // them cannot exist. An inverted pair is a malformed CONFIGURATION rather than a malformed
        // value, so it reports against both keys and restores both defaults — silently honouring one
        // of two contradictory numbers is how an operator ends up with a cap they did not ask for.
        if (parseMaxFileBytes > 0 && parseUncacheMinBytes >= parseMaxFileBytes) {
            emit(sink, KEY + ".parseUncacheMinBytes",
                    parseUncacheMinBytes + " with parseMaxFileBytes=" + parseMaxFileBytes,
                    "a value strictly below java-parse.parseMaxFileBytes",
                    DEFAULT_PARSE_UNCACHE_MIN_BYTES + "/" + DEFAULT_PARSE_MAX_FILE_BYTES,
                    "Set java-parse.parseUncacheMinBytes below java-parse.parseMaxFileBytes; "
                            + "using " + DEFAULT_PARSE_UNCACHE_MIN_BYTES + "/" + DEFAULT_PARSE_MAX_FILE_BYTES + ".");
            parseUncacheMinBytes = DEFAULT_PARSE_UNCACHE_MIN_BYTES;
            parseMaxFileBytes = DEFAULT_PARSE_MAX_FILE_BYTES;
        }

        return new JavaParseSettings(languageLevel, backend, asm, symbolSolver, bytecodeRoots, dependencyJars,
                externalDependencyRoots, parseCacheMaxEntries, parseUncacheMinBytes, parseMaxFileBytes,
                parseCacheHeapShare);
    }

    private static String parseString(Map<String, Object> block, String key, String defaultValue,
            Consumer<Diagnostic> sink) {
        Object raw = block.get(key);
        if (raw == null) {
            return defaultValue;
        }
        if (raw instanceof String s && !s.isBlank()) {
            return s.trim();
        }
        emit(sink, KEY + "." + key, simpleType(raw), "a non-blank String", defaultValue,
                "Set java-parse." + key + " to a string; using '" + defaultValue + "'.");
        return defaultValue;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> parseEnrichers(Map<String, Object> block, Consumer<Diagnostic> sink) {
        Object raw = block.get("enrichers");
        if (raw == null) {
            return Map.of();
        }
        if (raw instanceof Map<?, ?> map) {
            return (Map<String, Object>) map;
        }
        emit(sink, KEY + ".enrichers", simpleType(raw), "a Map", "<all auto>",
                "Set java-parse.enrichers to a Map of per-enricher activation; using auto.");
        return Map.of();
    }

    private static EnricherActivation parseAsmActivation(Map<String, Object> enrichers, Consumer<Diagnostic> sink) {
        Object raw = enrichers.get("asm");
        if (raw == null) {
            return EnricherActivation.AUTO;
        }
        if (raw instanceof String s) {
            switch (s.trim().toLowerCase(java.util.Locale.ROOT)) {
                case "auto":
                    return EnricherActivation.AUTO;
                case "on":
                    return EnricherActivation.ON;
                case "off":
                    return EnricherActivation.OFF;
                default:
                    break;
            }
        }
        emit(sink, KEY + ".enrichers.asm", describe(raw), "one of auto/on/off", "auto",
                "Set java-parse.enrichers.asm to auto, on, or off; using auto.");
        return EnricherActivation.AUTO;
    }

    private static Optional<Boolean> parseSymbolSolver(Map<String, Object> enrichers, Consumer<Diagnostic> sink) {
        Object raw = enrichers.get("symbolSolver");
        if (raw == null) {
            return Optional.empty();
        }
        if (raw instanceof String s) {
            switch (s.trim().toLowerCase(java.util.Locale.ROOT)) {
                case "on":
                    return Optional.of(Boolean.TRUE);
                case "off":
                    return Optional.of(Boolean.FALSE);
                default:
                    break;
            }
        }
        emit(sink, KEY + ".enrichers.symbolSolver", describe(raw), "one of on/off", "off",
                "Set java-parse.enrichers.symbolSolver to on or off; using off.");
        return Optional.empty();
    }

    private static List<String> parseStringList(Map<String, Object> block, String key, Consumer<Diagnostic> sink) {
        Object raw = block.get(key);
        if (raw == null) {
            return List.of();
        }
        if (!(raw instanceof List<?> list)) {
            emit(sink, KEY + "." + key, simpleType(raw), "a List of strings", "[]",
                    "Set java-parse." + key + " to a list of path strings; using auto-discovery.");
            return List.of();
        }
        List<String> parsed = new ArrayList<>(list.size());
        for (Object element : list) {
            if (element instanceof String s && !s.isBlank()) {
                parsed.add(s.trim());
            } else {
                emit(sink, KEY + "." + key,
                        element == null ? "null" : element.getClass().getSimpleName(),
                        "a List of non-blank strings", "[]",
                        "Set java-parse." + key + " to a list of path strings; using auto-discovery.");
                return List.of();
            }
        }
        return parsed;
    }

    private static int parseNonNegativeInt(Map<String, Object> block, String key, int defaultValue,
            String expected, Consumer<Diagnostic> sink) {
        Object raw = block.get(key);
        if (raw == null) {
            // Same rule as parseNonNegativeLong: an ABSENT key means "use the default" and is
            // silent, but a key PRESENT with a null value is a line the operator wrote and got
            // wrong. Without this, `parseMaxFileBytes:` warned and `parseCacheMaxEntries:` did not
            // — the same mistake in the same block, reported for one key and swallowed for another.
            if (block.containsKey(key)) {
                emit(sink, KEY + "." + key, "null", expected,
                        Integer.toString(defaultValue),
                        "Give java-parse." + key + " a value or remove the line; using "
                                + defaultValue + ".");
            }
            return defaultValue;
        }
        if (raw instanceof Number number) {
            long value = number.longValue();
            if (value >= 0 && value <= Integer.MAX_VALUE && (double) number.doubleValue() == value) {
                return (int) value;
            }
        } else if (raw instanceof String s && !s.isBlank()) {
            try {
                int value = Integer.parseInt(s.trim());
                if (value >= 0) {
                    return value;
                }
            } catch (NumberFormatException ignored) {
                // fall through to the malformed diagnostic
            }
        }
        emit(sink, KEY + "." + key, describe(raw), expected,
                Integer.toString(defaultValue),
                "Set java-parse." + key + " to a non-negative integer; using " + defaultValue + ".");
        return defaultValue;
    }

    /**
     * Feature 484 (FR-010): a decimal in {@code (0, MAX_PARSE_CACHE_HEAP_SHARE]}. Numbers and numeric
     * strings are accepted. {@code 0} is rejected rather than read as "cache nothing":
     * {@code parseCacheMaxEntries: 1} already says that, and 347 FR-007a forbids a second sentinel.
     * A present-but-null key warns, the same rule as the integer keys.
     */
    private static double parseShare(Map<String, Object> block, String key, double defaultValue,
            Consumer<Diagnostic> sink) {
        String expected = "a decimal greater than 0 and at most " + MAX_PARSE_CACHE_HEAP_SHARE;
        Object raw = block.get(key);
        if (raw == null) {
            if (block.containsKey(key)) {
                emit(sink, KEY + "." + key, "null", expected, Double.toString(defaultValue),
                        "Give java-parse." + key + " a value or remove the line; using " + defaultValue + ".");
            }
            return defaultValue;
        }
        double value = Double.NaN;
        if (raw instanceof Number number) {
            value = number.doubleValue();
        } else if (raw instanceof String s && !s.isBlank()) {
            try {
                value = Double.parseDouble(s.trim());
            } catch (NumberFormatException ignored) {
                // fall through to the malformed diagnostic
            }
        }
        if (value > 0 && value <= MAX_PARSE_CACHE_HEAP_SHARE) {
            return value;
        }
        emit(sink, KEY + "." + key, describe(raw), expected, Double.toString(defaultValue),
                "Set java-parse." + key + " to " + expected + "; using " + defaultValue + ".");
        return defaultValue;
    }

    private static long parseNonNegativeLong(Map<String, Object> block, String key, long defaultValue,
            Consumer<Diagnostic> sink) {
        Object raw = block.get(key);
        if (raw == null) {
            // An ABSENT key means "use the default" and is silent. A key that is PRESENT with a null
            // value is a YAML line the operator wrote and got wrong (`parseMaxFileBytes:` with
            // nothing after it), and silently defaulting it hides the mistake.
            if (block.containsKey(key)) {
                emit(sink, KEY + "." + key, "null", "a non-negative integer number of bytes",
                        Long.toString(defaultValue),
                        "Give java-parse." + key + " a value or remove the line; using "
                                + defaultValue + ".");
            }
            return defaultValue;
        }
        if (raw instanceof Number number) {
            long value = number.longValue();
            if (value >= 0 && (double) number.doubleValue() == value) {
                return value;
            }
        } else if (raw instanceof String s && !s.isBlank()) {
            try {
                long value = Long.parseLong(s.trim());
                if (value >= 0) {
                    return value;
                }
            } catch (NumberFormatException ignored) {
                // fall through to the malformed diagnostic
            }
        }
        emit(sink, KEY + "." + key, describe(raw), "a non-negative integer number of bytes",
                Long.toString(defaultValue),
                "Set java-parse." + key + " to a non-negative integer; using " + defaultValue + ".");
        return defaultValue;
    }

    private static void emit(Consumer<Diagnostic> sink, String key, String observed, String expected,
            String defaulted, String recoveryHint) {
        sink.accept(new Diagnostic(
                JavaParseDiagnosticCodes.MALFORMED_SETTINGS,
                DiagnosticSeverity.WARN,
                "Malformed java-parse setting '" + key + "': expected " + expected + " but observed "
                        + observed + "; falling back to '" + defaulted + "'.",
                List.of(),
                SOURCE_LOCATION,
                List.of(),
                recoveryHint,
                GENERATION_ID,
                JavaParseDiagnosticCodes.PRODUCER,
                Map.of("key", key, "value", observed, "defaulted", defaulted)));
    }

    private static String describe(Object raw) {
        if (raw instanceof String s) {
            return "'" + s + "'";
        }
        return simpleType(raw);
    }

    private static String simpleType(Object raw) {
        if (raw == null) {
            return "null";
        }
        if (raw instanceof List<?>) {
            return "List";
        }
        if (raw instanceof Map<?, ?>) {
            return "Map";
        }
        return raw.getClass().getSimpleName();
    }
}
