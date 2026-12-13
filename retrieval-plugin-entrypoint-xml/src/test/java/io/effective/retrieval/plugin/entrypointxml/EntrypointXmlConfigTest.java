package io.effective.retrieval.plugin.entrypointxml;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 261 (T021, US1) — the {@code pluginSettings.entrypoint-xml.rules} config reader. A well-formed
 * rule block parses to the rule model (files/element/where/idAttributes/urlAttribute/handler); empty/absent
 * settings yield zero rules (no-op, FR-012); a malformed rule emits the exact
 * {@code entrypoint-xml.malformed_settings} WARN and degrades to zero rules deterministically (no crash).
 */
class EntrypointXmlConfigTest {

    private final List<Diagnostic> sink = new ArrayList<>();

    private EntrypointXmlConfig parse(Map<String, Object> pluginSettings) {
        return EntrypointXmlConfig.fromSettings(pluginSettings, sink::add);
    }

    private static Map<String, Object> wellFormedRule() {
        Map<String, Object> handler = new LinkedHashMap<>();
        handler.put("childElement", "event");
        handler.put("where", Map.of("type", "java"));
        handler.put("classAttribute", "path");
        handler.put("methodAttribute", "invoke");
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("name", "ofbiz.controller");
        rule.put("files", List.of("**/WEB-INF/controller.xml"));
        rule.put("element", "request-map");
        rule.put("where", Map.of());
        rule.put("idAttributes", List.of("uri", "method"));
        rule.put("urlAttribute", "uri");
        rule.put("handler", handler);
        return Map.of("entrypoint-xml", Map.of("rules", List.of(rule)));
    }

    @Test
    void wellFormedRuleParsesToTheRuleModel() {
        EntrypointXmlConfig config = parse(wellFormedRule());

        assertThat(sink).isEmpty();
        assertThat(config.isEmpty()).isFalse();
        assertThat(config.rules()).hasSize(1);
        EntrypointXmlRule rule = config.rules().get(0);
        assertThat(rule.name()).isEqualTo("ofbiz.controller");
        assertThat(rule.files()).containsExactly("**/WEB-INF/controller.xml");
        assertThat(rule.element()).isEqualTo("request-map");
        assertThat(rule.where()).isEmpty();
        assertThat(rule.idAttributes()).containsExactly("uri", "method");
        assertThat(rule.urlAttribute()).isEqualTo("uri");
        assertThat(rule.handler().childElement()).isEqualTo("event");
        // Feature 262: `where` is now list-valued (a scalar parses to a singleton acceptable-value set).
        assertThat(rule.handler().where()).containsEntry("type", List.of("java"));
        assertThat(rule.handler().classAttribute()).isEqualTo("path");
        assertThat(rule.handler().methodAttribute()).isEqualTo("invoke");
    }

    @Test
    void absentSettingsYieldZeroRulesNoDiagnostic() {
        assertThat(parse(Map.of()).rules()).isEmpty();
        assertThat(parse(null).rules()).isEmpty();
        assertThat(sink).isEmpty();
    }

    @Test
    void emptyRulesListYieldsZeroRulesNoDiagnostic() {
        EntrypointXmlConfig config = parse(Map.of("entrypoint-xml", Map.of("rules", List.of())));
        assertThat(config.isEmpty()).isTrue();
        assertThat(sink).isEmpty();
    }

    @Test
    void nonMapPluginBlockEmitsMalformedAndDegradesToZeroRules() {
        EntrypointXmlConfig config = parse(Map.of("entrypoint-xml", "not-a-map"));
        assertThat(config.rules()).isEmpty();
        assertThat(sink).singleElement().satisfies(d -> {
            assertThat(d.code()).isEqualTo("entrypoint-xml.malformed_settings");
            assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
            assertThat(d.producer()).isEqualTo("entrypoint-xml");
        });
    }

    @Test
    void rulesNotAListEmitsMalformedAndDegradesToZeroRules() {
        EntrypointXmlConfig config = parse(Map.of("entrypoint-xml", Map.of("rules", "nope")));
        assertThat(config.rules()).isEmpty();
        assertThat(sink).singleElement().satisfies(d ->
                assertThat(d.code()).isEqualTo("entrypoint-xml.malformed_settings"));
    }

