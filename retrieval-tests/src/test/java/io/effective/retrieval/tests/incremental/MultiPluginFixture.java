package io.effective.retrieval.tests.incremental;

import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;

/**
 * Feature 162 (T011/FR-008): a small single-module Maven project whose tree activates a PRODUCER of
 * EVERY declared-safe plugin (jpa-hibernate, mybatis, properties, scheduling, tests-junit, web-xml,
 * sql-schema, struts-xml, markdown, javascript, freemarker, spring-security — plus java-source) AND
 * the NON-per-file-safe plugins (maven is intrinsically active on any pom; spring-data-jpa via a repo
 * interface). The oracle runs the 157 edit-set over this fixture so a mis-declared plugin (which would
 * drop or corrupt an artifact on the incremental path) fails the five-dimension full-rebuild oracle.
 *
 * <p>Plugins are loaded by descriptor id via {@link ServiceLoader} (the real registered plugins, not
 * synthetic stand-ins) so {@code tests-junit}/{@code properties} — which are runtime-scoped on the test
 * classpath — are usable without a compile-time import or a pom change.
 */
final class MultiPluginFixture {

    /** The declared-safe plugin ids the oracle must exercise a producer of (FR-005/FR-008). */
    static final List<String> DECLARED_SAFE_IDS = List.of(
            "java-source", "jpa-hibernate", "mybatis", "properties", "scheduling", "tests-junit",
            "web-xml", "sql-schema", "struts-xml", "markdown", "javascript", "freemarker",
            "spring-security");

    /**
     * The non-per-file-safe plugins that must re-extract fully on the incremental path (FR-006).
     * Feature 164 adds {@code liquibase} (a {@code *.xml}-owning unsafe plugin emitting a logical-name
     * changeset artifact with no on-disk file) so the headline {@code .java}-edit skip + the SC-004
     * logical-name completeness case are proven. Type domains: maven={@code pom.xml},
     * spring-data-jpa={@code *.java}, liquibase={@code *.xml}.
     */
    static final List<String> UNSAFE_IDS = List.of("maven", "spring-data-jpa", "liquibase");

    private MultiPluginFixture() {
    }

    /** All declared-safe + unsafe plugins, freshly instantiated, loaded by id from the ServiceLoader. */
    static List<RetrievalPlugin> plugins() {
        List<String> wanted = new ArrayList<>(DECLARED_SAFE_IDS);
        wanted.addAll(UNSAFE_IDS);
        Map<String, RetrievalPlugin> byId = new LinkedHashMap<>();
        for (RetrievalPlugin p : ServiceLoader.load(RetrievalPlugin.class)) {
            if (p.descriptor() != null) {
                byId.putIfAbsent(p.descriptor().id(), p);
            }
        }
        List<RetrievalPlugin> result = new ArrayList<>();
        for (String id : wanted) {
            RetrievalPlugin p = byId.get(id);
            if (p != null) {
                result.add(p);
            }
        }
        return result;
    }

    /** Only the declared-safe plugins (no maven/spring-data-jpa), freshly instantiated, by id. */
    static List<RetrievalPlugin> safeOnlyPlugins() {
        Map<String, RetrievalPlugin> byId = new LinkedHashMap<>();
        for (RetrievalPlugin p : ServiceLoader.load(RetrievalPlugin.class)) {
            if (p.descriptor() != null) {
                byId.putIfAbsent(p.descriptor().id(), p);
            }
        }
        List<RetrievalPlugin> result = new ArrayList<>();
        for (String id : DECLARED_SAFE_IDS) {
            RetrievalPlugin p = byId.get(id);
            if (p != null) {
                result.add(p);
            }
        }
        return result;
    }

    /** The ids actually resolvable from the classpath (so a test can assume-skip if any are missing). */
    static List<String> resolvableIds() {
        return plugins().stream().map(p -> p.descriptor().id()).toList();
    }

