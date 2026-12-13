package io.effective.retrieval.plugin.struts;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.EvidencePrecision;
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

class StrutsActionExtractorTest {

    @TempDir
    Path projectRoot;

    private final StrutsActionExtractor extractor = new StrutsActionExtractor();

    @Test
    void simpleActionEmitsOneArtifact() throws IOException {
        writeStrutsConfig("src/main/webapp/WEB-INF/struts-config.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <struts-config>
                    <action-mappings>
                        <action path="/customers" type="com.example.CustomerAction"/>
                    </action-mappings>
                </struts-config>
                """);
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, null, sink::add);

        assertThat(artifacts).hasSize(1);
        Artifact a = artifacts.get(0);
        assertThat(a.kind()).isEqualTo("struts.action");
        assertThat(a.fields()).containsEntry("path", "/customers")
                .containsEntry("type", "com.example.CustomerAction");
        assertThat(a.fields()).containsKey("forwards");
        assertThat((List<?>) a.fields().get("forwards")).isEmpty();
        assertThat(sink).isEmpty();
    }

    @Test
    void multipleActionsAreEmittedInSourceOrder() throws IOException {
        writeStrutsConfig("src/main/webapp/WEB-INF/struts-config.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <struts-config>
                    <action-mappings>
                        <action path="/customers" type="com.example.CustomerAction"/>
                        <action path="/orders" type="com.example.OrderAction"/>
                        <action path="/admin" type="com.example.AdminAction"/>
                    </action-mappings>
                </struts-config>
                """);
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, null, sink::add);