    @Test
    void ruleMissingRequiredFieldsIsSkippedWithMalformedWarn() {
        // A rule with no `element` (required) is malformed → skipped, the other (valid) rule survives.
        Map<String, Object> badRule = new LinkedHashMap<>();
        badRule.put("files", List.of("**/x.xml"));
        badRule.put("idAttributes", List.of("uri"));
        // no `element`, no `handler`.
        Map<String, Object> goodRule = (Map<String, Object>)
                ((List<?>) ((Map<?, ?>) wellFormedRule().get("entrypoint-xml")).get("rules")).get(0);
        Map<String, Object> settings = Map.of("entrypoint-xml",
                Map.of("rules", List.of(badRule, goodRule)));

        EntrypointXmlConfig config = parse(settings);

        assertThat(config.rules()).hasSize(1);
        assertThat(config.rules().get(0).element()).isEqualTo("request-map");
        assertThat(sink).anySatisfy(d -> {
            assertThat(d.code()).isEqualTo("entrypoint-xml.malformed_settings");
            assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
        });
    }

    @Test
    void ruleWithoutMethodAttributeIsAcceptedWithANullMethodAttribute() {
        // Feature 510 (FR-001): methodAttribute is optional, so a route that names only a handler bean (the
        // gap-G4 shape) is a rule, not a malformed entry.
        Map<String, Object> handler = new LinkedHashMap<>();
        handler.put("classAttribute", "handler");
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("files", List.of("**/x.xml"));
        rule.put("element", "route");
        rule.put("idAttributes", List.of("name"));
        rule.put("handler", handler);
        EntrypointXmlConfig config = parse(Map.of("entrypoint-xml", Map.of("rules", List.of(rule))));

        assertThat(config.rules()).singleElement().satisfies(r -> {
            assertThat(r.handler().classAttribute()).isEqualTo("handler");
            assertThat(r.handler().methodAttribute()).isNull();
        });
        assertThat(sink).isEmpty();
    }

    @Test
    void ruleMissingHandlerClassAttributeIsStillMalformed() {
        Map<String, Object> handler = new LinkedHashMap<>();
        handler.put("methodAttribute", "invoke");
        // no classAttribute.
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("files", List.of("**/x.xml"));
        rule.put("element", "request-map");
        rule.put("idAttributes", List.of("uri"));
        rule.put("handler", handler);
        EntrypointXmlConfig config = parse(Map.of("entrypoint-xml", Map.of("rules", List.of(rule))));

        assertThat(config.rules()).isEmpty();
        assertThat(sink).singleElement().satisfies(d -> {
            assertThat(d.code()).isEqualTo("entrypoint-xml.malformed_settings");
            assertThat(d.message()).contains("classAttribute");
        });
    }

    // ----------------------------------------------------------------- Feature 262 (T020)

    @Test
    void kindDefaultsToEntrypointProfileWhenOmitted() {
        // A 261-shaped rule with no `kind` defaults to entrypoint.profile (byte-identical to 261).
        EntrypointXmlConfig config = parse(wellFormedRule());
        assertThat(config.rules().get(0).kind()).isEqualTo("entrypoint.profile");
        assertThat(config.rules().get(0).isJoinRule()).isFalse();
    }

    @Test
    void serviceRuleParsesKindEngineAndDeclaredTargetAttributes() {
        Map<String, Object> handler = new LinkedHashMap<>();
        handler.put("where", Map.of("engine", "java"));
        handler.put("classAttribute", "location");
        handler.put("methodAttribute", "invoke");
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("kind", "entrypoint.profile.service");
        rule.put("name", "ofbiz.service");
        rule.put("files", List.of("**/*services*.xml"));
        rule.put("element", "service");
        rule.put("idAttributes", List.of("name"));
        rule.put("handler", handler);
        rule.put("engineAttribute", "engine");
        rule.put("declaredTargetAttributes", List.of("default-entity-name", "location"));

        EntrypointXmlConfig config = parse(Map.of("entrypoint-xml", Map.of("rules", List.of(rule))));

        assertThat(sink).isEmpty();
        EntrypointXmlRule r = config.rules().get(0);
        assertThat(r.kind()).isEqualTo("entrypoint.profile.service");
        assertThat(r.engineAttribute()).isEqualTo("engine");
        assertThat(r.declaredTargetAttributes()).containsExactly("default-entity-name", "location");
        assertThat(r.handler().classAttribute()).isEqualTo("location");
        assertThat(r.handler().where()).containsEntry("engine", List.of("java"));
        assertThat(r.isJoinRule()).isFalse();
    }

