package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.schema.EdgeTypeDescriptor;
import io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry;
import io.effective.retrieval.core.runtime.schema.SchemaRegistry;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;

/**
 * Feature 178 (T015/US2, SC-003): over the REAL ServiceLoader plugin set the {@link EdgeTypeRegistry}
 * returns EXACTLY the frozen v1 NAME vocabulary (the declared types + the {@code manual.*} reserved
 * prefix) with the exact sorted owning-plugins (DERIVED from {@code linkTypes()}), version=1, and the v1
 * DEFAULT advisory metadata ({@code confidenceClass == "varies"}, {@code description == ""}) for every
 * derived-default type ({@code manual.*} = {@code MANUAL}). {@code lookup} returns the full record for a
 * known name and {@link Optional#empty()} (no exception) for an unknown name.
 */
class EdgeTypeRegistryQueryTest {

    private static EdgeTypeRegistry buildFromServiceLoader() {
        List<PluginDescriptor> descriptors = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get)
                .map(RetrievalPlugin::descriptor)
                .toList();
        return EdgeTypeRegistry.build(descriptors, new SchemaRegistry());
    }

    /** The authoritative frozen v1 NAME → owning-plugins table (data-model.md §5). */
    private static Map<String, List<String>> frozenVocabulary() {
        Map<String, List<String>> v = new LinkedHashMap<>();
        v.put("calls", List.of("java-source"));
        v.put("declares", List.of("java-source"));
        // Feature 273 (CG1): the additive Java inheritance edge types, owned solely by java-source
        // (derived from its descriptor linkTypes()). Same v1 default descriptor shape as calls/declares
        // (confidenceClass="varies", version=1, description=""), asserted by the shared loop below.
        v.put("extends", List.of("java-source"));
        v.put("implements", List.of("java-source"));
        v.put("overrides", List.of("java-source"));
        v.put("has_risk", List.of("java-source", "properties", "spring-security", "struts-xml"));
        v.put("configured_as", List.of("spring-beans"));
        v.put("injects", List.of("spring-beans"));
        v.put("spring.endpoint.handled_by", List.of("spring-beans"));
        // Feature 344 (FR-002/FR-003): the client-side HTTP rendezvous edge, owned solely by spring-beans
        // (the plugin that already owns spring.endpoint). Deliberately NOT a reuse of `calls`: 249 reversed
        // exactly that for a bridge hop, and a spring-beans `calls` link would carry neither of 343's
        // invocationForm / targetResolution keys, splitting one type across two field vocabularies.
        v.put("spring.http.invokes", List.of("spring-beans"));
        // Feature 522 (FR-004): the native Feign @RequestLine client edge, a distinct contract from 344's
        // (verb-checked, normalised paths, kind-agnostic like 367), owned by the same plugin.
        v.put("feign.http.invokes", List.of("spring-beans"));
        // Feature 249 (post-impl H1): the annotation-entrypoint plugin owns the dedicated entrypoint→method
        // bridge link type (replaces the old 'calls' reuse to stop reverse-calls pollution).
        v.put("entrypoint.annotated.handled_by", List.of("annotation-entrypoint"));
        // Feature 261: the entrypoint-xml plugin owns the XML-config entrypoint→method bridge link type
        // (mirrors annotation-entrypoint's handled_by; never the shared 'calls' edge — C11a/FR-010).
        v.put("entrypoint.profile.handled_by", List.of("entrypoint-xml"));
        // Feature 510 (FR-003): a route whose handler attribute names a bean id links to that spring.bean.
        v.put("entrypoint.profile.handler_bean", List.of("entrypoint-xml"));
        // Feature 262: the service terminal + the cross-DSL route->service join link types (entrypoint-xml).
        v.put("entrypoint.profile.service.handled_by", List.of("entrypoint-xml"));
        v.put("entrypoint.profile.service_route.invokes_service", List.of("entrypoint-xml"));
        v.put("repository_for_entity", List.of("spring-data-jpa"));
        v.put("queries_entity", List.of("spring-data-jpa"));
        v.put("maps_to", List.of("jpa-hibernate"));
        v.put("references_entity", List.of("jpa-hibernate"));
        // Feature 256: the ofbiz-entity plugin joins mybatis as a producer of reads/writes
        // (OFBiz delegator-call edges). Feature 288: properties ADDITIONALLY co-produces reads/writes
        // (config-SQL persistence sink). Pre-public rider permits the owner-set change.
        v.put("reads", List.of("mybatis", "ofbiz-entity", "properties"));
        // Feature 263: entrypoint-xml joins as an ADDITIVE co-producer of `writes` (the entity-auto service
        // entrypoint → db.table persistence terminal). Feature 288: properties also co-produces `writes`.
        // Owner list stays sorted. Pre-public rider applies.
        v.put("writes", List.of("entrypoint-xml", "mybatis", "ofbiz-entity", "properties"));
        v.put("table.read_by", List.of("sql-schema"));
        v.put("table.written_by", List.of("sql-schema"));
        // Feature 509 (FR-010): the SQL script -> db.table edges, owned solely by sql-schema.
        v.put("script.creates_table", List.of("sql-schema"));
        v.put("script.references_table", List.of("sql-schema"));
        v.put("class.implements_statement", List.of("mybatis"));
        v.put("changeset.creates_table", List.of("liquibase"));
        v.put("bean.backs_action", List.of("struts-xml"));
        v.put("renders_template", List.of("struts-xml"));
        v.put("security.protects", List.of("spring-security"));
        v.put("configures", List.of("properties"));
        v.put("scheduling.runs", List.of("scheduling"));
        // Feature 259: the ofbiz-testdef plugin co-owns tests (OFBiz testdef junit-test-suite edges)
        // alongside tests-junit. Pre-public rider permits the owner-set change. Kept sorted.
        v.put("tests", List.of("ofbiz-testdef", "tests-junit"));
        v.put("same_method_as", List.of("tests-junit"));
        v.put("web.routes_to", List.of("web-xml"));
        v.put("web.handled_by", List.of("web-xml"));
        v.put("template.referenced_by", List.of("freemarker"));
        v.put("template.loads_js", List.of("freemarker"));
        v.put("js.calls_endpoint", List.of("javascript"));
        v.put("js.imports", List.of("javascript"));
        v.put("documents", List.of("javadoc"));
        v.put("javadoc.references", List.of("javadoc"));
        v.put("doc.contains", List.of("markdown"));
        v.put("doc.references", List.of("markdown"));
        v.put("doc.supersedes", List.of("markdown"));
        v.put("doc.superseded_by", List.of("markdown"));
        v.put("declares_dependency", List.of("maven"));
        v.put("parent_of", List.of("maven"));
        v.put("aggregates", List.of("maven"));
        // Feature 287: the two lexical cross-tier join link types (lexical-join plugin).
        v.put("lexical.resolves_config_key", List.of("lexical-join"));
        v.put("lexical.binds_class", List.of("lexical-join"));
        // Feature 348 (ROADMAP #185): an in-tree type's surface names a type declared outside this
        // repository. Listed here because the vocabulary is FROZEN — a type reaching the registry
        // without a row in this map is exactly what this test exists to catch.
        v.put("exits_repository", List.of("java-source"));
        // Feature 350 (ROADMAP #187): the JAX-RS plugin's two OWNED link types. The bridge is
        // namespaced rather than reusing `calls` — reusing it would inject a synthetic
        // entrypoint->method caller across a node-kind boundary into every kind-unfiltered
        // reverse-`calls` consumer, which is the defect feature 249 recorded as its post-impl H1.
        v.put("jaxrs.endpoint.handled_by", List.of("jaxrs"));
        v.put("jaxrs.endpoint.mounted_under", List.of("jaxrs"));
        // Feature 490: the name-resolved in-repo type reference, frozen OPEN.
        v.put("references_type", List.of("java-source"));
        return v;
    }

    @Test
    void allReturnsExactlyTheFrozenVocabularyPlusManualPrefix() {
        EdgeTypeRegistry registry = buildFromServiceLoader();
        Map<String, List<String>> expected = frozenVocabulary();

        // all() is sorted by name; the declared types + manual.*.
        assertThat(registry.all()).hasSize(expected.size() + 1);
        assertThat(registry.knownTypes()).containsExactlyInAnyOrderElementsOf(expected.keySet());

        for (Map.Entry<String, List<String>> entry : expected.entrySet()) {
            EdgeTypeDescriptor d = registry.lookup(entry.getKey())
                    .orElseThrow(() -> new AssertionError("missing edge type: " + entry.getKey()));
            assertThat(d.owningPlugins())
                    .as("owning-plugins for %s", entry.getKey())
                    .containsExactlyInAnyOrderElementsOf(entry.getValue());
            assertThat(d.owningPlugins()).as("owning-plugins sorted for %s", entry.getKey()).isSorted();
            assertThat(d.version()).as("version for %s", entry.getKey()).isEqualTo(1);
            assertThat(d.confidenceClass()).as("v1 default confidence-class for %s", entry.getKey())
                    .isEqualTo("varies");
            assertThat(d.description()).as("v1 default description for %s", entry.getKey()).isEmpty();
        }
    }

    @Test
    void manualReservedPrefixEntryIsCoreOwnedAndManualClass() {
        EdgeTypeRegistry registry = buildFromServiceLoader();
        EdgeTypeDescriptor manual = registry.lookup("manual.*").orElseThrow();
        assertThat(manual.owningPlugins()).containsExactly("core");
        assertThat(manual.confidenceClass()).isEqualTo("MANUAL");
        assertThat(manual.version()).isEqualTo(1);
    }

    @Test
    void hasRiskResolvesToTheSortedFourPluginOwnerList() {
        EdgeTypeRegistry registry = buildFromServiceLoader();
        assertThat(registry.lookup("has_risk").orElseThrow().owningPlugins())
                .containsExactly("java-source", "properties", "spring-security", "struts-xml");
    }

    @Test
    void lookupUnknownNameReturnsEmptyWithoutThrowing() {
        EdgeTypeRegistry registry = buildFromServiceLoader();
        assertThat(registry.lookup("no.such.type")).isEmpty();
        assertThat(registry.lookup(null)).isEmpty();
    }
}
