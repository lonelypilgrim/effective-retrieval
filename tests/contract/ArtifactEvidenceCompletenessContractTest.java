package contract;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * §III evidence-completeness contract test (Phase C Task 3 / feature 048).
 *
 * <p>Walks a synthetic Maven-shaped project containing one minimal example
 * file per registered plugin's primary input, runs each plugin's
 * artifact extractor, and asserts the four D8 evidence rules on every
 * emitted Artifact's Evidence list:
 *
 * <ol>
 *   <li>{@code evidence.size() >= 1} (every artifact carries evidence)
 *   <li>At least one Evidence entry has {@code producer == plugin.id}
 *       (rejects evidence emitted with a wrong producer string)
 *   <li>{@code sourcePath} is either null OR project-root-relative
 *       AND not a {@code file://} URI
 *   <li>{@code lineStart} is either null OR {@code >= 1} (no 0-based off-by-one)
 * </ol>
 *
 * <p>{@code lineEnd >= lineStart} is enforced by the {@link Evidence} record
 * itself at construction time ({@code Evidence.java:18-20}); this test verifies
 * that construction succeeded for every emitted Artifact.
 *
 * <p>The test is synthetic-fixture only (D9): no real large enterprise corpus data, no I/O
 * beyond the TempDir-scoped fixture files. New plugin authors extend the
 * fixture via {@link #writeFixtures(Path)} when their plugin lands; see
 * D8 for the js.file (Task 5) and summary-completeness (Task 6) follow-ups.
 */
class ArtifactEvidenceCompletenessContractTest {

    @TempDir
    Path projectRoot;

    @Test
    void allRegisteredPluginsEmitArtifactsWithValidEvidence() throws IOException {
        writeFixtures(projectRoot);

        List<RetrievalPlugin> plugins = discoverPlugins();
        List<String> pluginIds = plugins.stream().map(p -> p.descriptor().id()).toList();
        assertThat(pluginIds)
                .as("ServiceLoader MUST discover all active plugins by id (feature 067 added "
                        + "properties + tests-junit; feature 106 added liquibase). If a plugin is missing, "
                        + "add an explicit test-scope dep in retrieval-tests/pom.xml — do not rely on the "
                        + "distribution shade JAR being current at test time.")
                .contains("java-source", "spring-beans", "jpa-hibernate", "mybatis",
                        "sql-schema", "freemarker", "spring-security", "struts-xml",
                        "javascript", "properties", "tests-junit", "liquibase", "web-xml",
                        "spring-data-jpa", "maven", "javadoc", "markdown");

        Map<String, List<Artifact>> byPlugin = extractByPlugin(plugins);

        // Feature 287: plugins with ZERO registered artifactExtractors are link-only BY DESIGN (this
        // guard's "every plugin emits an artifact" premise does not apply to them — no fixture file could
        // ever make an empty artifactExtractors() list produce an artifact). retrieval-plugin-lexical-join
        // is the first such plugin (Non-Goal: "No new artifact kinds. The feature emits links only");
        // its own artifact-independence is instead proven by LexicalJoinFixtureIntegrationTest (the
        // cross-plugin link-generation contract).
        Map<String, RetrievalPlugin> pluginsById = new LinkedHashMap<>();
        plugins.forEach(p -> pluginsById.put(p.descriptor().id(), p));

        // Sanity: every ARTIFACT-PRODUCING plugin emitted at least 1 artifact against the fixture
        // (otherwise either the fixture is too sparse or the plugin's defaults don't match the Maven
        // layout; both are gaps the test must surface).
        SoftAssertions soft = new SoftAssertions();
        byPlugin.forEach((pluginId, artifacts) -> {
            if (pluginsById.get(pluginId).artifactExtractors().isEmpty()) {
                return; // link-only plugin: no artifactExtractors registered, so nothing to assert here.
            }
            soft.assertThat(artifacts)
                    .as("Plugin %s MUST emit >=1 artifact against the synthetic fixture; "
                            + "if it didn't, the fixture is missing an input file for that plugin "
                            + "OR the plugin's default roots don't cover Maven layout.", pluginId)
                    .isNotEmpty();
        });

        // Assert D8 rules on every emitted artifact's evidence list.
        byPlugin.forEach((pluginId, artifacts) -> {
            for (Artifact artifact : artifacts) {
                assertEvidenceCompleteness(soft, pluginId, artifact);
            }
        });

        // 057 (FR-017/D8): the js.file artifact carries the new additive fields.
        Artifact jsFile = byPlugin.getOrDefault("javascript", List.of()).stream()
                .filter(a -> "js.file".equals(a.kind())).findFirst().orElse(null);
        soft.assertThat(jsFile).as("javascript plugin MUST emit a js.file artifact").isNotNull();
        if (jsFile != null) {
            soft.assertThat(jsFile.fields())
                    .as("057: js.file MUST carry language/classes/moduleImports/functions fields")
                    .containsKeys("language", "classes", "moduleImports", "functions");
            soft.assertThat(jsFile.fields().get("language")).isEqualTo("javascript");
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> fns = (List<Map<String, Object>>) jsFile.fields().get("functions");
            soft.assertThat(fns)
                    .as("057: every js.file function entry carries a kind discriminator")
                    .isNotEmpty()
                    .allMatch(f -> f.containsKey("kind"));
        }

        soft.assertAll();
    }

    private static void assertEvidenceCompleteness(
            SoftAssertions soft, String pluginId, Artifact artifact) {
        String label = pluginId + " / kind=" + artifact.kind() + " / id=" + artifact.id();

        // D8 Task 6 (051) extension: summary completeness — every artifact MUST
        // carry a non-blank summary, either the templated stub OR the plugin's
        // 051 override. Plugins that override RetrievalPlugin.summarize() MUST
        // return non-blank; the default implementation preserves artifact.summary()
        // which extractors already populate.
        soft.assertThat(artifact.summary())
                .as("[%s] D8 / 051: Artifact.summary MUST be non-blank", label)
                .isNotBlank();

        // Rule 1: evidence.size() >= 1
        soft.assertThat(artifact.evidence())
                .as("[%s] §III: every Artifact MUST carry >=1 Evidence", label)
                .isNotEmpty();
        if (artifact.evidence().isEmpty()) {
            // Skip remaining rules — they'd NPE on the empty list.
            return;
        }

        // Rule 2: at least one Evidence has producer == plugin id.
        List<String> producers = artifact.evidence().stream().map(Evidence::producer).toList();
        soft.assertThat(producers)
                .as("[%s] §III + D8: at least one Evidence.producer MUST equal plugin id "
                        + "(rejects evidence emitted with a wrong producer string). Observed producers: %s",
                        label, producers)
                .contains(pluginId);

        // Rules 1b + 3 + 4 applied to EVERY Evidence entry.
        for (int i = 0; i < artifact.evidence().size(); i++) {
            Evidence evidence = artifact.evidence().get(i);
            String evidenceLabel = label + " / evidence[" + i + "]";

            // Rule 1b: producer is non-blank (Evidence record enforces this via
            // its required() check at construction; the assertion here makes the
            // contract self-evident and protects against a future record change
            // that loosens the constraint).
            soft.assertThat(evidence.producer())
                    .as("[%s] §III + D8: Evidence.producer MUST be non-blank "
                            + "(Evidence record enforces; test pins the contract)",
                            evidenceLabel)
                    .isNotBlank();

            // Rule 3a: sourcePath is nullable but must not be absolute when set.
            if (evidence.sourcePath() != null) {
                soft.assertThat(Path.of(evidence.sourcePath()).isAbsolute())
                        .as("[%s] §III: Evidence.sourcePath MUST be project-root-relative, not absolute. Observed: %s",
                                evidenceLabel, evidence.sourcePath())
                        .isFalse();
                // Rule 3b: must not be a file:// URI either.
                soft.assertThat(evidence.sourcePath())
                        .as("[%s] §III: Evidence.sourcePath MUST NOT be a file:// URI. Observed: %s",
                                evidenceLabel, evidence.sourcePath())
                        .doesNotStartWith("file://");
            }

            // Rule 4: lineStart MUST be non-null AND 1-based for every Evidence
            // emitted against the synthetic fixture. Constitution §III allows
            // null lineStart only when the parser cannot supply it (HEURISTIC
            // fallback); the fixture is deliberately well-formed so all parsers
            // CAN locate the source — a null here is a real plugin defect.
            soft.assertThat(evidence.lineStart())
                    .as("[%s] §III: Evidence.lineStart MUST be non-null AND 1-based for "
                            + "extractors run against the synthetic fixture (fixture inputs are well-formed; "
                            + "null indicates the extractor lost positional info on a normal input)",
                            evidenceLabel)
                    .isNotNull()
                    .isGreaterThanOrEqualTo(1);
            // Note: lineEnd >= lineStart enforced at Evidence construction (Evidence.java:18-20).
        }
    }

    private List<RetrievalPlugin> discoverPlugins() {
        List<RetrievalPlugin> plugins = new ArrayList<>();
        for (RetrievalPlugin plugin : ServiceLoader.load(RetrievalPlugin.class)) {
            plugins.add(plugin);
        }
        return plugins;
    }

    private Map<String, List<Artifact>> extractByPlugin(List<RetrievalPlugin> plugins) {
        // Synthetic profile points pluginSettings at the fixture roots so plugins
        // whose defaults don't match the Maven layout (e.g., freemarker, struts-xml)
        // still discover their files. Each plugin's id is stable.
        // ArtifactLookup `query -> null` is safe: Phase B extractors do not
        // cross-resolve artifact ids during the artifact extraction phase
        // (cross-kind reads happen later, during link extraction via LinkContext).
        Map<String, Object> pluginSettings = new LinkedHashMap<>();
        pluginSettings.put("freemarker", Map.of(
                "roots", List.of("src/main/webapp/WEB-INF/templates"),
                "extensions", List.of(".ftl")));
        pluginSettings.put("spring-security", Map.of(
                "roots", List.of("src/main/resources")));
        pluginSettings.put("struts-xml", Map.of(
                "roots", List.of("src/main/resources")));
        pluginSettings.put("sql-schema", Map.of(
                "roots", List.of("src/main/resources/db"),
                "extensions", List.of(".sql")));
        pluginSettings.put("javascript", Map.of(
                "roots", List.of("src/main/webapp/js")));
        // Feature 249: configure the generic annotation-entrypoint plugin against an annotation already in
        // the fixture (@Scheduled on CustomerService.nightly), so it emits an entrypoint.annotated artifact
        // via the default src/main/java scan (this guard requires every discovered plugin to emit >=1).
        pluginSettings.put("annotation-entrypoint", Map.of(
                "annotations", List.of("Scheduled")));
        // Feature 261: configure the entrypoint-xml plugin against the controller.xml fixture so it emits
        // an entrypoint.profile artifact (this guard requires every discovered plugin to emit >=1). The
        // artifact-extractor phase needs no Java handler to resolve (links run later).
        pluginSettings.put("entrypoint-xml", Map.of(
                "rules", List.of(new LinkedHashMap<>(Map.of(
                        "name", "ofbiz.controller",
                        "files", List.of("**/WEB-INF/controller.xml"),
                        "element", "request-map",
                        "idAttributes", List.of("uri", "method"),
                        "urlAttribute", "uri",
                        "handler", new LinkedHashMap<>(Map.of(
                                "childElement", "event",
                                "where", Map.of("type", "java"),
                                "classAttribute", "path",
                                "methodAttribute", "invoke")))))));
        // Feature 294: configure xml-fallback against a synthetic unmodeled XML file so it emits >=1
        // xml.element artifact (opt-in plugin; without this fixture+settings it is correctly inert).
        pluginSettings.put("xml-fallback", Map.of(
                "files", List.of("**/opencms-system.xml")));

        ProjectProfile profile = new ProjectProfile("evidence-audit-fixture", projectRoot,
                List.of(), List.of(), pluginSettings, List.of(), Map.of(), null);

        Map<String, List<Artifact>> byPlugin = new LinkedHashMap<>();
        for (RetrievalPlugin plugin : plugins) {
            String pluginId = plugin.descriptor().id();
            ExtractionContext context = new ExtractionContext(profile, query -> null);
            List<Artifact> emitted = new ArrayList<>();
            for (ArtifactExtractor extractor : plugin.artifactExtractors()) {
                emitted.addAll(extractor.extract(projectRoot, context));
            }
            byPlugin.put(pluginId, emitted);
        }
        return byPlugin;
    }

    /**
     * Synthetic fixture writer — the documented extension point for future
     * plugins. Task 5 (045) adds a js.file fixture here; Task 6 (051) does NOT
     * add a fixture but adds a summary-completeness assertion in
     * {@link #assertEvidenceCompleteness}. Any plugin whose extractor expects
     * specific filenames/extensions/roots adds matching entries to the
     * pluginSettings map in {@link #extractByPlugin} as well as a fixture
     * file here.
     */
    private static void writeFixtures(Path projectRoot) throws IOException {
        // java-source + jpa-hibernate (shares the Java extractor; jpa scans annotations) + scheduling
        // (feature 158) — the @Scheduled method makes the scheduling plugin emit a
        // scheduling.scheduled_method artifact via its default src/main/java root scan (R7: this guard
        // AMBUSHED 154/155 at clean-verify, so the fixture input is added explicitly for the new plugin).
        writeFile(projectRoot, "src/main/java/com/example/CustomerService.java", """
                package com.example;

                import jakarta.persistence.Entity;
                import org.springframework.scheduling.annotation.Scheduled;

                @Entity
                public class CustomerService {
                    private long id;
                    public long id() { return id; }

                    @Scheduled(cron = "0 0 2 * * *")
                    public void nightly() {
                    }
                }
                """);

        // spring-data-jpa (feature 154) — a repository interface extending an import-confirmed Spring Data
        // marker over the @Entity above, so the plugin emits a springdata.repository artifact via its
        // default src/main/java root scan (entity FQN resolves to com.example.CustomerService).
        writeFile(projectRoot, "src/main/java/com/example/CustomerRepository.java", """
                package com.example;

                import org.springframework.data.jpa.repository.JpaRepository;

                public interface CustomerRepository extends JpaRepository<CustomerService, Long> {
                }
                """);

        // jaxrs (feature 350) — a root resource CLASS with a type-level @Path and one designator
        // method, so the plugin emits a jaxrs.endpoint artifact via its default src/main/java root
        // scan. Deliberately a class rather than an interface: an interface root would exercise the
        // INFERRED arm, and this contract is about evidence completeness on the ordinary path.
        writeFile(projectRoot, "src/main/java/com/example/CustomerResource.java", """
                package com.example;

                import jakarta.ws.rs.GET;
                import jakarta.ws.rs.Path;

                @Path("/customers")
                public class CustomerResource {
                    @GET
                    @Path("/{id}")
                    public String find(String id) {
                        return id;
                    }
                }
                """);

        // spring-beans
        writeFile(projectRoot, "src/main/resources/applicationContext.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <beans xmlns="http://www.springframework.org/schema/beans">
                    <bean id="customerService" class="com.example.CustomerService"/>
                </beans>
                """);

        // spring-security
        writeFile(projectRoot, "src/main/resources/applicationContext-security.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <beans:beans xmlns="http://www.springframework.org/schema/security"
                             xmlns:beans="http://www.springframework.org/schema/beans">
                    <http>
                        <intercept-url pattern="/admin/**" access="hasRole('ADMIN')"/>
                    </http>
                </beans:beans>
                """);

        // struts-xml (Struts 2.x format — exercises Task 1b path)
        writeFile(projectRoot, "src/main/resources/struts.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <struts>
                    <package name="default">
                        <action name="customers" class="com.example.CustomerService"/>
                    </package>
                </struts>
                """);

        // mybatis
        writeFile(projectRoot, "src/main/resources/mappers/CustomerMapper.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE mapper PUBLIC "-//mybatis.org//DTD Mapper 3.0//EN"
                        "http://mybatis.org/dtd/mybatis-3-mapper.dtd">
                <mapper namespace="com.example.CustomerMapper">
                    <select id="findById" resultType="map">
                        SELECT * FROM customer WHERE id = #{id}
                    </select>
                </mapper>
                """);

        // properties (feature 067) — one config.property per key
        writeFile(projectRoot, "src/main/resources/application.properties", """
                # application configuration
                customerService.timeout=30
                app.name=Example
                """);

        // tests-junit (feature 067) — one test.junit.method per @Test
        writeFile(projectRoot, "src/test/java/com/example/CustomerServiceTest.java", """
                package com.example;

                import org.junit.jupiter.api.Test;

                class CustomerServiceTest {
                    @Test
                    void id() {
                    }
                }
                """);

        // sql-schema (DDL with one CREATE TABLE)
        writeFile(projectRoot, "src/main/resources/db/schema.sql", """
                CREATE TABLE customer (
                    id BIGINT PRIMARY KEY,
                    name VARCHAR(255) NOT NULL
                );
                """);

        // ofbiz-entity (feature 256) — one entitymodel.xml with a physical <entity> so the ofbiz-entity
        // plugin emits a db.table (EXACT, producer=ofbiz-entity, project-relative path, 1-based <entity>
        // line) via its default entitymodel*.xml discovery + <entitymodel> root sniff. The plugin is
        // discovery-gated (FR-011), so without this fixture it is correctly inert and would trip the
        // every-plugin-emits guard (the same way 154/155/158 were ambushed at clean-verify).
        writeFile(projectRoot, "entitydef/entitymodel.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <entitymodel>
                    <entity entity-name="Customer">
                        <field name="customerId" type="id"/>
                    </entity>
                </entitymodel>
                """);

        // ofbiz-testdef (feature 259) — one testdef/*.xml with a <junit-test-suite class-name>, so the
        // discovery-gated ofbiz-testdef plugin emits a test.suite.junit evidence artifact + a
        // test.junit.method source artifact. Without this fixture the plugin is correctly inert and would
        // trip the every-plugin-emits guard.
        writeFile(projectRoot, "framework/base/testdef/basetests.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <test-suite suite-name="basetests">
                    <junit-test-suite class-name="org.apache.ofbiz.base.test.BaseUnitTests"/>
                </test-suite>
                """);

        // entrypoint-xml (feature 261) — an OFBiz-style controller.xml (default namespace) with a
        // request-map → event so the entrypoint-xml plugin emits an entrypoint.profile artifact
        // (role.entry, urlPatterns, INFERRED element-site evidence) via the configured rule. Without this
        // fixture the rule matches nothing and the plugin is correctly inert, tripping the
        // every-plugin-emits guard (the same way 154/155/158/256/259 were ambushed at clean-verify).
        writeFile(projectRoot, "src/main/webapp/WEB-INF/controller.xml", """
                <site-conf xmlns="http://ofbiz.apache.org/Site-Conf">
                    <request-map uri="/customers" method="get">
                        <event type="java" path="com.example.CustomerService" invoke="list"/>
                    </request-map>
                </site-conf>
                """);

        // xml-fallback (feature 294) — a small unmodeled XML config file matched by the configured glob above.
        writeFile(projectRoot, "src/main/resources/opencms-system.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <opencms>
                  <system>
                    <loginmanager class="com.example.CustomerService">enabled</loginmanager>
                  </system>
                </opencms>
                """);

        // freemarker
        writeFile(projectRoot, "src/main/webapp/WEB-INF/templates/customer.ftl", """
                <#include "header.ftl">
                <h1>${customer.name}</h1>
                <#macro footer>(c)</#macro>
                """);

        // liquibase (feature 106) — one databaseChangeLog with a changeSet + createTable, so the plugin
        // emits a db.table + liquibase.changeset artifact via its generic default XML discovery.
        writeFile(projectRoot, "src/main/resources/db/changelog/db.changelog.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <databaseChangeLog
                    xmlns="http://www.liquibase.org/xml/ns/dbchangelog"
                    xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                    xsi:schemaLocation="http://www.liquibase.org/xml/ns/dbchangelog
                        http://www.liquibase.org/xml/ns/dbchangelog/dbchangelog-4.3.xsd">
                  <changeSet id="1" author="example">
                    <createTable tableName="customer">
                      <column name="id" type="bigint"/>
                    </createTable>
                  </changeSet>
                </databaseChangeLog>
                """);

        // javascript (Task 5 / 045; 057 enriches it to exercise kind/classes/language/moduleImports)
        writeFile(projectRoot, "src/main/webapp/js/customer.js", """
                import { format } from "./util.js";
                function loadCustomer(id) {
                    return $.get("/api/customer/" + id);
                }
                const render = (c) => c.name;
                class CustomerView {
                    show() {}
                }
                """);

        // web-xml (feature 150) — a web.xml with a servlet + mapping + filter + listener, so the plugin
        // emits web.servlet/web.filter/web.listener/web.mapping artifacts via its name-based discovery.
        writeFile(projectRoot, "src/main/webapp/WEB-INF/web.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <web-app xmlns="https://jakarta.ee/xml/ns/jakartaee" version="6.0">
                    <listener>
                        <listener-class>com.example.web.BootListener</listener-class>
                    </listener>
                    <filter>
                        <filter-name>encoding</filter-name>
                        <filter-class>com.example.web.EncodingFilter</filter-class>
                    </filter>
                    <filter-mapping>
                        <filter-name>encoding</filter-name>
                        <url-pattern>/*</url-pattern>
                    </filter-mapping>
                    <servlet>
                        <servlet-name>dispatcher</servlet-name>
                        <servlet-class>com.example.web.DispatcherServlet</servlet-class>
                    </servlet>
                    <servlet-mapping>
                        <servlet-name>dispatcher</servlet-name>
                        <url-pattern>/app/*</url-pattern>
                    </servlet-mapping>
                </web-app>
                """);

        // markdown (feature 161) — a top-level README.md under the auto-detected docs root so the markdown
        // plugin emits a doc.file (docKind=readme) + a doc.section, each with valid producer=markdown /
        // project-root-relative path / 1-based line evidence. The doc.file MUST carry lineStart=1 (the I1
        // evidence-completeness guard for the new kinds).
        writeFile(projectRoot, "README.md", """
                # Example Project

                A short overview.

                ## Setup

                Run `mvn install` to build.
                """);

        // maven (feature 155) — a multi-module reactor pom so the maven plugin emits >=1 build.maven.module
        // artifact (root + one child), exercising the evidence-completeness guard for the new kind (R7: this
        // guard AMBUSHED 154 at clean-verify, so the fixture is added explicitly).
        writeFile(projectRoot, "pom.xml", """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <groupId>com.example</groupId>
                  <artifactId>example-parent</artifactId>
                  <version>1.0</version>
                  <packaging>pom</packaging>
                  <modules>
                    <module>example-core</module>
                  </modules>
                </project>
                """);
        writeFile(projectRoot, "example-core/pom.xml", """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <groupId>com.example</groupId>
                  <artifactId>example-core</artifactId>
                  <version>1.0</version>
                </project>
                """);

        // javadoc (feature 160) — a generated-Javadoc HTML page under the auto-detected apidocs/ root so
        // the javadoc plugin emits >=1 javadoc.class/javadoc.method artifact with a TRACKED lineStart>=1
        // (the I3 / 154-ambush guard for the new kinds). Real JDK-11+ selector structure (generator meta,
        // class-description, type-name-label, package breadcrumb, section.detail[id]).
        writeFile(projectRoot, "apidocs/com/example/Doc.html", """
                <!DOCTYPE html>
                <html>
                <head>
                <meta name="generator" content="javadoc/ClassWriter">
                <title>Doc</title>
                </head>
                <body>
                <ul class="sub-nav-list">
                <li><a href="package-summary.html">com.example</a></li>
                </ul>
                <section class="class-description" id="class-description">
                <div class="type-signature"><span class="element-name type-name-label">Doc</span></div>
                <div class="block">A documented type.</div>
                </section>
                <section class="detail" id="run(java.lang.String)">
                <h3>run</h3>
                <div class="block">Runs with a name.</div>
                <dl class="notes">
                <dt>Parameters:</dt>
                <dd><code>name</code> - the name</dd>
                </dl>
                </section>
                </body>
                </html>
                """);
    }

    private static void writeFile(Path projectRoot, String relativePath, String content) throws IOException {
        Path file = projectRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