    @Test
    void serviceRouteRuleParsesJoinDescriptorWithListValuedWhere() {
        Map<String, Object> join = new LinkedHashMap<>();
        join.put("childElement", "event");
        join.put("where", Map.of("type", List.of("service", "service-multi")));
        join.put("nameAttribute", "invoke");
        join.put("targetKind", "entrypoint.profile.service");
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("kind", "entrypoint.profile.service_route");
        rule.put("files", List.of("**/controller.xml"));
        rule.put("element", "request-map");
        rule.put("idAttributes", List.of("uri", "method"));
        rule.put("urlAttribute", "uri");
        rule.put("join", join);

        EntrypointXmlConfig config = parse(Map.of("entrypoint-xml", Map.of("rules", List.of(rule))));

        assertThat(sink).isEmpty();
        EntrypointXmlRule r = config.rules().get(0);
        assertThat(r.kind()).isEqualTo("entrypoint.profile.service_route");
        assertThat(r.isJoinRule()).isTrue();
        assertThat(r.handler()).isNull();
        assertThat(r.join().childElement()).isEqualTo("event");
        assertThat(r.join().nameAttribute()).isEqualTo("invoke");
        assertThat(r.join().targetKind()).isEqualTo("entrypoint.profile.service");
        // The list-valued where accepts BOTH event types.
        assertThat(r.join().where()).containsEntry("type", List.of("service", "service-multi"));
    }

    @Test
    void ruleWithBothHandlerAndJoinIsMalformedAndSkipped() {
        // FR-003a: a rule must declare exactly one shape; both → degrade (skip + WARN), not fail-fast.
        Map<String, Object> handler = new LinkedHashMap<>();
        handler.put("classAttribute", "path");
        handler.put("methodAttribute", "invoke");
        Map<String, Object> join = new LinkedHashMap<>();
        join.put("childElement", "event");
        join.put("nameAttribute", "invoke");
        join.put("targetKind", "entrypoint.profile.service");
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("kind", "entrypoint.profile.service_route");
        rule.put("files", List.of("**/controller.xml"));
        rule.put("element", "request-map");
        rule.put("idAttributes", List.of("uri"));
        rule.put("handler", handler);
        rule.put("join", join);

        EntrypointXmlConfig config = parse(Map.of("entrypoint-xml", Map.of("rules", List.of(rule))));

        assertThat(config.rules()).isEmpty();
        assertThat(sink).singleElement().satisfies(d -> {
            assertThat(d.code()).isEqualTo("entrypoint-xml.malformed_settings");
            assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
            assertThat(d.message()).contains("BOTH").contains("handler").contains("join");
        });
    }

    @Test
    void joinRuleMissingRequiredJoinFieldsIsMalformed() {
        Map<String, Object> join = new LinkedHashMap<>();
        join.put("childElement", "event");
        // no nameAttribute, no targetKind.
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("kind", "entrypoint.profile.service_route");
        rule.put("files", List.of("**/controller.xml"));
        rule.put("element", "request-map");
        rule.put("idAttributes", List.of("uri"));
        rule.put("join", join);

        EntrypointXmlConfig config = parse(Map.of("entrypoint-xml", Map.of("rules", List.of(rule))));

        assertThat(config.rules()).isEmpty();
        assertThat(sink).anySatisfy(d -> assertThat(d.code()).isEqualTo("entrypoint-xml.malformed_settings"));
    }

    // ----------------------------------------------------------------- Feature 263 (T010)

    @Test
    void serviceRuleParsesPersistenceTerminalDescriptor() {
        // Feature 263: a service rule gains an optional persistenceTerminal {engine, linkType} descriptor —
        // the engine value whose declaredTarget is an entity name resolved to a db.table writes terminal.
        Map<String, Object> handler = new LinkedHashMap<>();
        handler.put("where", Map.of("engine", "java"));
        handler.put("classAttribute", "location");
        handler.put("methodAttribute", "invoke");
        Map<String, Object> persistenceTerminal = new LinkedHashMap<>();
        persistenceTerminal.put("engine", "entity-auto");
        persistenceTerminal.put("linkType", "writes");
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("kind", "entrypoint.profile.service");
        rule.put("files", List.of("**/services.xml"));
        rule.put("element", "service");
        rule.put("idAttributes", List.of("name"));
        rule.put("engineAttribute", "engine");
        rule.put("declaredTargetAttributes", List.of("default-entity-name", "location"));
        rule.put("handler", handler);
        rule.put("persistenceTerminal", persistenceTerminal);

        EntrypointXmlConfig config = parse(Map.of("entrypoint-xml", Map.of("rules", List.of(rule))));

        assertThat(sink).isEmpty();
        EntrypointXmlRule r = config.rules().get(0);
        assertThat(r.persistenceTerminal()).isNotNull();
        assertThat(r.persistenceTerminal().engine()).isEqualTo("entity-auto");
        assertThat(r.persistenceTerminal().linkType()).isEqualTo("writes");
    }

    @Test
    void serviceRuleWithoutPersistenceTerminalHasNullDescriptor() {
        // Feature 263 negative (FR-003): descriptor ABSENT → no persistence terminal → byte-identical 262.
        EntrypointXmlConfig config = parse(wellFormedRule());
        assertThat(sink).isEmpty();
        assertThat(config.rules().get(0).persistenceTerminal()).isNull();
    }