    /** Feature 164: a single plugin by id from the ServiceLoader (e.g. spring-beans for the no-filePatterns
     *  fallback test), freshly instantiated. Empty when the id is not on the classpath. */
    static java.util.Optional<RetrievalPlugin> pluginById(String id) {
        for (RetrievalPlugin p : ServiceLoader.load(RetrievalPlugin.class)) {
            if (p.descriptor() != null && id.equals(p.descriptor().id())) {
                return java.util.Optional.of(p);
            }
        }
        return java.util.Optional.empty();
    }

    /** Seeds the multi-plugin Maven module tree under {@code proj}. */
    static void seed(Path proj) throws IOException {
        // --- Maven reactor: parent pom + one child module (maven plugin is intrinsically active). ---
        write(proj, "pom.xml", """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>com.example</groupId>
                  <artifactId>multi-parent</artifactId>
                  <version>1.0.0</version>
                  <packaging>pom</packaging>
                  <modules>
                    <module>app</module>
                  </modules>
                </project>
                """);
        write(proj, "app/pom.xml", """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <parent>
                    <groupId>com.example</groupId>
                    <artifactId>multi-parent</artifactId>
                    <version>1.0.0</version>
                  </parent>
                  <artifactId>app</artifactId>
                </project>
                """);

        String src = "app/src/main/java/com/example";
        String test = "app/src/test/java/com/example";
        String res = "app/src/main/resources";

        // --- java-source: a plain class (the edit target for the safe-owned modify). ---
        write(proj, src + "/Widget.java", """
                package com.example;
                public class Widget {
                    public int size() { return 1; }
                }
                """);

        // --- jpa-hibernate: a JPA @Entity (+ materialized db.table). ---
        write(proj, src + "/Customer.java", """
                package com.example;
                import javax.persistence.Entity;
                import javax.persistence.Table;
                import javax.persistence.Id;
                @Entity
                @Table(name = "customers")
                public class Customer {
                    @Id
                    private Long id;
                }
                """);

        // --- scheduling: a @Scheduled method. ---
        write(proj, src + "/Sweeper.java", """
                package com.example;
                import org.springframework.scheduling.annotation.Scheduled;
                public class Sweeper {
                    @Scheduled(fixedRate = 1000)
                    public void sweep() { }
                }
                """);

        // --- spring-data-jpa (UNSAFE): a repository interface over the entity. ---
        write(proj, src + "/CustomerRepository.java", """
                package com.example;
                import org.springframework.data.jpa.repository.JpaRepository;
                public interface CustomerRepository extends JpaRepository<Customer, Long> {
                }
                """);

        // --- tests-junit: a JUnit test class. ---
        write(proj, test + "/WidgetTest.java", """
                package com.example;
                import org.junit.jupiter.api.Test;
                class WidgetTest {
                    @Test
                    void sizeIsOne() { }
                }
                """);

        // --- mybatis: a mapper XML. ---
        write(proj, res + "/mappers/WidgetMapper.xml", """
                <!DOCTYPE mapper PUBLIC "-//mybatis.org//DTD Mapper 3.0//EN" "http://mybatis.org/dtd/mybatis-3-mapper.dtd">
                <mapper namespace="com.example.WidgetMapper">
                  <select id="findWidget">
                    SELECT ID FROM widgets WHERE ID = #{id}
                  </select>
                </mapper>
                """);

        // --- properties: a .properties file. ---
        write(proj, res + "/app.properties", "app.name=multi\napp.size=1\n");

        // --- web-xml: a web.xml deployment descriptor. ---
        write(proj, "app/src/main/webapp/WEB-INF/web.xml", """
                <web-app>
                  <servlet>
                    <servlet-name>main</servlet-name>
                    <servlet-class>com.example.MainServlet</servlet-class>
                  </servlet>
                  <servlet-mapping>
                    <servlet-name>main</servlet-name>
                    <url-pattern>/main</url-pattern>
                  </servlet-mapping>
                </web-app>
                """);

        // --- sql-schema: a CREATE TABLE under the default `db/` root that CONVERGES on the jpa
        // db.table id (customers) — the cross-producer converging-id surface (FR-008(b)). The
        // `widgets` table now ALSO converges with the MyBatis sink (Feature 247: WidgetMapper reads
        // widgets), so to keep sql-schema's producer presence independent of cross-producer dedup
        // merge-order, add `sql_only_audit`, a table no other plugin references. ---
        write(proj, "db/widgets.sql", """
                CREATE TABLE widgets (
                  id BIGINT PRIMARY KEY,
                  name VARCHAR(255)
                );
                CREATE TABLE customers (
                  id BIGINT PRIMARY KEY
                );
                CREATE TABLE sql_only_audit (
                  id BIGINT PRIMARY KEY
                );
                """);

        // --- struts-xml: a struts.xml action config. ---
        write(proj, res + "/struts.xml", """
                <!DOCTYPE struts PUBLIC "-//Apache Software Foundation//DTD Struts Configuration 2.5//EN" "http://struts.apache.org/dtds/struts-2.5.dtd">
                <struts>
                  <package name="default" namespace="/" extends="struts-default">
                    <action name="hello" class="com.example.HelloAction">
                      <result>/hello.jsp</result>
                    </action>
                  </package>
                </struts>
                """);

        // --- markdown: a docs file. ---
        write(proj, "README.md", "# Multi\n\nA fixture project.\n\n## Section\n\nBody.\n");

        // --- javascript: a .js file under the resolved resource-main root (src/main/resources/static). ---
        write(proj, "app/src/main/resources/static/app.js",
                "import {x} from './util.js';\nfunction run() { return x; }\n");

        // --- freemarker: a .ftl template. ---
        write(proj, "app/src/main/resources/templates/page.ftl", "<#assign t = 1>\n<html>${t}</html>\n");

        // --- retrieval-profile.yml: a liquibase searchPath so the master's <include> resolves against the
        // RESOURCE ROOT (app/src/main/resources) and the library reports the included changeSet's file as
        // the RESOURCE-ROOT-relative `changesets/tables.xml` — NOT a walked project-relative path. That
        // makes the changeset a LOGICAL-NAME artifact with no on-disk file (the per-file fact cache
        // deliberately drops it; the 164 per-plugin snapshot must carry it — SC-004). ---
        write(proj, "retrieval-profile.yml", """
                pluginSettings:
                  liquibase:
                    changelogs:
                      - app/src/main/resources/db/master.xml
                    searchPath:
                      - app/src/main/resources
                """);

        // --- liquibase (UNSAFE, *.xml): a master changelog that <include>s a child by a
        // RESOURCE-ROOT-relative path. The master is the explicit entry-point changelog; its `customers`
        // createTable CONVERGES on the jpa/sql-schema db.table:customers id — the cross-producer dedup-merge
        // surface (FR-004b). ---
        write(proj, res + "/db/master.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <databaseChangeLog
                    xmlns="http://www.liquibase.org/xml/ns/dbchangelog"
                    xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                    xsi:schemaLocation="http://www.liquibase.org/xml/ns/dbchangelog http://www.liquibase.org/xml/ns/dbchangelog/dbchangelog-3.8.xsd">
                  <include file="changesets/tables.xml"/>
                </databaseChangeLog>
                """);
        write(proj, res + "/changesets/tables.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <databaseChangeLog
                    xmlns="http://www.liquibase.org/xml/ns/dbchangelog"
                    xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                    xsi:schemaLocation="http://www.liquibase.org/xml/ns/dbchangelog http://www.liquibase.org/xml/ns/dbchangelog/dbchangelog-3.8.xsd">
                  <changeSet id="1" author="alice">
                    <createTable tableName="customers">
                      <column name="id" type="bigint"/>
                    </createTable>
                  </changeSet>
                </databaseChangeLog>
                """);

        // --- spring-security: an applicationContext-security XML. ---
        write(proj, res + "/applicationContext-security.xml", """
                <beans:beans xmlns="http://www.springframework.org/schema/security"
                             xmlns:beans="http://www.springframework.org/schema/beans">
                  <http>
                    <intercept-url pattern="/admin/**" access="ROLE_ADMIN"/>
                  </http>
                </beans:beans>
                """);
    }

    static void write(Path root, String rel, String content) throws IOException {
        Path file = root.resolve(rel);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
