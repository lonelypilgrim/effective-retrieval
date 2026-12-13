package io.effective.retrieval.plugin.entrypointxml;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Feature 261 (D-1a-i, FR-012) — the profile config reader for {@code pluginSettings.entrypoint-xml.rules},
 * read via the generic {@code ProjectProfile.pluginSettings()} mechanism (NO core-api/parser change). Mirrors
 * {@code AnnotationEntrypointConfig.fromSettings}: narrow the per-plugin block to a {@link Map}, parse each
 * rule with type-checking, and on a malformed rule emit {@code entrypoint-xml.malformed_settings} (WARN) and
 * SKIP that rule (deterministic zero-rule degrade for that entry — never fatal). Empty/absent settings yield
 * zero rules (useful-when-unconfigured, Principle I).
 *
 * @param rules the parsed, well-formed rules in profile order (malformed ones skipped)
 */
public record EntrypointXmlConfig(List<EntrypointXmlRule> rules) {

    static final String SETTINGS_KEY = "entrypoint-xml";
    static final String PRODUCER = "entrypoint-xml";
    static final String MALFORMED_CODE = "entrypoint-xml.malformed_settings";
    static final String GENERATION_ID = "artifacts-1";
    static final String SETTINGS_SOURCE = "retrieval-profile.yml";

    public static final EntrypointXmlConfig EMPTY = new EntrypointXmlConfig(List.of());

    public EntrypointXmlConfig {
        rules = List.copyOf(rules == null ? List.of() : rules);
    }

    public boolean isEmpty() {
        return rules.isEmpty();
    }

    public static EntrypointXmlConfig fromSettings(Map<String, Object> pluginSettings,
                                                   Consumer<Diagnostic> sink) {
        if (pluginSettings == null || !pluginSettings.containsKey(SETTINGS_KEY)) {
            return EMPTY;
        }
        Object raw = pluginSettings.get(SETTINGS_KEY);
        if (raw == null) {
            return EMPTY;
        }
        if (!(raw instanceof Map<?, ?> nested)) {
            sink.accept(malformed("pluginSettings." + SETTINGS_KEY + " is " + simpleType(raw)
                    + "; expected Map."));
            return EMPTY;
        }
        Object rulesRaw = nested.get("rules");
        if (rulesRaw == null) {
            return EMPTY;
        }
        if (!(rulesRaw instanceof List<?> rulesList)) {
            sink.accept(malformed("pluginSettings." + SETTINGS_KEY + ".rules is " + simpleType(rulesRaw)
                    + "; expected List."));
            return EMPTY;
        }
        List<EntrypointXmlRule> rules = new ArrayList<>();
        for (int i = 0; i < rulesList.size(); i++) {
            EntrypointXmlRule rule = parseRule(rulesList.get(i), i, sink);
            if (rule != null) {
                rules.add(rule);
            }
        }
        return rules.isEmpty() ? EMPTY : new EntrypointXmlConfig(rules);
    }

    private static EntrypointXmlRule parseRule(Object raw, int index, Consumer<Diagnostic> sink) {
        if (!(raw instanceof Map<?, ?> map)) {
            sink.accept(malformed("pluginSettings." + SETTINGS_KEY + ".rules[" + index + "] is "
                    + simpleType(raw) + "; expected Map. Rule skipped."));
            return null;
        }
        String element = stringField(map, "element");
        List<String> files = stringList(map.get("files"));
        List<String> idAttributes = stringList(map.get("idAttributes"));
        if (element == null || files.isEmpty() || idAttributes.isEmpty()) {
            sink.accept(malformed("pluginSettings." + SETTINGS_KEY + ".rules[" + index
                    + "] requires non-empty `element`, `files`, and `idAttributes`. Rule skipped."));
            return null;
        }
        boolean hasHandler = map.get("handler") instanceof Map<?, ?>;
        boolean hasJoin = map.get("join") instanceof Map<?, ?>;
        // Feature 262 (FR-003a, pre-impl decision): a rule carries EITHER a handler OR a join, never both —
        // a route rule joins, a direct/service rule handles. Both → degrade (skip + WARN).
        if (hasHandler && hasJoin) {
            sink.accept(malformed("pluginSettings." + SETTINGS_KEY + ".rules[" + index
                    + "] carries BOTH `handler` and `join`; a rule must declare exactly one shape. "
                    + "Rule skipped."));
            return null;
        }
        if (!hasHandler && !hasJoin) {
            sink.accept(malformed("pluginSettings." + SETTINGS_KEY + ".rules[" + index
                    + "] requires a `handler` map (direct/service shape) or a `join` map (service-route "
                    + "shape). Rule skipped."));
            return null;
        }
        String name = stringField(map, "name");
        String kind = stringField(map, "kind");
        String urlAttribute = stringField(map, "urlAttribute");
        Map<String, List<String>> where = listWhere(map.get("where"));
        String engineAttribute = stringField(map, "engineAttribute");
        List<String> declaredTargetAttributes = stringList(map.get("declaredTargetAttributes"));

        if (hasJoin) {
            Map<?, ?> joinMap = (Map<?, ?>) map.get("join");
            String childElement = stringField(joinMap, "childElement");
            String nameAttribute = stringField(joinMap, "nameAttribute");
            String targetKind = stringField(joinMap, "targetKind");
            if (childElement == null || nameAttribute == null || targetKind == null) {
                sink.accept(malformed("pluginSettings." + SETTINGS_KEY + ".rules[" + index
                        + "].join requires `childElement`, `nameAttribute`, and `targetKind`. Rule skipped."));
                return null;
            }
            Map<String, List<String>> joinWhere = listWhere(joinMap.get("where"));
            EntrypointXmlRule.JoinDescriptor join = new EntrypointXmlRule.JoinDescriptor(
                    childElement, joinWhere, nameAttribute, targetKind);
            // A route/join rule carries no persistence terminal (that lives on the service-definition rule).
            return new EntrypointXmlRule(name, kind, files, element, where, idAttributes, urlAttribute,
                    null, join, engineAttribute, declaredTargetAttributes, null);
        }

        Map<?, ?> handlerMap = (Map<?, ?>) map.get("handler");
        String classAttribute = stringField(handlerMap, "classAttribute");
        String methodAttribute = stringField(handlerMap, "methodAttribute");
        // Feature 510 (FR-001): `methodAttribute` is optional — a route may name only its handler (a class or
        // a bean id); `classAttribute` stays required.
        if (classAttribute == null) {
            sink.accept(malformed("pluginSettings." + SETTINGS_KEY + ".rules[" + index
                    + "].handler requires `classAttribute`. Rule skipped."));
            return null;
        }
        Map<String, List<String>> handlerWhere = listWhere(handlerMap.get("where"));
        String childElement = stringField(handlerMap, "childElement");
        EntrypointXmlRule.HandlerDescriptor handler = new EntrypointXmlRule.HandlerDescriptor(
                childElement, handlerWhere, classAttribute, methodAttribute);
        // Feature 263: parse the optional persistence-terminal descriptor (service-definition shape).
        EntrypointXmlRule.PersistenceTerminal persistenceTerminal =
                parsePersistenceTerminal(map.get("persistenceTerminal"), index, sink);
        return new EntrypointXmlRule(name, kind, files, element, where, idAttributes, urlAttribute, handler,
                null, engineAttribute, declaredTargetAttributes, persistenceTerminal);
    }