    @Test
    void persistenceTerminalMissingEngineOrLinkTypeIsIgnoredNotFatal() {
        // A persistenceTerminal lacking engine OR linkType is not a usable descriptor → null (the rule still
        // parses; the missing descriptor simply mints no writes links). Deterministic degrade, no crash.
        Map<String, Object> handler = new LinkedHashMap<>();
        handler.put("classAttribute", "location");
        handler.put("methodAttribute", "invoke");
        Map<String, Object> persistenceTerminal = new LinkedHashMap<>();
        persistenceTerminal.put("engine", "entity-auto");
        // no linkType.
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("kind", "entrypoint.profile.service");
        rule.put("files", List.of("**/services.xml"));
        rule.put("element", "service");
        rule.put("idAttributes", List.of("name"));
        rule.put("handler", handler);
        rule.put("persistenceTerminal", persistenceTerminal);

        EntrypointXmlConfig config = parse(Map.of("entrypoint-xml", Map.of("rules", List.of(rule))));

        assertThat(config.rules()).hasSize(1);
        assertThat(config.rules().get(0).persistenceTerminal()).isNull();
    }

    @Test
    void persistenceTerminalWithNonWritesLinkTypeIsRejectedWithMalformedWarn() {
        // C11a config-hardening (FR-008): v1 is WRITES-ONLY. A misconfigured persistenceTerminal whose
        // linkType is anything other than the literal `writes` (here `calls`) would mint reverse-`calls`
        // pollution from service entrypoints → the descriptor is malformed, degraded to ABSENT (null) with a
        // WARN naming linkType. The rule itself still parses (no fatal); it simply mints no writes links.
        Map<String, Object> handler = new LinkedHashMap<>();
        handler.put("classAttribute", "location");
        handler.put("methodAttribute", "invoke");
        Map<String, Object> persistenceTerminal = new LinkedHashMap<>();
        persistenceTerminal.put("engine", "entity-auto");
        persistenceTerminal.put("linkType", "calls");
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("kind", "entrypoint.profile.service");
        rule.put("files", List.of("**/services.xml"));
        rule.put("element", "service");
        rule.put("idAttributes", List.of("name"));
        rule.put("handler", handler);
        rule.put("persistenceTerminal", persistenceTerminal);

        EntrypointXmlConfig config = parse(Map.of("entrypoint-xml", Map.of("rules", List.of(rule))));

        assertThat(config.rules()).hasSize(1);
        assertThat(config.rules().get(0).persistenceTerminal()).isNull();
        assertThat(sink).anySatisfy(d -> {
            assertThat(d.code()).isEqualTo("entrypoint-xml.malformed_settings");
            assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
            assertThat(d.message()).contains("linkType");
        });
    }

    @Test
    void persistenceTerminalWithGarbageLinkTypeIsRejectedWithMalformedWarn() {
        // Same hardening for an arbitrary non-`writes` value (typo/garbage) → ABSENT + WARN naming linkType.
        Map<String, Object> handler = new LinkedHashMap<>();
        handler.put("classAttribute", "location");
        handler.put("methodAttribute", "invoke");
        Map<String, Object> persistenceTerminal = new LinkedHashMap<>();
        persistenceTerminal.put("engine", "entity-auto");
        persistenceTerminal.put("linkType", "wrties");
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("kind", "entrypoint.profile.service");
        rule.put("files", List.of("**/services.xml"));
        rule.put("element", "service");
        rule.put("idAttributes", List.of("name"));
        rule.put("handler", handler);
        rule.put("persistenceTerminal", persistenceTerminal);

        EntrypointXmlConfig config = parse(Map.of("entrypoint-xml", Map.of("rules", List.of(rule))));

        assertThat(config.rules()).hasSize(1);
        assertThat(config.rules().get(0).persistenceTerminal()).isNull();
        assertThat(sink).anySatisfy(d -> {
            assertThat(d.code()).isEqualTo("entrypoint-xml.malformed_settings");
            assertThat(d.message()).contains("linkType");
        });
    }

    @Test
    void ruleWithNeitherHandlerNorJoinIsMalformed() {
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("files", List.of("**/x.xml"));
        rule.put("element", "request-map");
        rule.put("idAttributes", List.of("uri"));
        // neither handler nor join.

        EntrypointXmlConfig config = parse(Map.of("entrypoint-xml", Map.of("rules", List.of(rule))));

        assertThat(config.rules()).isEmpty();
        assertThat(sink).anySatisfy(d -> assertThat(d.code()).isEqualTo("entrypoint-xml.malformed_settings"));
    }
}