        assertThat(artifacts).extracting(a -> a.fields().get("path"))
                .containsExactly("/customers", "/orders", "/admin");
        assertThat(sink).isEmpty();
    }

    @Test
    void optionalAttributesArePopulated() throws IOException {
        writeStrutsConfig("src/main/webapp/WEB-INF/struts-config.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <struts-config>
                    <action-mappings>
                        <action path="/edit" type="com.example.EditAction"
                                name="editForm" input="/forms/edit.jsp" scope="request"/>
                    </action-mappings>
                </struts-config>
                """);
        List<Diagnostic> sink = new ArrayList<>();

        Artifact a = extractor.extract(projectRoot, null, sink::add).get(0);

        assertThat(a.fields()).containsEntry("name", "editForm")
                .containsEntry("input", "/forms/edit.jsp")
                .containsEntry("scope", "request");
    }

    @Test
    void forwardsArePopulatedFromNestedElements() throws IOException {
        writeStrutsConfig("src/main/webapp/WEB-INF/struts-config.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <struts-config>
                    <action-mappings>
                        <action path="/save" type="com.example.SaveAction">
                            <forward name="success" path="/templates/done.ftl"/>
                            <forward name="failure" path="/templates/error.jsp"/>
                        </action>
                    </action-mappings>
                </struts-config>
                """);
        List<Diagnostic> sink = new ArrayList<>();

        Artifact a = extractor.extract(projectRoot, null, sink::add).get(0);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> forwards = (List<Map<String, Object>>) a.fields().get("forwards");
        assertThat(forwards).hasSize(2);
        assertThat(forwards.get(0)).containsEntry("name", "success")
                .containsEntry("path", "/templates/done.ftl");
        assertThat(forwards.get(1)).containsEntry("name", "failure")
                .containsEntry("path", "/templates/error.jsp");
    }

    @Test
    @SuppressWarnings("unchecked")
    void multiLineStruts1ActionCitesItsWholeStartTagAndKeepsTheTagEndId() throws IOException {
        // Feature 504: action '<' on 4, tag end on 6 -> evidence [4,6] EXACT_RANGE, id keeps 6
        // (FR-006). The multi-line forward's line field is its '<' line (7, tag end 9); the
        // one-line action on 11 and its forward on 12 are the byte-identical controls.
        writeStrutsConfig("src/main/webapp/WEB-INF/struts-config.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <struts-config>
                    <action-mappings>
                        <action
                            path="/save"
                            type="com.example.SaveAction">
                            <forward
                                name="success"
                                path="/templates/done.ftl"/>
                        </action>
                        <action path="/ping" type="com.example.PingAction">
                            <forward name="ok" path="/templates/ok.ftl"/>
                        </action>
                    </action-mappings>
                </struts-config>
                """);
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, null, sink::add);

        String path = "src/main/webapp/WEB-INF/struts-config.xml";
        assertThat(artifacts).extracting(Artifact::id)
                .containsExactly("struts.action:" + path + ":6", "struts.action:" + path + ":11");
        assertThat(artifacts.get(0).evidence()).singleElement().satisfies(e -> {
            assertThat(e.lineStart()).isEqualTo(4);
            assertThat(e.lineEnd()).isEqualTo(6);
            assertThat(e.precision()).isEqualTo(io.effective.retrieval.core.api.model.EvidencePrecision.EXACT_RANGE);
        });
        assertThat(artifacts.get(1).evidence()).singleElement().satisfies(e -> {
            assertThat(e.lineStart()).isEqualTo(11);
            assertThat(e.lineEnd()).isEqualTo(11);
            assertThat(e.precision()).isEqualTo(io.effective.retrieval.core.api.model.EvidencePrecision.EXACT_LINE);
        });
        assertThat((List<Map<String, Object>>) artifacts.get(0).fields().get("forwards"))
                .singleElement().satisfies(f -> assertThat(f).containsEntry("line", 7));
        assertThat((List<Map<String, Object>>) artifacts.get(1).fields().get("forwards"))
                .singleElement().satisfies(f -> assertThat(f).containsEntry("line", 12));
        assertThat(StrutsActionExtractor.legacyFrameworkRisk(artifacts.get(0)).evidence())
                .singleElement().satisfies(e -> {
                    assertThat(e.lineStart()).isEqualTo(4);
                    assertThat(e.lineEnd()).isEqualTo(4);
                });
        assertThat(sink).isEmpty();
    }

    @Test
    @SuppressWarnings("unchecked")
    void multiLineStruts2ActionCitesItsWholeStartTagAndResultsKeepTheirTextScan() throws IOException {
        // Feature 504: a one-line result keeps its line and text. A multi-line result's inline text
        // is read from the start tag's last line, exactly as before 504; that line holds no
        // "<result", so the text is unresolved and the result is dropped, as it was before.
        writeStrutsConfig("src/main/resources/struts.xml", """
                <struts>
                    <package name="acme" extends="struts-default">
                        <action
                            name="submitOrder"
                            class="com.acme.OrderAction">
                            <result name="success">/order.jsp</result>
                            <result
                                name="error">/error.jsp</result>
                        </action>
                    </package>
                </struts>
                """);
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, null, sink::add);

        assertThat(artifacts).hasSize(1);
        Artifact a = artifacts.get(0);
        assertThat(a.id()).isEqualTo("struts.action:src/main/resources/struts.xml:5");
        assertThat(a.evidence()).singleElement().satisfies(e -> {
            assertThat(e.lineStart()).isEqualTo(3);
            assertThat(e.lineEnd()).isEqualTo(5);
            assertThat(e.precision()).isEqualTo(EvidencePrecision.EXACT_RANGE);
        });
        assertThat(sink).isEmpty();
        // The corrected result `line` (PendingResult.line) has no witness here: a multi-line result
        // is dropped by the unchanged tag-end text scan, and a one-line result's line never moved.
        List<Map<String, Object>> forwards = (List<Map<String, Object>>) a.fields().get("forwards");
        assertThat(forwards).singleElement().satisfies(f ->
                assertThat(f).containsEntry("line", 6).containsEntry("path", "/order.jsp"));
    }

    @Test
    void actionOutsideActionMappingsEmitsMisplacedDiagnostic() throws IOException {
        writeStrutsConfig("src/main/webapp/WEB-INF/struts-config.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <struts-config>
                    <global-exceptions>
                        <action path="/x" type="com.example.X"/>
                    </global-exceptions>
                </struts-config>
                """);
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, null, sink::add);

        assertThat(artifacts).isEmpty();
        assertThat(sink).hasSize(1);
        Diagnostic d = sink.get(0);
        assertThat(d.code()).isEqualTo("struts-xml.misplaced_action");
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.INFO);
        assertThat(d.producer()).isEqualTo("struts-xml");
        assertThat(d.sourceLocation()).isEqualTo("src/main/webapp/WEB-INF/struts-config.xml");
        assertThat(d.recommendedAction()).contains("<action-mappings>");
    }

    @Test
    void actionWithoutPathOrTypeIsSilentlySkipped() throws IOException {
        writeStrutsConfig("src/main/webapp/WEB-INF/struts-config.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <struts-config>
                    <action-mappings>
                        <action/>
                        <action path="/no-type"/>
                        <action type="com.example.NoPath"/>
                        <action path="/ok" type="com.example.OkAction"/>
                    </action-mappings>
                </struts-config>
                """);
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, null, sink::add);

        assertThat(artifacts).hasSize(1);
        assertThat(artifacts.get(0).fields()).containsEntry("path", "/ok");
        assertThat(sink).isEmpty();
    }

    @Test
    void operatorConfiguredRootsAreUsed() throws IOException {
        writeStrutsConfig("web/config/struts-config.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <struts-config>
                    <action-mappings>
                        <action path="/custom" type="com.example.Custom"/>
                    </action-mappings>
                </struts-config>
                """);
        ProjectProfile profile = profile(
                Map.of("struts-xml", Map.of("roots", List.of("web/config"))));
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, profile, sink::add);

        assertThat(artifacts).hasSize(1);
        assertThat(sink).isEmpty();
    }

    @Test
    void sourceRootsAreUsedWhenNoPluginRootsConfigured() throws IOException {
        writeStrutsConfig("custom/web/WEB-INF/struts-config.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <struts-config>
                    <action-mappings>
                        <action path="/source" type="com.example.SourceAction"/>
                    </action-mappings>
                </struts-config>
                """);
        writeStrutsConfig("src/main/resources/struts-config.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <struts-config>
                    <action-mappings>
                        <action path="/default" type="com.example.DefaultAction"/>
                    </action-mappings>
                </struts-config>
                """);
        ProjectProfile profile = profile(Map.of(),
                Map.of(ProjectProfileRootKinds.WEB_RESOURCE.name(), List.of("custom/web")));
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, profile, sink::add);

        assertThat(artifacts).extracting(a -> a.fields().get("path"))
                .containsExactly("/source");
        assertThat(artifacts.getFirst().sourceLocation())
                .isEqualTo("custom/web/WEB-INF/struts-config.xml");
        assertThat(artifacts.getFirst().evidence().getFirst().sourcePath())
                .isEqualTo("custom/web/WEB-INF/struts-config.xml");
        // The displaced default roots are reported, not silently skipped.
        assertThat(sink).singleElement().satisfies(diagnostic -> {
            assertThat(diagnostic.code()).isEqualTo("struts-xml.defaults_displaced");
            assertThat(diagnostic.severity()).isEqualTo(DiagnosticSeverity.INFO);
        });
    }

    @Test
    void resourceMainSourceRootsAloneScopeStrutsDiscovery() throws IOException {
        // struts consults WEB_RESOURCE + RESOURCE_MAIN; configuring only resource roots must scope
        // discovery there (and report the displaced web defaults).
        writeStrutsConfig("custom/resources/struts-config.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <struts-config>
                    <action-mappings>
                        <action path="/resourceScoped" type="com.example.ResourceScopedAction"/>
                    </action-mappings>
                </struts-config>
                """);
        writeStrutsConfig("src/main/webapp/WEB-INF/struts-config.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <struts-config>
                    <action-mappings>
                        <action path="/webDefault" type="com.example.WebDefaultAction"/>
                    </action-mappings>
                </struts-config>
                """);
        ProjectProfile profile = profile(Map.of(),
                Map.of(ProjectProfileRootKinds.RESOURCE_MAIN.name(), List.of("custom/resources")));
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, profile, sink::add);

        assertThat(artifacts).extracting(a -> a.fields().get("path"))
                .containsExactly("/resourceScoped");
        assertThat(sink).extracting(Diagnostic::code)
                .containsExactly("struts-xml.defaults_displaced");
    }

    @Test
    void operatorRootsAllMissingEmitsNoRootsMatchDiagnostic() {
        ProjectProfile profile = profile(
                Map.of("struts-xml", Map.of("roots", List.of("missing"))));
        List<Diagnostic> sink = new ArrayList<>();

        extractor.extract(projectRoot, profile, sink::add);

        assertThat(sink).hasSize(1);
        assertThat(sink.get(0).code()).isEqualTo("struts-xml.no_roots_match");
    }

    @Test
    void filesNotMatchingGlobAreSkipped() throws IOException {
        writeStrutsConfig("src/main/webapp/WEB-INF/other.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <struts-config>
                    <action-mappings>
                        <action path="/x" type="com.example.X"/>
                    </action-mappings>
                </struts-config>
                """);
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, null, sink::add);

        assertThat(artifacts).isEmpty();
        assertThat(sink).isEmpty();
    }

    @Test
    void filenamePatternMatchesBareStrutsXmlAndAnyStrutsDashSuffix() throws IOException {
        // Real-world projects (e.g., large enterprise corpus) name their files struts-setup.xml,
        // struts-sign.xml, etc. — NOT the "struts-config" prefix the original
        // pattern required. Verify the broadened pattern covers all common
        // shapes: struts.xml, struts-config.xml, struts-<module>.xml,
        // struts-config-<env>.xml. Case-insensitive matching also covered.
        writeStrutsConfig("src/main/webapp/WEB-INF/struts.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <struts-config>
                    <action-mappings>
                        <action path="/bare" type="com.example.Bare"/>
                    </action-mappings>
                </struts-config>
                """);
        writeStrutsConfig("src/main/webapp/WEB-INF/struts-setup.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <struts-config>
                    <action-mappings>
                        <action path="/setup" type="com.example.Setup"/>
                    </action-mappings>
                </struts-config>
                """);
        writeStrutsConfig("src/main/webapp/WEB-INF/Struts-Sign.XML", """
                <?xml version="1.0" encoding="UTF-8"?>
                <struts-config>
                    <action-mappings>
                        <action path="/sign" type="com.example.Sign"/>
                    </action-mappings>
                </struts-config>
                """);
        writeStrutsConfig("src/main/webapp/WEB-INF/notstruts.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <root><action path="/x" type="com.example.X"/></root>
                """);
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, null, sink::add);

        assertThat(artifacts).extracting(a -> a.fields().get("path"))
                .containsExactlyInAnyOrder("/bare", "/setup", "/sign");
        // notstruts.xml is NOT matched.
        assertThat(artifacts).extracting(a -> a.fields().get("path"))
                .doesNotContain("/x");
    }

    @Test
    void multipleStrutsConfigFilesAllScanned() throws IOException {
        writeStrutsConfig("src/main/webapp/WEB-INF/struts-config.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <struts-config>
                    <action-mappings>
                        <action path="/a" type="com.example.A"/>
                    </action-mappings>
                </struts-config>
                """);
        writeStrutsConfig("src/main/webapp/WEB-INF/struts-config-admin.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <struts-config>
                    <action-mappings>
                        <action path="/admin" type="com.example.Admin"/>
                    </action-mappings>
                </struts-config>
                """);
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, null, sink::add);

        assertThat(artifacts).hasSize(2);
        assertThat(artifacts).extracting(a -> a.fields().get("path"))
                .containsExactlyInAnyOrder("/a", "/admin");
    }

    @Test
    void artifactIdContainsPathAndLine() throws IOException {
        writeStrutsConfig("src/main/webapp/WEB-INF/struts-config.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <struts-config>
                    <action-mappings>
                        <action path="/x" type="com.example.X"/>
                    </action-mappings>
                </struts-config>
                """);
        List<Diagnostic> sink = new ArrayList<>();

        Artifact a = extractor.extract(projectRoot, null, sink::add).get(0);

        assertThat(a.id()).startsWith("struts.action:src/main/webapp/WEB-INF/struts-config.xml:");
        assertThat(a.id()).endsWith(":4"); // Line 4 of the fixture.
    }

    @Test
    void evidenceIsExactWithLineAndProducer() throws IOException {
        writeStrutsConfig("src/main/webapp/WEB-INF/struts-config.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <struts-config>
                    <action-mappings>
                        <action path="/x" type="com.example.X"/>
                    </action-mappings>
                </struts-config>
                """);
        List<Diagnostic> sink = new ArrayList<>();

        Artifact a = extractor.extract(projectRoot, null, sink::add).get(0);

        assertThat(a.evidence()).hasSize(1);
        assertThat(a.evidence().get(0).producer()).isEqualTo("struts-xml");
        assertThat(a.evidence().get(0).sourcePath())
                .isEqualTo("src/main/webapp/WEB-INF/struts-config.xml");
        assertThat(a.evidence().get(0).confidence().name()).isEqualTo("EXACT");
        assertThat(a.evidence().get(0).lineStart()).isEqualTo(4);
        assertThat(a.evidence().get(0).lineEnd()).isEqualTo(4);
    }

    @Test
    void malformedXmlEmitsParseFailureDiagnostic() throws IOException {
        Path file = projectRoot.resolve("src/main/webapp/WEB-INF/struts-config.xml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "<struts-config><action-mappings><action></action-mappings>");
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, null, sink::add);

        assertThat(artifacts).isEmpty();
        assertThat(sink).hasSize(1);
        assertThat(sink.get(0).code()).isEqualTo("struts-xml.parse_failure");
        assertThat(sink.get(0).severity()).isEqualTo(DiagnosticSeverity.WARN);
    }

    @Test
    void emptyStrutsConfigEmitsZeroArtifactsAndZeroDiagnostics() throws IOException {
        writeStrutsConfig("src/main/webapp/WEB-INF/struts-config.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <struts-config/>
                """);
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, null, sink::add);

        assertThat(artifacts).isEmpty();
        assertThat(sink).isEmpty();
    }

    @Test
    void forwardWithoutPathIsSilentlySkipped() throws IOException {
        writeStrutsConfig("src/main/webapp/WEB-INF/struts-config.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <struts-config>
                    <action-mappings>
                        <action path="/x" type="com.example.X">
                            <forward name="empty"/>
                            <forward name="ok" path="/done"/>
                        </action>
                    </action-mappings>
                </struts-config>
                """);
        List<Diagnostic> sink = new ArrayList<>();

        Artifact a = extractor.extract(projectRoot, null, sink::add).get(0);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> forwards = (List<Map<String, Object>>) a.fields().get("forwards");

        assertThat(forwards).hasSize(1);
        assertThat(forwards.get(0)).containsEntry("path", "/done");
    }

    // ============================================================
    // Struts 2.x parser tests (Task 1b — feature 044b)
    // ============================================================

    @Test
    void struts2SimpleActionEmitsOneArtifact() throws IOException {
        writeStrutsConfig("src/main/resources/struts.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <struts>
                    <package name="default" extends="struts-default">
                        <action name="workspace" class="workspaceAction"/>
                    </package>
                </struts>
                """);
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, null, sink::add);

        assertThat(artifacts).hasSize(1);
        Artifact a = artifacts.get(0);
        assertThat(a.kind()).isEqualTo("struts.action");
        // Struts 2.x `name` populates the existing `path` slot (schema compatibility).
        assertThat(a.fields()).containsEntry("path", "workspace")
                .containsEntry("type", "workspaceAction");
        // `name` is ALSO populated for downstream readability.
        assertThat(a.fields()).containsEntry("name", "workspace");
        assertThat(a.fields()).containsKey("forwards");
        assertThat((List<?>) a.fields().get("forwards")).isEmpty();
        assertThat(sink).isEmpty();
    }

    @Test
    void struts2ActionMethodAttributePopulatesMethodField() throws IOException {
        writeStrutsConfig("src/main/resources/struts.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <struts>
                    <package name="login">
                        <action name="authenticate" class="loginAction" method="login"/>
                    </package>
                </struts>
                """);
        List<Diagnostic> sink = new ArrayList<>();

        Artifact a = extractor.extract(projectRoot, null, sink::add).get(0);

        assertThat(a.fields()).containsEntry("method", "login");
        assertThat(sink).isEmpty();
    }

    @Test
    void struts2ActionWithoutNameOrClassEmitsRequiredAttrDiagnostic() throws IOException {
        writeStrutsConfig("src/main/resources/struts.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <struts>
                    <package name="default">
                        <action/>
                        <action name="no-class"/>
                        <action class="com.example.NoNameClass"/>
                        <action name="ok" class="com.example.OkAction"/>
                    </package>
                </struts>
                """);
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, null, sink::add);

        assertThat(artifacts).extracting(a -> a.fields().get("path"))
                .containsExactly("ok");
        // 3 misconfigured actions → 3 diagnostics.
        assertThat(sink).hasSize(3);
        assertThat(sink).extracting(Diagnostic::code)
                .containsOnly("struts-xml.struts2_action_missing_required_attrs");
        assertThat(sink.get(0).severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(sink.get(0).producer()).isEqualTo("struts-xml");
    }

    @Test
    void struts2ResultElementsPopulateForwards() throws IOException {
        writeStrutsConfig("src/main/resources/struts.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <struts>
                    <package name="default">
                        <action name="save" class="com.example.SaveAction">
                            <result name="success" type="dispatcher">/WEB-INF/jsp/done.jsp</result>
                            <result name="failure" type="freemarker">/WEB-INF/ftl/error.ftl</result>
                            <result name="redirect" type="redirect">/login</result>
                        </action>
                    </package>
                </struts>
                """);
        List<Diagnostic> sink = new ArrayList<>();

        Artifact a = extractor.extract(projectRoot, null, sink::add).get(0);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> forwards = (List<Map<String, Object>>) a.fields().get("forwards");
        assertThat(forwards).hasSize(3);
        assertThat(forwards.get(0)).containsEntry("name", "success")
                .containsEntry("type", "dispatcher")
                .containsEntry("path", "/WEB-INF/jsp/done.jsp");
        assertThat(forwards.get(1)).containsEntry("name", "failure")
                .containsEntry("type", "freemarker")
                .containsEntry("path", "/WEB-INF/ftl/error.ftl");
        assertThat(forwards.get(2)).containsEntry("name", "redirect")
                .containsEntry("type", "redirect")
                .containsEntry("path", "/login");
        assertThat(sink).isEmpty();
    }

    @Test
    void struts2ParameterizedResultIsSkippedFromForwards() throws IOException {
        // Results with <param> children have no direct text path; skip them
        // (the path lives in a nested <param name="location"> we do not parse
        // in Task 1b scope). Simple text results in the same action still flow through.
        writeStrutsConfig("src/main/resources/struts.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <struts>
                    <package name="default">
                        <action name="download" class="com.example.DownloadAction">
                            <result name="success" type="stream">
                                <param name="contentType">application/pdf</param>
                                <param name="inputName">stream</param>
                            </result>
                            <result name="error" type="dispatcher">/WEB-INF/jsp/error.jsp</result>
                        </action>
                    </package>
                </struts>
                """);
        List<Diagnostic> sink = new ArrayList<>();

        Artifact a = extractor.extract(projectRoot, null, sink::add).get(0);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> forwards = (List<Map<String, Object>>) a.fields().get("forwards");
        // Only the simple-text result is added; the parameterized one is skipped.
        assertThat(forwards).hasSize(1);
        assertThat(forwards.get(0)).containsEntry("name", "error")
                .containsEntry("path", "/WEB-INF/jsp/error.jsp");
    }

    @Test
    void struts2EvidenceIsExactWithLineAndProducer() throws IOException {
        writeStrutsConfig("src/main/resources/struts.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <struts>
                    <package name="default">
                        <action name="x" class="com.example.X"/>
                    </package>
                </struts>
                """);
        List<Diagnostic> sink = new ArrayList<>();

        Artifact a = extractor.extract(projectRoot, null, sink::add).get(0);

        assertThat(a.evidence()).hasSize(1);
        assertThat(a.evidence().get(0).producer()).isEqualTo("struts-xml");
        assertThat(a.evidence().get(0).sourcePath()).isEqualTo("src/main/resources/struts.xml");
        assertThat(a.evidence().get(0).confidence().name()).isEqualTo("EXACT");
        assertThat(a.evidence().get(0).lineStart()).isEqualTo(4);
        assertThat(a.evidence().get(0).lineEnd()).isEqualTo(4);
    }

    @Test
    void struts2ActionOutsidePackageEmitsUnsupportedFormatDiagnostic() throws IOException {
        // Action directly under <struts> (no <package> wrapper) is invalid Struts 2.x.
        writeStrutsConfig("src/main/resources/struts.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <struts>
                    <action name="bad" class="com.example.Bad"/>
                </struts>
                """);
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, null, sink::add);

        assertThat(artifacts).isEmpty();
        assertThat(sink).hasSize(1);
        assertThat(sink.get(0).code()).isEqualTo("struts-xml.unsupported_format");
        assertThat(sink.get(0).severity()).isEqualTo(DiagnosticSeverity.INFO);
    }

    @Test
    void struts1xAndStruts2xInSameProjectBothParsed() throws IOException {
        writeStrutsConfig("src/main/resources/struts-config.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <struts-config>
                    <action-mappings>
                        <action path="/legacy" type="com.example.LegacyAction"/>
                    </action-mappings>
                </struts-config>
                """);
        writeStrutsConfig("src/main/resources/struts.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <struts>
                    <package name="modern">
                        <action name="newAction" class="com.example.NewAction"/>
                    </package>
                </struts>
                """);
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, null, sink::add);

        // Both formats parsed; 2 actions total.
        assertThat(artifacts).extracting(a -> a.fields().get("path"))
                .containsExactlyInAnyOrder("/legacy", "newAction");
        assertThat(sink).isEmpty();
    }

    private void writeStrutsConfig(String relativePath, String xml) throws IOException {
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