    /** Feature 263 (C11a/FR-008) — v1 is WRITES-ONLY: the only minted persistence-terminal link type. */
    static final String WRITES_LINK_TYPE = "writes";

    /**
     * Feature 263 — parse the optional {@code persistenceTerminal} map ({@code {engine, linkType}}). Returns
     * null when absent, not a map, or missing either field — an unusable descriptor degrades to "no
     * persistence terminal" (no {@code writes} links), never fatal.
     *
     * <p>C11a config-hardening (FR-008): v1 is WRITES-ONLY. A descriptor whose {@code linkType} is anything
     * other than the literal {@code writes} (e.g. a misconfigured {@code calls}) would mint reverse-{@code calls}
     * pollution from a service entrypoint — so it is malformed: emit {@code entrypoint-xml.malformed_settings}
     * (WARN, mirroring the 262 handler/join degrade) and treat the descriptor as ABSENT (null → no writes links
     * for that rule). Never throw / fail-fast.
     */
    private static EntrypointXmlRule.PersistenceTerminal parsePersistenceTerminal(Object raw, int index,
            Consumer<Diagnostic> sink) {
        if (!(raw instanceof Map<?, ?> map)) {
            return null;
        }
        String engine = stringField(map, "engine");
        String linkType = stringField(map, "linkType");
        if (engine == null || linkType == null) {
            return null;
        }
        if (!WRITES_LINK_TYPE.equals(linkType)) {
            sink.accept(malformed("pluginSettings." + SETTINGS_KEY + ".rules[" + index
                    + "].persistenceTerminal.linkType is `" + linkType + "`; only `" + WRITES_LINK_TYPE
                    + "` is supported (v1 is writes-only). Persistence terminal ignored."));
            return null;
        }
        return new EntrypointXmlRule.PersistenceTerminal(engine, linkType);
    }

    private static String stringField(Map<?, ?> map, String key) {
        Object value = map.get(key);
        if (value instanceof String s && !s.isBlank()) {
            return s.trim();
        }
        return null;
    }

    private static List<String> stringList(Object raw) {
        if (!(raw instanceof List<?> list)) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        for (Object element : list) {
            if (element instanceof String s && !s.isBlank()) {
                result.add(s.trim());
            }
        }
        return result;
    }

    /**
     * Feature 262 — parse a {@code where} map whose value per key is EITHER a scalar string (the 261 shape)
     * OR a list of strings (the new list-valued shape, e.g. {@code type: [service, service-multi]}). Each key
     * maps to the SET of acceptable values; a scalar becomes a singleton list. Blank/non-string entries are
     * dropped.
     */
    private static Map<String, List<String>> listWhere(Object raw) {
        if (!(raw instanceof Map<?, ?> map)) {
            return Map.of();
        }
        Map<String, List<String>> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (!(entry.getKey() instanceof String key) || key.isBlank()) {
                continue;
            }
            Object value = entry.getValue();
            if (value instanceof String s) {
                result.put(key.trim(), List.of(s));
            } else if (value instanceof List<?> list) {
                List<String> values = new ArrayList<>();
                for (Object item : list) {
                    if (item instanceof String s && !s.isBlank()) {
                        values.add(s);
                    }
                }
                if (!values.isEmpty()) {
                    result.put(key.trim(), List.copyOf(values));
                }
            }
        }
        return result;
    }

    private static Diagnostic malformed(String message) {
        return new Diagnostic(MALFORMED_CODE, DiagnosticSeverity.WARN, message, List.of(), SETTINGS_SOURCE,
                List.of(), "Fix the pluginSettings." + SETTINGS_KEY + " block shape; the malformed rule is "
                        + "skipped.", GENERATION_ID, PRODUCER);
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
