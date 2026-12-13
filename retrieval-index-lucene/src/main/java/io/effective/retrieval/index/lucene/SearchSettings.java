package io.effective.retrieval.index.lucene;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

record SearchSettings(double testDerankingFactor, List<String> affixPrefixes, List<String> affixSuffixes,
        FieldWeights fieldWeights, TokenizationMode tokenization) {

    static final String DIAGNOSTIC_CODE = "search.malformed_settings";
    static final String PRODUCER = "search";
    static final String GENERATION_ID = "artifacts-1";
    static final String SOURCE_LOCATION = "retrieval-profile.yml";
    static final String TEST_DERANKING_FACTOR_KEY = "testDerankingFactor";
    static final String AFFIX_PREFIXES_KEY = "affixPrefixes";
    static final String AFFIX_SUFFIXES_KEY = "affixSuffixes";
    static final String SEARCH_SETTINGS_KEY = "search";
    static final String FIELD_WEIGHTS_KEY = "fieldWeights";
    static final String FIELD_WEIGHT_HEADING_KEY = "heading";
    static final String FIELD_WEIGHT_BODY_KEY = "body";
    static final String FIELD_WEIGHT_CODE_REFS_KEY = "codeRefs";
    // Feature 351 (FR-009): the tokenization mode key. A STRING enum, not a boolean — see parseTokenization.
    static final String TOKENIZATION_KEY = "tokenization";
    static final double DEFAULT_FACTOR = 0.7;

    /**
     * Feature 092 (BM25F): the fixed, deterministic per-field query-time boosts applied to the weighted
     * BM25 analyzed fields. heading is the strongest doc-relevance signal, a code reference is a
     * stronger-than-prose structural signal, body prose is the baseline (FR-009). Profile-overridable
     * per-key via {@code pluginSettings.search.fieldWeights.{heading|body|codeRefs}}; an absent or
     * malformed (non-Map / non-Number / negative) value keeps the per-field default (FR-018).
     */
    record FieldWeights(double heading, double body, double codeRefs) {
        static final FieldWeights DEFAULT = new FieldWeights(3.0, 1.0, 1.5);
    }

    // Feature 066: generic, framework-AGNOSTIC Java OO/layering/role affixes. Framework PRODUCT names
    // (Ibatis/Mybatis/Jpa/Hibernate/Spring) are intentionally EXCLUDED so the defaults are not
    // corpus-tuned; the subset match rule still surfaces affixed types whose framework token remains
    // in the domain core. Stored lowercase (matched against lowercased identifier constituents).
    static final List<String> DEFAULT_AFFIX_PREFIXES = List.of(
            "abstract", "base", "default", "generic", "simple");
    static final List<String> DEFAULT_AFFIX_SUFFIXES = List.of(
            "impl", "dao", "repository", "service", "controller", "manager",
            "provider", "factory", "bean", "entity", "dto", "vo");

    static final SearchSettings DEFAULT =
            new SearchSettings(DEFAULT_FACTOR, DEFAULT_AFFIX_PREFIXES, DEFAULT_AFFIX_SUFFIXES,
                    FieldWeights.DEFAULT, TokenizationMode.DEFAULT);

    private static final String FACTOR_RECOVERY_HINT =
            "Set pluginSettings.search.testDerankingFactor to a Number in [0.0, 1.0]; falling back to default 0.7.";

    static SearchSettings fromProfile(ProjectProfile profile, Consumer<Diagnostic> diagnosticSink) {
        if (profile == null) {
            return DEFAULT;
        }
        Map<String, Object> pluginSettings = profile.pluginSettings();
        if (pluginSettings == null || pluginSettings.isEmpty()) {
            return DEFAULT;
        }
        Object searchRaw = pluginSettings.get(SEARCH_SETTINGS_KEY);
        if (searchRaw == null) {
            return DEFAULT;
        }
        if (!(searchRaw instanceof Map<?, ?> searchMap)) {
            emit(diagnosticSink,
                    "pluginSettings.search must be a Map; observed type: " + simpleType(searchRaw),
                    Map.of("key", "pluginSettings.search",
                            "observedType", searchRaw.getClass().getSimpleName()),
                    FACTOR_RECOVERY_HINT);
            return DEFAULT;
        }
        double factor = parseFactor(searchMap, diagnosticSink);
        List<String> prefixes = parseAffixList(searchMap, AFFIX_PREFIXES_KEY,
                DEFAULT_AFFIX_PREFIXES, diagnosticSink);
        List<String> suffixes = parseAffixList(searchMap, AFFIX_SUFFIXES_KEY,
                DEFAULT_AFFIX_SUFFIXES, diagnosticSink);
        FieldWeights weights = parseFieldWeights(searchMap, diagnosticSink);
        TokenizationMode tokenization = parseTokenization(searchMap, diagnosticSink);
        return new SearchSettings(factor, prefixes, suffixes, weights, tokenization);
    }

    /**
     * Feature 351 (FR-009/FR-010): parse {@code pluginSettings.search.tokenization} into a
     * {@link TokenizationMode}.
     *
     * <p><b>Absent is not malformed.</b> An absent key returns the default and emits NOTHING — silence
     * is the right answer to a setting nobody wrote, and it is how every sibling key here already
     * behaves. A key that is PRESENT but unusable (a boolean, a Map, the wrong spelling, blank)
     * returns the default and emits exactly ONE {@code search.malformed_settings} WARN. Collapsing
     * the two into "absent or malformed" would warn every project that never opted in.
     *
     * <p><b>{@code true} is a malformed value, not a synonym for {@code identifier-aware}.</b> The
     * setting selects between two named analysis shapes; a boolean cannot say which, and accepting one
     * would make the profile ambiguous about the thing the index is stamped with.
     */
    private static TokenizationMode parseTokenization(Map<?, ?> searchMap, Consumer<Diagnostic> diagnosticSink) {
        // FR-010 names `null` as PRESENT-but-unusable, not as absent, so the two are separated by
        // containsKey rather than by a null check. `get(key) == null` cannot tell `tokenization: null`
        // -- an operator who wrote the key and got the value wrong, and who needs the WARN -- from a
        // project that never opted in, which must stay silent.
        if (!searchMap.containsKey(TOKENIZATION_KEY)) {
            return TokenizationMode.DEFAULT;
        }
        Object raw = searchMap.get(TOKENIZATION_KEY);
        if (!(raw instanceof String text)) {
            emit(diagnosticSink,
                    "pluginSettings.search.tokenization must be one of " + TokenizationMode.acceptedValues()
                            + "; observed type: " + simpleType(raw),
                    Map.of("key", "pluginSettings.search." + TOKENIZATION_KEY,
                            "observedType", simpleType(raw)),
                    tokenizationRecoveryHint());
            return TokenizationMode.DEFAULT;
        }
        TokenizationMode parsed = TokenizationMode.fromWireValueOrNull(text);
        if (parsed == null) {
            emit(diagnosticSink,
                    "pluginSettings.search.tokenization must be one of " + TokenizationMode.acceptedValues()
                            + "; observed: \"" + text + "\".",
                    Map.of("key", "pluginSettings.search." + TOKENIZATION_KEY, "observedValue", text),
                    tokenizationRecoveryHint());
            return TokenizationMode.DEFAULT;
        }
        return parsed;
    }

    private static String tokenizationRecoveryHint() {
        return "Set pluginSettings.search.tokenization to one of " + TokenizationMode.acceptedValues()
                + " (a string, not a boolean); falling back to the default "
                + TokenizationMode.DEFAULT.wireValue() + ". Changing it requires a re-index.";
    }

    /**
     * Feature 092: parse {@code pluginSettings.search.fieldWeights} into a {@link FieldWeights}. An absent
     * {@code fieldWeights} → all defaults; a non-Map value → all defaults + one WARN. Within a valid Map,
     * each of {@code heading}/{@code body}/{@code codeRefs} is parsed independently (per-key fallback like
     * {@code parseAffixList}): an absent key keeps its default; a non-Number or negative value keeps that
     * field's default and emits one {@code search.malformed_settings} WARN with a key-appropriate hint
     * (FR-018). Deterministic — no field's malformed value perturbs another.
     */
    private static FieldWeights parseFieldWeights(Map<?, ?> searchMap, Consumer<Diagnostic> diagnosticSink) {
        Object raw = searchMap.get(FIELD_WEIGHTS_KEY);
        if (raw == null) {
            return FieldWeights.DEFAULT;
        }
        if (!(raw instanceof Map<?, ?> weightsMap)) {
            emit(diagnosticSink,
                    "pluginSettings.search.fieldWeights must be a Map of {heading|body|codeRefs}->Number; "
                            + "observed type: " + simpleType(raw),
                    Map.of("key", "pluginSettings.search.fieldWeights",
                            "observedType", raw.getClass().getSimpleName()),
                    fieldWeightsRecoveryHint());
            return FieldWeights.DEFAULT;
        }
        double heading = parseWeight(weightsMap, FIELD_WEIGHT_HEADING_KEY,
                FieldWeights.DEFAULT.heading(), diagnosticSink);
        double body = parseWeight(weightsMap, FIELD_WEIGHT_BODY_KEY,
                FieldWeights.DEFAULT.body(), diagnosticSink);
        double codeRefs = parseWeight(weightsMap, FIELD_WEIGHT_CODE_REFS_KEY,
                FieldWeights.DEFAULT.codeRefs(), diagnosticSink);
        return new FieldWeights(heading, body, codeRefs);
    }

    private static double parseWeight(Map<?, ?> weightsMap, String key, double defaultValue,
            Consumer<Diagnostic> diagnosticSink) {
        Object raw = weightsMap.get(key);
        if (raw == null) {
            return defaultValue;
        }
        if (!(raw instanceof Number number)) {
            emit(diagnosticSink,
                    "pluginSettings.search.fieldWeights." + key + " must be a non-negative Number; "
                            + "observed type: " + simpleType(raw),
                    Map.of("key", "pluginSettings.search.fieldWeights." + key,
                            "observedType", raw.getClass().getSimpleName()),
                    fieldWeightRecoveryHint(key, defaultValue));
            return defaultValue;
        }
        double value = number.doubleValue();
        if (!Double.isFinite(value)) {
            emit(diagnosticSink,
                    "pluginSettings.search.fieldWeights." + key + " must be a finite non-negative Number; "
                            + "observed: " + value + " (not finite).",
                    Map.of("key", "pluginSettings.search.fieldWeights." + key, "observedValue", String.valueOf(value)),
                    fieldWeightRecoveryHint(key, defaultValue));
            return defaultValue;
        }
        if (value < 0.0) {
            emit(diagnosticSink,
                    "pluginSettings.search.fieldWeights." + key + " must be a non-negative Number; "
                            + "observed: " + value + " (below 0.0).",
                    Map.of("key", "pluginSettings.search.fieldWeights." + key, "observedValue", value),
                    fieldWeightRecoveryHint(key, defaultValue));
            return defaultValue;
        }
        return value;
    }

    private static String fieldWeightsRecoveryHint() {
        return "Set pluginSettings.search.fieldWeights to a Map of {heading|body|codeRefs} to non-negative "
                + "Numbers; falling back to the defaults heading=3.0, body=1.0, codeRefs=1.5.";
    }

    private static String fieldWeightRecoveryHint(String key, double defaultValue) {
        return "Set pluginSettings.search.fieldWeights." + key
                + " to a non-negative Number; falling back to the default " + defaultValue + ".";
    }

    private static double parseFactor(Map<?, ?> searchMap, Consumer<Diagnostic> diagnosticSink) {
        Object factorRaw = searchMap.get(TEST_DERANKING_FACTOR_KEY);
        if (factorRaw == null) {
            return DEFAULT_FACTOR;
        }
        if (!(factorRaw instanceof Number factor)) {
            emit(diagnosticSink,
                    "pluginSettings.search.testDerankingFactor must be a Number in [0.0, 1.0]; observed type: "
                            + simpleType(factorRaw),
                    Map.of("key", "pluginSettings.search.testDerankingFactor",
                            "observedType", factorRaw.getClass().getSimpleName()),
                    FACTOR_RECOVERY_HINT);
            return DEFAULT_FACTOR;
        }
        double value = factor.doubleValue();
        if (value < 0.0) {
            emit(diagnosticSink,
                    "pluginSettings.search.testDerankingFactor must be a Number in [0.0, 1.0]; observed: "
                            + value + " (below 0.0).",
                    Map.of("key", "pluginSettings.search.testDerankingFactor", "observedValue", value),
                    FACTOR_RECOVERY_HINT);
            return DEFAULT_FACTOR;
        }
        if (value > 1.0) {
            emit(diagnosticSink,
                    "pluginSettings.search.testDerankingFactor must be a Number in [0.0, 1.0]; observed: "
                            + value + " (above 1.0).",
                    Map.of("key", "pluginSettings.search.testDerankingFactor", "observedValue", value),
                    FACTOR_RECOVERY_HINT);
            return DEFAULT_FACTOR;
        }
        return value;
    }

    /**
     * Feature 066: parse an affix list. A valid {@code List} of non-blank strings (lowercased)
     * REPLACES the default; an absent key keeps the default; a malformed value (not a List, or a
     * non-string/blank element) keeps the default and emits one {@code search.malformed_settings}
     * WARN with a key-appropriate recovery hint.
     */
    private static List<String> parseAffixList(Map<?, ?> searchMap, String key,
            List<String> defaults, Consumer<Diagnostic> diagnosticSink) {
        Object raw = searchMap.get(key);
        if (raw == null) {
            return defaults;
        }
        if (!(raw instanceof List<?> list)) {
            emit(diagnosticSink,
                    "pluginSettings.search." + key + " must be a List of strings; observed type: "
                            + simpleType(raw),
                    Map.of("key", "pluginSettings.search." + key,
                            "observedType", raw.getClass().getSimpleName()),
                    affixRecoveryHint(key));
            return defaults;
        }
        List<String> parsed = new ArrayList<>();
        for (Object element : list) {
            if (element instanceof String text && !text.isBlank()) {
                parsed.add(text.toLowerCase(Locale.ROOT));
            } else {
                emit(diagnosticSink,
                        "pluginSettings.search." + key
                                + " must contain only non-blank strings; observed element type: "
                                + (element == null ? "null" : element.getClass().getSimpleName()),
                        Map.of("key", "pluginSettings.search." + key,
                                "observedElementType",
                                element == null ? "null" : element.getClass().getSimpleName()),
                        affixRecoveryHint(key));
                return defaults;
            }
        }
        return List.copyOf(parsed);
    }

    private static String affixRecoveryHint(String key) {
        return "Set pluginSettings.search." + key
                + " to a list of non-blank strings; falling back to the default " + key + " list.";
    }

    private static void emit(Consumer<Diagnostic> diagnosticSink, String message,
            Map<String, Object> details, String recoveryHint) {
        if (diagnosticSink == null) {
            return;
        }
        diagnosticSink.accept(new Diagnostic(
                DIAGNOSTIC_CODE,
                DiagnosticSeverity.WARN,
                message,
                List.of(),
                SOURCE_LOCATION,
                List.of(),
                recoveryHint,
                GENERATION_ID,
                PRODUCER,
                details));
    }

    private static String simpleType(Object raw) {
        // Feature 351 (FR-010): a PRESENT `tokenization: null` now reaches this method, where every
        // prior caller had already excluded null. Named rather than dereferenced -- "null" is the
        // observedType the operator needs to see, and getClass() on it would turn a diagnostic about
        // a malformed setting into a NullPointerException out of the settings parser.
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
