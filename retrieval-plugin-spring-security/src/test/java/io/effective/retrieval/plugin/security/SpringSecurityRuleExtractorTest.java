package io.effective.retrieval.plugin.security;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.ProjectProfileRootKinds;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SpringSecurityRuleExtractorTest {

    @TempDir
    Path projectRoot;

    private final SpringSecurityRuleExtractor extractor = new SpringSecurityRuleExtractor();

    @Test
    void simpleInterceptUrlEmitsOneRuleArtifact() throws IOException {
        writeSecurityXml("src/main/resources/applicationContext-security.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <beans:beans xmlns:beans="http://www.springframework.org/schema/beans"
                        xmlns="http://www.springframework.org/schema/security">
                    <http>
                        <intercept-url pattern="/admin/**" access="hasRole('ADMIN')"/>
                    </http>
                </beans:beans>
                """);
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, null, sink::add);

        assertThat(artifacts).hasSize(1);
        Artifact a = artifacts.get(0);
        assertThat(a.kind()).isEqualTo("security.rule");
        assertThat(a.fields()).containsEntry("pattern", "/admin/**")
                .containsEntry("access", "hasRole('ADMIN')");
        assertThat(a.fields()).doesNotContainKey("method");
        assertThat(a.fields()).doesNotContainKey("requiresChannel");
        assertThat(sink).isEmpty();
    }

    @Test
    void multiLineInterceptUrlCitesItsWholeStartTagAndKeepsTheTagEndId() throws IOException {
        // Feature 504: the rule's evidence runs from the opening '<' (line 5) to the start tag's
        // last line (7). The id keeps line 7, its pre-504 value (FR-006); the one-line rule on 8 is
        // the byte-identical control.
        writeSecurityXml("src/main/resources/applicationContext-security.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <beans:beans xmlns:beans="http://www.springframework.org/schema/beans"
                        xmlns="http://www.springframework.org/schema/security">
                    <http>
                        <intercept-url
                            pattern="/admin/**"
                            access="hasRole('ADMIN')"/>
                        <intercept-url pattern="/public/**" access="permitAll"/>
                    </http>
                </beans:beans>
                """);
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, null, sink::add);

        String path = "src/main/resources/applicationContext-security.xml";
        assertThat(artifacts).extracting(Artifact::id).containsExactly(
                "security.rule:" + path + ":0:7", "security.rule:" + path + ":0:8");
        assertThat(artifacts.get(0).evidence()).singleElement().satisfies(e -> {
            assertThat(e.lineStart()).isEqualTo(5);
            assertThat(e.lineEnd()).isEqualTo(7);
            assertThat(e.precision()).isEqualTo(io.effective.retrieval.core.api.model.EvidencePrecision.EXACT_RANGE);
        });
        assertThat(artifacts.get(1).evidence()).singleElement().satisfies(e -> {
            assertThat(e.lineStart()).isEqualTo(8);
            assertThat(e.lineEnd()).isEqualTo(8);
            assertThat(e.precision()).isEqualTo(io.effective.retrieval.core.api.model.EvidencePrecision.EXACT_LINE);
        });
        // Derived single line: the migration risk cites the corrected start.
        assertThat(SpringSecurityRuleExtractor.securityRuleRisk(artifacts.get(0)).evidence())
                .singleElement().satisfies(e -> {
                    assertThat(e.lineStart()).isEqualTo(5);
                    assertThat(e.lineEnd()).isEqualTo(5);
                });
        assertThat(sink).isEmpty();
    }

    @Test
    void rulesCarryHttpBlockIndexAndSourceFileProfileDiscriminators() throws IOException {
        // Feature 077: two <http> blocks (e.g. two auth profiles) in one file → rules carry the
        // block index (0, 1) + the source file, so describe_artifact_structure distinguishes them.
        writeSecurityXml("src/main/resources/applicationContext-security.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <beans:beans xmlns:beans="http://www.springframework.org/schema/beans"
                        xmlns="http://www.springframework.org/schema/security">
                    <http>
                        <intercept-url pattern="/form/**" access="hasRole('FORM')"/>
                    </http>
                    <http>
                        <intercept-url pattern="/preauth/**" access="hasRole('PRE')"/>
                    </http>
                </beans:beans>
                """);
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, null, sink::add);

        assertThat(artifacts).hasSize(2);
        assertThat(artifacts).extracting(a -> a.fields().get("pattern"), a -> a.fields().get("httpBlockIndex"))
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("/form/**", 0),
                        org.assertj.core.groups.Tuple.tuple("/preauth/**", 1));
        assertThat(artifacts).allSatisfy(a -> assertThat(a.fields().get("sourceFile").toString())
                .endsWith("applicationContext-security.xml"));
    }

    @Test
    void multipleInterceptUrlsAreEmittedInSourceOrder() throws IOException {
        writeSecurityXml("src/main/resources/applicationContext-security.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <http xmlns="http://www.springframework.org/schema/security">
                    <intercept-url pattern="/admin/**" access="hasRole('ADMIN')"/>
                    <intercept-url pattern="/user/**" access="hasRole('USER')"/>
                    <intercept-url pattern="/**" access="permitAll()"/>
                </http>
                """);
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, null, sink::add);

        assertThat(artifacts).extracting(a -> a.fields().get("pattern"))
                .containsExactly("/admin/**", "/user/**", "/**");
        assertThat(sink).isEmpty();
    }

    @Test
    void interceptUrlWithMethodAttributePopulatesMethodField() throws IOException {
        writeSecurityXml("src/main/resources/applicationContext-security.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <http xmlns="http://www.springframework.org/schema/security">
                    <intercept-url pattern="/api/save" method="POST" access="hasRole('USER')"/>
                </http>
                """);
        List<Diagnostic> sink = new ArrayList<>();

        Artifact a = extractor.extract(projectRoot, null, sink::add).get(0);

        assertThat(a.fields()).containsEntry("method", "POST");
    }

    @Test
    void interceptUrlWithRequiresChannelAttributePopulatesRequiresChannelField() throws IOException {
        writeSecurityXml("src/main/resources/applicationContext-security.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <http xmlns="http://www.springframework.org/schema/security">
                    <intercept-url pattern="/secure/**" access="hasRole('USER')" requires-channel="https"/>
                </http>
                """);
        List<Diagnostic> sink = new ArrayList<>();

        Artifact a = extractor.extract(projectRoot, null, sink::add).get(0);

        assertThat(a.fields()).containsEntry("requiresChannel", "https");
    }

    @Test
    void interceptUrlNotInsideHttpEmitsMisplacedDiagnostic() throws IOException {
        writeSecurityXml("src/main/resources/applicationContext-security.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <beans xmlns="http://www.springframework.org/schema/beans">
                    <intercept-url pattern="/admin/**" access="hasRole('ADMIN')"/>
                </beans>
                """);
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, null, sink::add);

        assertThat(artifacts).isEmpty();
        assertThat(sink).hasSize(1);
        Diagnostic d = sink.get(0);
        assertThat(d.code()).isEqualTo("spring-security.misplaced_intercept_url");
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.INFO);
        assertThat(d.producer()).isEqualTo("spring-security");
        assertThat(d.sourceLocation()).isEqualTo("src/main/resources/applicationContext-security.xml");
        assertThat(d.generationId()).isEqualTo("artifacts-1");
        assertThat(d.recommendedAction()).contains("<security:http>");
        assertThat(d.affectedArtifactIds()).isEmpty();
        assertThat(d.evidence()).isEmpty();
    }

    @Test
    void multipleHttpBlocksProduceDisambiguatedArtifactIds() throws IOException {
        writeSecurityXml("src/main/resources/applicationContext-security.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <root xmlns="http://www.springframework.org/schema/security">
                    <http pattern="/api/**">
                        <intercept-url pattern="/api/admin/**" access="hasRole('ADMIN')"/>
                    </http>
                    <http pattern="/web/**">
                        <intercept-url pattern="/web/secure/**" access="hasRole('USER')"/>
                    </http>
                </root>
                """);
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, null, sink::add);

        assertThat(artifacts).hasSize(2);
        // First block index 0, second block index 1.
        assertThat(artifacts.get(0).id()).contains(":0:");
        assertThat(artifacts.get(1).id()).contains(":1:");
    }

    @Test
    void filesNotMatchingGlobAreSkipped() throws IOException {
        writeSecurityXml("src/main/resources/other.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <http xmlns="http://www.springframework.org/schema/security">
                    <intercept-url pattern="/x" access="hasRole('A')"/>
                </http>
                """);
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, null, sink::add);

        assertThat(artifacts).isEmpty();
        assertThat(sink).isEmpty();
    }

    @Test
    void glob_matchesMultipleApplicationContextSecurityFiles() throws IOException {
        writeSecurityXml("src/main/resources/applicationContext-security.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <http xmlns="http://www.springframework.org/schema/security">
                    <intercept-url pattern="/a" access="hasRole('A')"/>
                </http>
                """);
        writeSecurityXml("src/main/resources/applicationContext-security-dev.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <http xmlns="http://www.springframework.org/schema/security">
                    <intercept-url pattern="/b" access="hasRole('B')"/>
                </http>
                """);
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, null, sink::add);

        assertThat(artifacts).hasSize(2);
        assertThat(artifacts).extracting(a -> a.fields().get("pattern"))
                .containsExactlyInAnyOrder("/a", "/b");
    }

    @Test
    void emptySecurityXmlEmitsNoArtifactsAndNoDiagnostics() throws IOException {
        writeSecurityXml("src/main/resources/applicationContext-security.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <beans xmlns="http://www.springframework.org/schema/beans"/>
                """);
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, null, sink::add);

        assertThat(artifacts).isEmpty();
        assertThat(sink).isEmpty();
    }

    @Test
    void operatorConfiguredRootsAreUsed() throws IOException {
        writeSecurityXml("web/config/applicationContext-security.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <http xmlns="http://www.springframework.org/schema/security">
                    <intercept-url pattern="/custom" access="hasRole('CUSTOM')"/>
                </http>
                """);
        ProjectProfile profile = profile(
                Map.of("spring-security", Map.of("roots", List.of("web/config"))));
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, profile, sink::add);

        assertThat(artifacts).hasSize(1);
        assertThat(artifacts.get(0).sourceLocation())
                .isEqualTo("web/config/applicationContext-security.xml");
        assertThat(sink).isEmpty();
    }

    @Test
    void sourceRootsAreUsedWhenNoPluginRootsConfigured() throws IOException {
        writeSecurityXml("custom/resources/applicationContext-security.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <http xmlns="http://www.springframework.org/schema/security">
                    <intercept-url pattern="/source/**" access="hasRole('SOURCE')"/>
                </http>
                """);
        writeSecurityXml("src/main/resources/applicationContext-security.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <http xmlns="http://www.springframework.org/schema/security">
                    <intercept-url pattern="/default/**" access="hasRole('DEFAULT')"/>
                </http>
                """);
        ProjectProfile profile = profile(Map.of(),
                Map.of(ProjectProfileRootKinds.RESOURCE_MAIN.name(), List.of("custom/resources")));
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, profile, sink::add);

        assertThat(artifacts).extracting(a -> a.fields().get("pattern"))
                .containsExactly("/source/**");
        assertThat(artifacts.getFirst().sourceLocation())
                .isEqualTo("custom/resources/applicationContext-security.xml");
        assertThat(artifacts.getFirst().evidence().getFirst().sourcePath())
                .isEqualTo("custom/resources/applicationContext-security.xml");
        // The displaced default roots are reported, not silently skipped.
        assertThat(sink).singleElement().satisfies(diagnostic -> {
            assertThat(diagnostic.code()).isEqualTo("spring-security.defaults_displaced");
            assertThat(diagnostic.severity()).isEqualTo(DiagnosticSeverity.INFO);
        });
    }

    @Test
    void webResourceSourceRootsAloneScopeSecurityDiscovery() throws IOException {
        // spring-security consults RESOURCE_MAIN + WEB_RESOURCE; a web-resource-only profile must
        // still reach the shared path (kind-merged resolution, not RESOURCE_MAIN-only).
        writeSecurityXml("custom/web/WEB-INF/applicationContext-security.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <http xmlns="http://www.springframework.org/schema/security">
                    <intercept-url pattern="/web/**" access="hasRole('WEB')"/>
                </http>
                """);
        writeSecurityXml("src/main/resources/applicationContext-security.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <http xmlns="http://www.springframework.org/schema/security">
                    <intercept-url pattern="/default/**" access="hasRole('DEFAULT')"/>
                </http>
                """);
        ProjectProfile profile = profile(Map.of(),
                Map.of(ProjectProfileRootKinds.WEB_RESOURCE.name(), List.of("custom/web")));
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, profile, sink::add);

        assertThat(artifacts).extracting(a -> a.fields().get("pattern"))
                .containsExactly("/web/**");
        assertThat(sink).extracting(Diagnostic::code)
                .containsExactly("spring-security.defaults_displaced");
    }

    @Test
    void operatorRootsAllMissingEmitsNoRootsMatch() {
        ProjectProfile profile = profile(
                Map.of("spring-security", Map.of("roots", List.of("missing"))));
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, profile, sink::add);

        assertThat(artifacts).isEmpty();
        assertThat(sink).hasSize(1);
        assertThat(sink.get(0).code()).isEqualTo("spring-security.no_roots_match");
    }

    @Test
    void interceptUrlWithoutPatternOrAccessIsSkipped() throws IOException {
        writeSecurityXml("src/main/resources/applicationContext-security.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <http xmlns="http://www.springframework.org/schema/security">
                    <intercept-url/>
                    <intercept-url pattern="/no-access"/>
                    <intercept-url pattern="/ok" access="hasRole('A')"/>
                </http>
                """);
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, null, sink::add);

        assertThat(artifacts).hasSize(1);
        assertThat(artifacts.get(0).fields()).containsEntry("pattern", "/ok");
    }

    @Test
    void malformedXmlEmitsParseFailureDiagnostic() throws IOException {
        Path file = projectRoot.resolve("src/main/resources/applicationContext-security.xml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "<http><intercept-url></http>");
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, null, sink::add);

        assertThat(artifacts).isEmpty();
        assertThat(sink).hasSize(1);
        Diagnostic d = sink.get(0);
        assertThat(d.code()).isEqualTo("spring-security.parse_failure");
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(d.message()).contains("XML parse error");
    }

    @Test
    void artifactIdContainsPathBlockIndexAndLine() throws IOException {
        writeSecurityXml("src/main/resources/applicationContext-security.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <http xmlns="http://www.springframework.org/schema/security">
                    <intercept-url pattern="/a" access="hasRole('A')"/>
                </http>
                """);
        List<Diagnostic> sink = new ArrayList<>();

        Artifact a = extractor.extract(projectRoot, null, sink::add).get(0);

        assertThat(a.id()).startsWith("security.rule:src/main/resources/applicationContext-security.xml:0:");
    }

    @Test
    void evidenceIsExactWithLineAndProducer() throws IOException {
        writeSecurityXml("src/main/resources/applicationContext-security.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <http xmlns="http://www.springframework.org/schema/security">
                    <intercept-url pattern="/x" access="hasRole('A')"/>
                </http>
                """);
        List<Diagnostic> sink = new ArrayList<>();

        Artifact a = extractor.extract(projectRoot, null, sink::add).get(0);

        assertThat(a.evidence()).hasSize(1);
        assertThat(a.evidence().get(0).producer()).isEqualTo("spring-security");
        assertThat(a.evidence().get(0).sourcePath())
                .isEqualTo("src/main/resources/applicationContext-security.xml");
        assertThat(a.evidence().get(0).confidence().name()).isEqualTo("EXACT");
        assertThat(a.evidence().get(0).lineStart()).isEqualTo(3);
        assertThat(a.evidence().get(0).lineEnd()).isEqualTo(3);
    }

    @Test
    void rulesCarryDistinctSynthesizedProfileLabelsWhenHttpHasNoName() throws IOException {
        // 082R(c): two unnamed <http> blocks → deterministic synthesized labels distinguish the
        // profiles even without a name/pattern attribute (file#http[index]).
        writeSecurityXml("src/main/resources/applicationContext-security.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <beans:beans xmlns:beans="http://www.springframework.org/schema/beans"
                        xmlns="http://www.springframework.org/schema/security">
                    <http>
                        <intercept-url pattern="/form/**" access="hasRole('FORM')"/>
                    </http>
                    <http>
                        <intercept-url pattern="/preauth/**" access="hasRole('PRE')"/>
                    </http>
                </beans:beans>
                """);
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, null, sink::add);

        assertThat(artifacts).extracting(a -> a.fields().get("profileLabel")).containsExactly(
                "src/main/resources/applicationContext-security.xml#http[0]",
                "src/main/resources/applicationContext-security.xml#http[1]");
    }

    @Test
    void httpNameAttributeIsPreferredAsProfileLabelOverSynthesizedAndPattern() throws IOException {
        // 082R(c): a readable <http name="..."> wins over both the chain pattern and the synthesized
        // fallback, giving an agent the project's own profile name.
        writeSecurityXml("src/main/resources/applicationContext-security.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <root xmlns="http://www.springframework.org/schema/security">
                    <http name="adminChain" pattern="/admin/**">
                        <intercept-url pattern="/admin/users" access="hasRole('ADMIN')"/>
                    </http>
                </root>
                """);
        List<Diagnostic> sink = new ArrayList<>();

        Artifact a = extractor.extract(projectRoot, null, sink::add).get(0);

        assertThat(a.fields()).containsEntry("profileLabel", "adminChain");
    }

    @Test
    void httpChainPatternIsUsedAsProfileLabelWhenNoNameIsPresent() throws IOException {
        // 082R(c): absent a name attribute, the <http pattern="..."> chain pattern is a readable label.
        writeSecurityXml("src/main/resources/applicationContext-security.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <root xmlns="http://www.springframework.org/schema/security">
                    <http pattern="/api/**">
                        <intercept-url pattern="/api/admin/**" access="hasRole('ADMIN')"/>
                    </http>
                </root>
                """);
        List<Diagnostic> sink = new ArrayList<>();

        Artifact a = extractor.extract(projectRoot, null, sink::add).get(0);

        assertThat(a.fields()).containsEntry("profileLabel", "/api/**");
    }

    @Test
    void sharedPatternAcrossTwoProfilesYieldsTwoArtifactsEachWithItsOwnLabel() throws IOException {
        // 082R(c) SC-004: a URL pattern present in BOTH profiles emits two rule artifacts, each with
        // its own profileLabel — so an agent answers "both profiles?" without any new link/flag.
        writeSecurityXml("src/main/resources/applicationContext-security.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <root xmlns="http://www.springframework.org/schema/security">
                    <http name="formChain">
                        <intercept-url pattern="/setup/analytics/**" access="hasRole('A')"/>
                    </http>
                    <http name="apiChain">
                        <intercept-url pattern="/setup/analytics/**" access="hasRole('B')"/>
                    </http>
                </root>
                """);
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, null, sink::add);

        assertThat(artifacts).hasSize(2);
        assertThat(artifacts).allSatisfy(a ->
                assertThat(a.fields().get("pattern")).isEqualTo("/setup/analytics/**"));
        assertThat(artifacts).extracting(a -> a.fields().get("profileLabel"))
                .containsExactly("formChain", "apiChain");
    }

    @Test
    void profileLabelIsByteIdenticalAcrossReExtraction() throws IOException {
        // 082R(c) FR-008 / SC-005: determinism across re-index of unchanged input.
        writeSecurityXml("src/main/resources/applicationContext-security.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <beans:beans xmlns:beans="http://www.springframework.org/schema/beans"
                        xmlns="http://www.springframework.org/schema/security">
                    <http>
                        <intercept-url pattern="/a/**" access="hasRole('A')"/>
                    </http>
                    <http name="named">
                        <intercept-url pattern="/b/**" access="hasRole('B')"/>
                    </http>
                </beans:beans>
                """);

        List<String> first = extractor.extract(projectRoot, null, d -> {}).stream()
                .map(a -> String.valueOf(a.fields().get("profileLabel"))).toList();
        List<String> second = extractor.extract(projectRoot, null, d -> {}).stream()
                .map(a -> String.valueOf(a.fields().get("profileLabel"))).toList();

        assertThat(second).isEqualTo(first);
        assertThat(first).containsExactly(
                "src/main/resources/applicationContext-security.xml#http[0]", "named");
    }

    private void writeSecurityXml(String relativePath, String xml) throws IOException {
        Path p = projectRoot.resolve(relativePath);
        Files.createDirectories(p.getParent());
        Files.writeString(p, xml);
    }

    private ProjectProfile profile(Map<String, Object> pluginSettings) {
        return new ProjectProfile("test", projectRoot, List.of(), List.of(),
                pluginSettings, List.of(), Map.of(), null);
    }

    private ProjectProfile profile(Map<String, Object> pluginSettings, Map<String, List<String>> sourceRoots) {
        return new ProjectProfile("test", projectRoot, List.of(), List.of(),
                pluginSettings, List.of(), sourceRoots, null);
    }
}
