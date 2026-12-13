package io.effective.retrieval.tests.incremental;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.IncrementalCapabilities;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.api.plugin.sdk.FileSelector;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 162 (T008/FR-005/FR-007/FR-002): the per-plugin PER_FILE_SAFE guard for each declared plugin.
 *
 * <p>Two guarantees per declared-safe plugin:
 * <ol>
 *   <li><b>Capability retention (C1):</b> {@code descriptor().capabilities()} contains
 *       {@code PER_FILE_SAFE} AND still contains the plugin's pre-existing capability token — catching an
 *       accidental REPLACE of the existing list (11 of 12 plugins already carried a non-empty token).</li>
 *   <li><b>Per-extractor selector honoring (FR-007):</b> over a ≥2-file fixture with a single-file
 *       changed-file selector, EVERY registered artifact extractor (a) emits ZERO artifacts attributed to
 *       the EXCLUDED file, (b) emits the SAME ids/fields for the accepted file as an unrestricted run, and
 *       (c) each emitted {@code Artifact.producer()} equals the plugin id AND the {@code fileOf} source
 *       file (so the reload's producer-filter + ownership lookup cannot misfile it).</li>
 * </ol>
 */
class DeclaredPluginGuardTest {

    /** plugin id → its pre-existing capability token ("" = had List.of() before 162, i.e. jpa-hibernate). */
    private static final Map<String, String> PRE_EXISTING_TOKEN = Map.ofEntries(
            Map.entry("jpa-hibernate", ""),
            Map.entry("properties", "config.property-model"),
            Map.entry("scheduling", "scheduling.entrypoints"),
            Map.entry("tests-junit", "test.model"),
            Map.entry("web-xml", "web-xml.xml-extractor"),
            Map.entry("sql-schema", "sql.schema-model"),
            Map.entry("struts-xml", "struts-xml.xml-extractor"),
            Map.entry("markdown", "markdown.docs"),
            Map.entry("javascript", "javascript.file-extractor"),
            Map.entry("freemarker", "freemarker.template-extractor"),
            Map.entry("spring-security", "spring-security.rule-extractor"));

    private static RetrievalPlugin plugin(String id) {
        for (RetrievalPlugin p : ServiceLoader.load(RetrievalPlugin.class)) {
            if (p.descriptor() != null && id.equals(p.descriptor().id())) {
                return p;
            }
        }
        throw new IllegalStateException("plugin not on classpath: " + id);
    }

    private static void write(Path root, String rel, String content) throws IOException {
        Path file = root.resolve(rel);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private static ExtractionContext context(Path projectRoot, Set<String> accepted) {
        ProjectProfile profile = new ProjectProfile("default", projectRoot, List.of(), List.of(),
                Map.of(), List.of(), Map.of(), "gen-test");
        ExtractionContext ctx = new ExtractionContext(profile,
                query -> new io.effective.retrieval.core.api.model.ArtifactLookupResult(query, List.of(),
                        io.effective.retrieval.core.api.model.ResolutionState.UNRESOLVED, List.of()));
        ctx.setFileSelector(FileSelector.matchingExactly(accepted));
        return ctx;
    }

    private static String fileOf(Artifact a) {
        for (var ev : a.evidence()) {
            if (ev.sourcePath() != null && !ev.sourcePath().isBlank()) {
                return ev.sourcePath();
            }
        }
        String loc = a.sourceLocation();
        if (loc == null) {
            return null;
        }
        int idx = loc.lastIndexOf(":L");
        return idx > 0 ? loc.substring(0, idx) : loc;
    }

    /**
     * The core assertion engine: run EVERY artifact extractor of {@code plugin} over {@code projectRoot}
     * once accepting only {@code acceptedFile} and once accepting all of {@code allFiles}; assert the
     * excluded file contributes nothing, the accepted file's ids/fields are identical, and producer==id.
     */
    private void assertPerFileSafe(RetrievalPlugin plugin, Path projectRoot, String acceptedFile,
            Set<String> allFiles, String excludedFile) {
        String id = plugin.descriptor().id();

        // (1) capability retention.
        assertThat(plugin.descriptor().capabilities())
                .as("%s must declare PER_FILE_SAFE", id)
                .contains(IncrementalCapabilities.PER_FILE_SAFE);
        String token = PRE_EXISTING_TOKEN.get(id);
        if (token != null && !token.isEmpty()) {
            assertThat(plugin.descriptor().capabilities())
                    .as("%s must RETAIN its pre-existing capability token (no accidental replace)", id)
                    .contains(token);
        }

        List<ArtifactExtractor> extractors = plugin.artifactExtractors();
        assertThat(extractors).as("%s must register ≥1 artifact extractor", id).isNotEmpty();

        for (ArtifactExtractor extractor : extractors) {
            // Unrestricted run (accept all fixture files).
            List<Artifact> unrestricted = safe(extractor.extract(projectRoot, context(projectRoot, allFiles)));
            // Restricted run (accept ONLY the accepted file).
            List<Artifact> restricted = safe(extractor.extract(projectRoot,
                    context(projectRoot, Set.of(acceptedFile))));

            // (a) zero artifacts attributed to the excluded file under the restricted selector.
            assertThat(restricted).as("%s extractor must emit NOTHING for the excluded file %s", id, excludedFile)
                    .noneMatch(art -> excludedFile.equals(fileOf(art)));

            // (c) producer == plugin id AND producer's fileOf is the accepted source file.
            for (Artifact art : restricted) {
                assertThat(art.producer()).as("%s artifact producer must equal the plugin id", id).isEqualTo(id);
                assertThat(fileOf(art)).as("%s restricted artifact must be sourced from the accepted file", id)
                        .isEqualTo(acceptedFile);
            }

            // (b) the accepted file's ids+fields are IDENTICAL restricted-vs-unrestricted (per-file purity).
            assertThat(idFieldView(restricted))
                    .as("%s accepted-file artifacts must match the unrestricted run (per-file-safe)", id)
                    .isEqualTo(idFieldView(unrestricted.stream()
                            .filter(art -> acceptedFile.equals(fileOf(art))).toList()));
        }
    }

    private static List<Artifact> safe(List<Artifact> a) {
        return a == null ? List.of() : a;
    }

    private static TreeMap<String, Map<String, Object>> idFieldView(List<Artifact> artifacts) {
        TreeMap<String, Map<String, Object>> view = new TreeMap<>();
        for (Artifact a : artifacts) {
            view.put(a.id(), new TreeMap<>(a.fields()));
        }
        return view;
    }

    // ---------------------------------------------------------------------------------------------
    // Capability-retention guard for ALL 12 declared plugins (the cheap, exhaustive C1 matrix).
    // ---------------------------------------------------------------------------------------------

    @Test
    void everyDeclaredPluginRetainsItsPreExistingTokenAndDeclaresPerFileSafe() {
        for (Map.Entry<String, String> e : PRE_EXISTING_TOKEN.entrySet()) {
            RetrievalPlugin p = plugin(e.getKey());
            assertThat(p.descriptor().capabilities())
                    .as("%s declares PER_FILE_SAFE", e.getKey())
                    .contains(IncrementalCapabilities.PER_FILE_SAFE);
            if (!e.getValue().isEmpty()) {
                assertThat(p.descriptor().capabilities())
                        .as("%s retains its pre-existing token %s", e.getKey(), e.getValue())
                        .contains(e.getValue());
            }
        }
        // The NOT-declared set must NOT carry PER_FILE_SAFE (FR-006/FR-012).
        for (String id : List.of("maven", "spring-data-jpa", "spring-beans", "liquibase", "javadoc")) {
            assertThat(plugin(id).descriptor().capabilities())
                    .as("%s must NOT be declared per-file-safe", id)
                    .doesNotContain(IncrementalCapabilities.PER_FILE_SAFE);
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Per-extractor selector-honoring guards (one fixture per declared plugin).
    // ---------------------------------------------------------------------------------------------

    @Test
    void javaSourcePerFileSafe(@TempDir Path proj) throws IOException {
        write(proj, "pom.xml", basicPom());
        write(proj, "src/main/java/com/example/Inc.java", "package com.example;\npublic class Inc { int a() { return 1; } }\n");
        write(proj, "src/main/java/com/example/Exc.java", "package com.example;\npublic class Exc { int b() { return 2; } }\n");
        assertPerFileSafe(plugin("java-source"), proj, "src/main/java/com/example/Inc.java",
                Set.of("src/main/java/com/example/Inc.java", "src/main/java/com/example/Exc.java"),
                "src/main/java/com/example/Exc.java");
    }

    @Test
    void jpaHibernatePerFileSafe(@TempDir Path proj) throws IOException {
        write(proj, "pom.xml", basicPom());
        write(proj, "src/main/java/com/example/Inc.java", entity("Inc", "inc_tbl"));
        write(proj, "src/main/java/com/example/Exc.java", entity("Exc", "exc_tbl"));
        assertPerFileSafe(plugin("jpa-hibernate"), proj, "src/main/java/com/example/Inc.java",
                Set.of("src/main/java/com/example/Inc.java", "src/main/java/com/example/Exc.java"),
                "src/main/java/com/example/Exc.java");
    }

    @Test
    void mybatisDeclaresProjectInputs() {
        assertThat(plugin("mybatis").descriptor().capabilities())
                .contains("mybatis.mapper-model", IncrementalCapabilities.PROJECT_INPUTS)
                .doesNotContain(IncrementalCapabilities.PER_FILE_SAFE, IncrementalCapabilities.BOUNDED_RELINK_SAFE);
    }

    @Test
    void propertiesPerFileSafe(@TempDir Path proj) throws IOException {
        write(proj, "pom.xml", basicPom());
        write(proj, "src/main/resources/inc.properties", "inc.key=1\n");
        write(proj, "src/main/resources/exc.properties", "exc.key=2\n");
        assertPerFileSafe(plugin("properties"), proj, "src/main/resources/inc.properties",
                Set.of("src/main/resources/inc.properties", "src/main/resources/exc.properties"),
                "src/main/resources/exc.properties");
    }

    @Test
    void schedulingPerFileSafe(@TempDir Path proj) throws IOException {
        write(proj, "pom.xml", basicPom());
        write(proj, "src/main/java/com/example/IncJob.java", scheduled("IncJob"));
        write(proj, "src/main/java/com/example/ExcJob.java", scheduled("ExcJob"));
        assertPerFileSafe(plugin("scheduling"), proj, "src/main/java/com/example/IncJob.java",
                Set.of("src/main/java/com/example/IncJob.java", "src/main/java/com/example/ExcJob.java"),
                "src/main/java/com/example/ExcJob.java");
    }

    @Test
    void testsJunitPerFileSafe(@TempDir Path proj) throws IOException {
        write(proj, "pom.xml", basicPom());
        write(proj, "src/test/java/com/example/IncTest.java", junit("IncTest"));
        write(proj, "src/test/java/com/example/ExcTest.java", junit("ExcTest"));
        assertPerFileSafe(plugin("tests-junit"), proj, "src/test/java/com/example/IncTest.java",
                Set.of("src/test/java/com/example/IncTest.java", "src/test/java/com/example/ExcTest.java"),
                "src/test/java/com/example/ExcTest.java");
    }

    @Test
    void webXmlPerFileSafe(@TempDir Path proj) throws IOException {
        write(proj, "pom.xml", basicPom());
        write(proj, "inc/web.xml", webxml("Inc"));
        write(proj, "exc/web.xml", webxml("Exc"));
        assertPerFileSafe(plugin("web-xml"), proj, "inc/web.xml",
                Set.of("inc/web.xml", "exc/web.xml"), "exc/web.xml");
    }

    @Test
    void sqlSchemaPerFileSafe(@TempDir Path proj) throws IOException {
        write(proj, "pom.xml", basicPom());
        write(proj, "db/inc.sql", "CREATE TABLE inc_tbl ( id BIGINT PRIMARY KEY );\n");
        write(proj, "db/exc.sql", "CREATE TABLE exc_tbl ( id BIGINT PRIMARY KEY );\n");
        assertPerFileSafe(plugin("sql-schema"), proj, "db/inc.sql",
                Set.of("db/inc.sql", "db/exc.sql"), "db/exc.sql");
    }

    @Test
    void strutsXmlPerFileSafe(@TempDir Path proj) throws IOException {
        write(proj, "pom.xml", basicPom());
        write(proj, "src/main/resources/struts-inc.xml", struts("incAction"));
        write(proj, "src/main/resources/struts-exc.xml", struts("excAction"));
        assertPerFileSafe(plugin("struts-xml"), proj, "src/main/resources/struts-inc.xml",
                Set.of("src/main/resources/struts-inc.xml", "src/main/resources/struts-exc.xml"),
                "src/main/resources/struts-exc.xml");
    }

    @Test
    void markdownPerFileSafe(@TempDir Path proj) throws IOException {
        write(proj, "pom.xml", basicPom());
        write(proj, "docs/inc.md", "# Inc\n\nIncluded body.\n");
        write(proj, "docs/exc.md", "# Exc\n\nExcluded body.\n");
        assertPerFileSafe(plugin("markdown"), proj, "docs/inc.md",
                Set.of("docs/inc.md", "docs/exc.md"), "docs/exc.md");
    }

    @Test
    void javascriptPerFileSafe(@TempDir Path proj) throws IOException {
        write(proj, "pom.xml", basicPom());
        write(proj, "src/main/webapp/inc.js", "function inc() { return 1; }\n");
        write(proj, "src/main/webapp/exc.js", "function exc() { return 2; }\n");
        assertPerFileSafe(plugin("javascript"), proj, "src/main/webapp/inc.js",
                Set.of("src/main/webapp/inc.js", "src/main/webapp/exc.js"), "src/main/webapp/exc.js");
    }

    @Test
    void freemarkerPerFileSafe(@TempDir Path proj) throws IOException {
        write(proj, "pom.xml", basicPom());
        write(proj, "src/main/resources/templates/inc.ftl", "<#assign a = 1>\n<p>${a}</p>\n");
        write(proj, "src/main/resources/templates/exc.ftl", "<#assign b = 2>\n<p>${b}</p>\n");
        assertPerFileSafe(plugin("freemarker"), proj, "src/main/resources/templates/inc.ftl",
                Set.of("src/main/resources/templates/inc.ftl", "src/main/resources/templates/exc.ftl"),
                "src/main/resources/templates/exc.ftl");
    }

    @Test
    void springSecurityPerFileSafe(@TempDir Path proj) throws IOException {
        write(proj, "pom.xml", basicPom());
        write(proj, "src/main/resources/applicationContext-security-inc.xml", security("/inc/**"));
        write(proj, "src/main/resources/applicationContext-security-exc.xml", security("/exc/**"));
        assertPerFileSafe(plugin("spring-security"), proj,
                "src/main/resources/applicationContext-security-inc.xml",
                Set.of("src/main/resources/applicationContext-security-inc.xml",
                        "src/main/resources/applicationContext-security-exc.xml"),
                "src/main/resources/applicationContext-security-exc.xml");
    }

    // ---- fixture content helpers ----

    private static String basicPom() {
        return """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>com.example</groupId>
                  <artifactId>guard</artifactId>
                  <version>1.0.0</version>
                </project>
                """;
    }

    private static String entity(String cls, String table) {
        return "package com.example;\n"
                + "import javax.persistence.Entity;\nimport javax.persistence.Table;\nimport javax.persistence.Id;\n"
                + "@Entity\n@Table(name = \"" + table + "\")\npublic class " + cls + " {\n  @Id private Long id;\n}\n";
    }



    private static String scheduled(String cls) {
        return "package com.example;\n"
                + "import org.springframework.scheduling.annotation.Scheduled;\n"
                + "public class " + cls + " {\n  @Scheduled(fixedRate = 1000)\n  public void run() { }\n}\n";
    }

    private static String junit(String cls) {
        return "package com.example;\nimport org.junit.jupiter.api.Test;\n"
                + "class " + cls + " {\n  @Test void t() { }\n}\n";
    }

    private static String webxml(String name) {
        return "<web-app>\n  <servlet>\n    <servlet-name>" + name + "</servlet-name>\n"
                + "    <servlet-class>com.example." + name + "Servlet</servlet-class>\n  </servlet>\n"
                + "  <servlet-mapping>\n    <servlet-name>" + name + "</servlet-name>\n"
                + "    <url-pattern>/" + name + "</url-pattern>\n  </servlet-mapping>\n</web-app>\n";
    }

    private static String struts(String action) {
        return "<!DOCTYPE struts PUBLIC \"-//Apache Software Foundation//DTD Struts Configuration 2.5//EN\" \"http://struts.apache.org/dtds/struts-2.5.dtd\">\n"
                + "<struts>\n  <package name=\"p-" + action + "\" namespace=\"/" + action + "\" extends=\"struts-default\">\n"
                + "    <action name=\"" + action + "\" class=\"com.example." + action + "\">\n      <result>/x.jsp</result>\n"
                + "    </action>\n  </package>\n</struts>\n";
    }

    private static String security(String pattern) {
        return "<beans:beans xmlns=\"http://www.springframework.org/schema/security\" "
                + "xmlns:beans=\"http://www.springframework.org/schema/beans\">\n"
                + "  <http>\n    <intercept-url pattern=\"" + pattern + "\" access=\"ROLE_ADMIN\"/>\n  </http>\n</beans:beans>\n";
    }
}
