package io.effective.retrieval.distribution;

import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.util.List;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class RuntimePluginScopeContractTest {
    @Test
    void distributionRuntimeDiscoversOnlyActiveFeaturePlugins() {
        List<String> pluginIds = ServiceLoader.load(RetrievalPlugin.class)
                .stream()
                .map(ServiceLoader.Provider::get)
                .map(plugin -> plugin.descriptor().id())
                .sorted()
                .toList();

        // Feature 067 activated the properties + tests-junit plugins (previously dormant: no
        // RetrievalPlugin SPI class, not in the distribution pom). Feature 106 added the liquibase
        // plugin (Liquibase XML changelog parsing). Feature 150 added the web-xml plugin (web.xml
        // Servlet/filter/listener/mapping extraction). Feature 154 added the spring-data-jpa plugin
        // (springdata.repository extraction + repository_for_entity/queries_entity links). Feature 155
        // added the maven plugin (build.maven.module + declares_dependency/parent_of/aggregates). Feature 158
        // added the scheduling plugin (scheduling.scheduled_method/scheduling.quartz_job + scheduling.runs).
        // Feature 160 added the javadoc plugin (javadoc.class/javadoc.method + documents/javadoc.references).
        // Feature 161 added the markdown plugin (doc.file/doc.section + doc.contains/doc.references/
        // doc.superseded_by/doc.supersedes). Feature 249 added the annotation-entrypoint plugin
        // (entrypoint.annotated + role.entry + a SELF entrypoint-kind registration), sorted first.
        // Feature 256 added the ofbiz-entity plugin (OFBiz entitymodel.xml -> db.table + delegator
        // reads/writes), sorted after mybatis. Feature 259 added the ofbiz-testdef plugin (OFBiz
        // testdef/*.xml junit-test-suite -> tests links), sorted after ofbiz-entity. Feature 261 added the
        // entrypoint-xml plugin (XML-DSL entrypoint fallback: entrypoint.profile + role.entry +
        // entrypoint.profile.handled_by + a terminalFanOut entrypoint-kind registration), sorted after
        // annotation-entrypoint. Feature 287 added the lexical-join plugin (lexical.resolves_config_key +
        // lexical.binds_class cross-tier joins), sorted after jpa-hibernate. Feature 294 added the
        // xml-fallback plugin (opt-in generic xml.element minting), sorted last. Feature 350 added the
        // jaxrs plugin (jaxrs.endpoint + jaxrs.application, jaxrs.endpoint.handled_by +
        // jaxrs.endpoint.mounted_under, and a single-hop entrypoint-kind registration), sorted after
        // javascript. The set is now 25.
        assertThat(pluginIds)
                .containsExactly("annotation-entrypoint", "entrypoint-xml", "freemarker", "java-source",
                        "javadoc", "javascript", "jaxrs", "jpa-hibernate", "lexical-join", "liquibase",
                        "markdown", "maven", "mybatis", "ofbiz-entity", "ofbiz-testdef", "properties",
                        "scheduling", "spring-beans", "spring-data-jpa", "spring-security", "sql-schema",
                        "struts-xml", "tests-junit", "web-xml", "xml-fallback");
    }
}
