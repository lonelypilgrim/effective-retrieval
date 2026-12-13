package io.effective.retrieval.plugin.freemarker;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.ProjectProfileRootKinds;
import io.effective.retrieval.core.api.model.structure.StructureSection;
import io.effective.retrieval.core.api.plugin.StructureContext;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FreeMarkerTemplateExtractorTest {

    @TempDir
    Path projectRoot;

    private final FreeMarkerTemplateExtractor extractor = new FreeMarkerTemplateExtractor();

    @Test
    void defaultRootIsWalkedWhenNoProfile() throws IOException {
        writeTemplate("webapp/WEB-INF/templates/hello.ftl",
                "Hello ${name}!");
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, null, sink::add);

        assertThat(artifacts).hasSize(1);
        assertThat(artifacts.get(0).id()).isEqualTo("ftl.template:webapp/WEB-INF/templates/hello.ftl");
        assertThat(artifacts.get(0).kind()).isEqualTo("ftl.template");
        assertThat(artifacts.get(0).name()).isEqualTo("hello.ftl");
        assertThat(sink).isEmpty();
    }

    @Test
    void allSixFieldsKeysPopulatedFromCompleteTemplate() throws IOException {
        writeTemplate("webapp/WEB-INF/templates/renderInvoice.ftl", String.join("\n",
                "<#include \"common.ftl\">",                           // line 1
                "<#macro renderRow row>",                              // line 2
                "  <tr><td>${invoice.id}</td></tr>",                   // line 3
                "</#macro>",                                            // line 4
                "<form action=\"/save/invoice\" method=\"POST\">",     // line 5
                "  Hello ${customer.name}",                            // line 6
                "  <@security.authorize access=\"hasRole('ADMIN')\">", // line 7
                "    <script src=\"js/app.js\"></script>",             // line 8
                "  </@security.authorize>",                            // line 9
                "</form>"));                                            // line 10
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, null, sink::add);

        assertThat(artifacts).hasSize(1);
        Map<String, Object> fields = artifacts.get(0).fields();
        assertThat(fields).containsKeys("formActions", "includes", "macros", "modelVars",
                "securityExpressions", "scriptRefs");

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> formActions = (List<Map<String, Object>>) fields.get("formActions");
        assertThat(formActions).hasSize(1);
        assertThat(formActions.get(0)).containsEntry("action", "/save/invoice")
                .containsEntry("method", "POST")
                .containsEntry("line", 5);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> includes = (List<Map<String, Object>>) fields.get("includes");
        assertThat(includes).hasSize(1);
        assertThat(includes.get(0)).containsEntry("path", "common.ftl").containsEntry("line", 1);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> macros = (List<Map<String, Object>>) fields.get("macros");
        assertThat(macros).hasSize(1);
        assertThat(macros.get(0)).containsEntry("name", "renderRow").containsEntry("line", 2);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> modelVars = (List<Map<String, Object>>) fields.get("modelVars");
        // Alphabetically sorted, deduplicated case-insensitively.
        assertThat(modelVars).hasSize(2);
        assertThat(modelVars.get(0)).containsEntry("name", "customer.name").containsEntry("line", 6);
        assertThat(modelVars.get(1)).containsEntry("name", "invoice.id").containsEntry("line", 3);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> securityExpressions = (List<Map<String, Object>>) fields.get("securityExpressions");
        assertThat(securityExpressions).hasSize(1);
        assertThat(securityExpressions.get(0)).containsEntry("expression", "hasRole('ADMIN')")
                .containsEntry("line", 7);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> scriptRefs = (List<Map<String, Object>>) fields.get("scriptRefs");
        assertThat(scriptRefs).hasSize(1);
        assertThat(scriptRefs.get(0)).containsEntry("src", "js/app.js").containsEntry("line", 8);

        assertThat(sink).isEmpty();
    }

    @Test
    void modelVarsAreDeduplicatedCaseInsensitivelyAndKeepFirstOccurrence() throws IOException {
        writeTemplate("webapp/WEB-INF/templates/dup.ftl", String.join("\n",
                "${Invoice.Id}",     // line 1 - first capitalization
                "${invoice.id}",     // line 2 - duplicate case-insensitively
                "${OTHER}"));        // line 3
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, null, sink::add);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> modelVars = (List<Map<String, Object>>) artifacts.get(0).fields().get("modelVars");
        assertThat(modelVars).hasSize(2);
        // First-occurrence capitalization preserved.
        assertThat(modelVars.get(0)).containsEntry("name", "Invoice.Id").containsEntry("line", 1);
        assertThat(modelVars.get(1)).containsEntry("name", "OTHER").containsEntry("line", 3);
    }

    @Test
    void operatorConfiguredRootsAreUsed() throws IOException {
        writeTemplate("web/views/foo.ftl", "<#include \"a.ftl\">");
        ProjectProfile profile = profile(
                Map.of("freemarker", Map.of("roots", List.of("web/views"))));
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, profile, sink::add);

        assertThat(artifacts).hasSize(1);
        assertThat(artifacts.get(0).id()).isEqualTo("ftl.template:web/views/foo.ftl");
        assertThat(sink).isEmpty();
    }

    @Test
    void sourceRootsAreUsedWhenNoPluginRootsConfigured() throws IOException {
        writeTemplate("custom/templates/source.ftl", "${fromSourceRoot}");
        writeTemplate("webapp/WEB-INF/templates/default.ftl", "${fromDefaultRoot}");
        ProjectProfile profile = profile(Map.of(),
                Map.of(ProjectProfileRootKinds.FTL_SOURCE.name(), List.of("custom/templates")));
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, profile, sink::add);

        // 466: the displaced default root is outside the resolved roots, so the name-walk admits it.
        assertThat(artifacts).extracting(Artifact::id)
                .containsExactly("ftl.template:custom/templates/source.ftl",
                        "ftl.template:webapp/WEB-INF/templates/default.ftl");
        assertThat(artifacts.getFirst().sourceLocation()).isEqualTo("custom/templates/source.ftl");
        assertThat(artifacts.getFirst().evidence().getFirst().sourcePath())
                .isEqualTo("custom/templates/source.ftl");
        // The displaced default roots are reported, not silently skipped.
        assertThat(sink).singleElement().satisfies(diagnostic -> {
            assertThat(diagnostic.code()).isEqualTo("freemarker.defaults_displaced");
            assertThat(diagnostic.severity()).isEqualTo(DiagnosticSeverity.INFO);
        });
    }

    @Test
    void pluginRootsOverrideConfiguredSourceRootsWithoutDisplacementNoise() throws IOException {
        writeTemplate("plugin/templates/override.ftl", "${fromPluginRoot}");
        writeTemplate("custom/templates/source.ftl", "${fromSourceRoot}");
        ProjectProfile profile = profile(
                Map.of("freemarker", Map.of("roots", List.of("plugin/templates"))),
                Map.of(ProjectProfileRootKinds.FTL_SOURCE.name(), List.of("custom/templates")));
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, profile, sink::add);

        // Explicit per-plugin roots outrank sourceRoots; an explicit override is intent, not displacement.
        assertThat(artifacts).extracting(Artifact::id)
                .containsExactly("ftl.template:plugin/templates/override.ftl");
        assertThat(sink).isEmpty();
    }

    @Test
    void configuredExtensionsAreMatchedCaseInsensitive() throws IOException {
        writeTemplate("web/views/A.FTLH", "<#macro a>");
        writeTemplate("web/views/b.ftl", "<#macro b>");
        ProjectProfile profile = profile(
                Map.of("freemarker", Map.of(
                        "roots", List.of("web/views"),
                        "extensions", List.of(".ftl", ".ftlh"))));
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, profile, sink::add);

        assertThat(artifacts).extracting(Artifact::name)
                .containsExactlyInAnyOrder("A.FTLH", "b.ftl");
        assertThat(sink).isEmpty();
    }

    @Test
    void operatorRootsAllMissingEmitsNoRootsMatchDiagnostic() {
        ProjectProfile profile = profile(
                Map.of("freemarker", Map.of("roots", List.of("nonexistent"))));
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, profile, sink::add);

        assertThat(artifacts).isEmpty();
        assertThat(sink).hasSize(1);
        Diagnostic d = sink.get(0);
        assertThat(d.code()).isEqualTo("freemarker.no_roots_match");
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(d.producer()).isEqualTo("freemarker");
    }

    @Test
    void noOperatorRootsAndNoDefaultsOnDiskEmitsZeroDiagnostics() {
        // FR-016 sub-case (a): no operator config + default root absent → silent.
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, null, sink::add);

        assertThat(artifacts).isEmpty();
        assertThat(sink).isEmpty();
    }

    @Test
    void pathTraversalEntryRejectsTheWholeRootsList() throws IOException {
        writeTemplate("webapp/WEB-INF/templates/default.ftl", "<#macro x>");
        ProjectProfile profile = profile(
                Map.of("freemarker", Map.of("roots", List.of("../escape"))));
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, profile, sink::add);

        assertThat(artifacts).hasSize(1);
        assertThat(artifacts.get(0).id()).isEqualTo("ftl.template:webapp/WEB-INF/templates/default.ftl");
        assertThat(sink).hasSize(1);
        assertThat(sink.get(0).code()).isEqualTo("freemarker.malformed_settings");
        assertThat(sink.get(0).message()).contains("../escape");
    }

    @Test
    void emptyTemplateEmitsEmptyTemplateDiagnostic() throws IOException {
        writeTemplate("webapp/WEB-INF/templates/empty.ftl", "plain html no tokens here");
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, null, sink::add);

        assertThat(artifacts).isEmpty();
        assertThat(sink).hasSize(1);
        Diagnostic d = sink.get(0);
        assertThat(d.code()).isEqualTo("freemarker.empty_template");
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.INFO);
        assertThat(d.sourceLocation()).isEqualTo("webapp/WEB-INF/templates/empty.ftl");
    }

    @Test
    void fileLargerThanCapEmitsFileTooLargeDiagnostic() throws IOException {
        Path p = projectRoot.resolve("webapp/WEB-INF/templates/huge.ftl");
        Files.createDirectories(p.getParent());
        // Write 11 MB of content (>10 MB cap).
        byte[] data = new byte[11 * 1024 * 1024];
        java.util.Arrays.fill(data, (byte) 'x');
        Files.write(p, data);
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, null, sink::add);

        assertThat(artifacts).isEmpty();
        assertThat(sink).hasSize(1);
        Diagnostic d = sink.get(0);
        assertThat(d.code()).isEqualTo("freemarker.file_too_large");
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.INFO);
        assertThat(d.message()).contains("exceeds cap");
        assertThat(d.details()).containsEntry("cap", 10L * 1024 * 1024);
    }

    @Test
    void formActionWithoutMethodDefaultsToGetMethod() throws IOException {
        // FR-A4 + REVIEW-1 I3: optional method group absent → "GET".
        writeTemplate("webapp/WEB-INF/templates/single.ftl",
                "<form action=\"/lookup\">x</form>");
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, null, sink::add);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> formActions =
                (List<Map<String, Object>>) artifacts.get(0).fields().get("formActions");
        assertThat(formActions).hasSize(1);
        assertThat(formActions.get(0)).containsEntry("action", "/lookup")
                .containsEntry("method", "GET");
    }

    @Test
    void interpolatedActionTargetIsCapturedVerbatim() throws IOException {
        // 082R(b): an action whose value is a FreeMarker interpolation must be captured as-is, not
        // dropped — the raw target is what an agent needs to trace the form's endpoint.
        writeTemplate("webapp/WEB-INF/templates/interp.ftl",
                "<form action=\"${ctx}/orders/create\" method=\"post\">f</form>");
        List<Diagnostic> sink = new ArrayList<>();

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> formActions = (List<Map<String, Object>>)
                extractor.extract(projectRoot, null, sink::add).get(0).fields().get("formActions");

        assertThat(formActions).hasSize(1);
        assertThat(formActions.get(0)).containsEntry("action", "${ctx}/orders/create")
                .containsEntry("method", "post");
    }

    @Test
    void singleQuotedActionTargetIsCaptured() throws IOException {
        // 082R(b): single-quoted action values were missed by the old double-quote-only pattern.
        writeTemplate("webapp/WEB-INF/templates/squote.ftl",
                "<form action='/orders/create'>f</form>");
        List<Diagnostic> sink = new ArrayList<>();

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> formActions = (List<Map<String, Object>>)
                extractor.extract(projectRoot, null, sink::add).get(0).fields().get("formActions");

        assertThat(formActions).hasSize(1);
        assertThat(formActions.get(0)).containsEntry("action", "/orders/create")
                .containsEntry("method", "GET");
    }

    @Test
    void actionIsCapturedWhenNotTheFirstAttribute() throws IOException {
        // 082R(b): the old pattern required action immediately after <form. Real forms carry id/class
        // (or method) before action; the target must still be captured (attribute-order independent).
        writeTemplate("webapp/WEB-INF/templates/order.ftl",
                "<form id=\"f\" class=\"big\" action=\"/orders/create\">f</form>");
        List<Diagnostic> sink = new ArrayList<>();

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> formActions = (List<Map<String, Object>>)
                extractor.extract(projectRoot, null, sink::add).get(0).fields().get("formActions");

        assertThat(formActions).hasSize(1);
        assertThat(formActions.get(0)).containsEntry("action", "/orders/create");
    }

    @Test
    void interpolatedFormSurfacesNonEmptyFormActionsSectionEndToEnd() throws IOException {
        // 082R(b) FR-006/SC-003: extractor → structure provider, the path describe_artifact_structure
        // uses. An interpolated-action template must yield a NON-EMPTY "Form Actions" section (the
        // section the old double-quote-leading pattern left empty for such forms).
        writeTemplate("webapp/WEB-INF/templates/e2e.ftl",
                "<form id=\"f\" action=\"${ctx}/orders/create\">f</form>");
        Artifact template = extractor.extract(projectRoot, null, d -> {}).get(0);

        List<StructureSection> sections = new FreeMarkerStructureProvider()
                .sections(template, new StructureContext(template, 50));

        assertThat(sections).filteredOn(s -> s.name().equals("formActions"))
                .singleElement()
                .satisfies(s -> {
                    assertThat(s.title()).isEqualTo("Form Actions");
                    assertThat(s.items()).extracting(item -> item.value())
                            .containsExactly("${ctx}/orders/create");
                });
    }

    @Test
    void evidenceIsExactWithLineRangeAndProducer() throws IOException {
        writeTemplate("webapp/WEB-INF/templates/evidence.ftl", "${a}\n${b}\n");
        List<Diagnostic> sink = new ArrayList<>();

        Artifact artifact = extractor.extract(projectRoot, null, sink::add).get(0);

        assertThat(artifact.evidence()).hasSize(1);
        assertThat(artifact.evidence().get(0).producer()).isEqualTo("freemarker");
        assertThat(artifact.evidence().get(0).sourcePath()).isEqualTo("webapp/WEB-INF/templates/evidence.ftl");
        assertThat(artifact.evidence().get(0).lineStart()).isEqualTo(1);
        // 2 `\n` chars + 1 = 3 lines (last is trailing empty line).
        assertThat(artifact.evidence().get(0).lineEnd()).isEqualTo(3);
        assertThat(artifact.evidence().get(0).confidence().name()).isEqualTo("EXACT");
    }

    @Test
    void multipleTemplatesAreEachExtractedIndependently() throws IOException {
        writeTemplate("webapp/WEB-INF/templates/a.ftl", "${x}");
        writeTemplate("webapp/WEB-INF/templates/b.ftl", "<#include \"a.ftl\">");
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, null, sink::add);

        assertThat(artifacts).extracting(Artifact::name).containsExactly("a.ftl", "b.ftl");
        assertThat(sink).isEmpty();
    }

    @Test
    void malformedExtensionsListEmitsMalformedSettingsAndFallsBackToDefault() throws IOException {
        writeTemplate("webapp/WEB-INF/templates/x.ftl", "${y}");
        ProjectProfile profile = profile(
                Map.of("freemarker", Map.of("extensions", "single-value")));
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, profile, sink::add);

        // Default extension .ftl still matches; one malformed diagnostic emitted.
        assertThat(artifacts).hasSize(1);
        assertThat(sink).hasSize(1);
        assertThat(sink.get(0).code()).isEqualTo("freemarker.malformed_settings");
    }

    @Test
    void includesPreserveSourceOrderInLineNumber() throws IOException {
        writeTemplate("webapp/WEB-INF/templates/order.ftl", String.join("\n",
                "<#include \"a.ftl\">",   // line 1
                "<#include \"b.ftl\">",   // line 2
                "<#include \"c.ftl\">"));  // line 3
        List<Diagnostic> sink = new ArrayList<>();

        Artifact a = extractor.extract(projectRoot, null, sink::add).get(0);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> includes = (List<Map<String, Object>>) a.fields().get("includes");
        assertThat(includes).hasSize(3);
        assertThat(includes).extracting(e -> e.get("path")).containsExactly("a.ftl", "b.ftl", "c.ftl");
        assertThat(includes).extracting(e -> e.get("line")).containsExactly(1, 2, 3);
    }

    @Test
    void templateWithOnlyFormActionPopulatesOnlyFormActionsField() throws IOException {
        writeTemplate("webapp/WEB-INF/templates/form-only.ftl",
                "<form action=\"/login\" method=\"POST\"></form>");
        List<Diagnostic> sink = new ArrayList<>();

        Artifact a = extractor.extract(projectRoot, null, sink::add).get(0);

        assertThat(a.fields()).containsOnlyKeys("formActions", "formFields", "includes", "imports", "macros",
                "modelVars", "securityExpressions", "scriptRefs");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> formActions = (List<Map<String, Object>>) a.fields().get("formActions");
        assertThat(formActions).hasSize(1);
        // Other fields are present but empty.
        assertThat((List<?>) a.fields().get("formFields")).isEmpty();
        assertThat((List<?>) a.fields().get("includes")).isEmpty();
        assertThat((List<?>) a.fields().get("imports")).isEmpty();
        assertThat((List<?>) a.fields().get("macros")).isEmpty();
        assertThat((List<?>) a.fields().get("modelVars")).isEmpty();
        assertThat((List<?>) a.fields().get("securityExpressions")).isEmpty();
        assertThat((List<?>) a.fields().get("scriptRefs")).isEmpty();
    }

    @Test
    void modelVarsCapturesNestedBracketExpressionAsSingleEntry() throws IOException {
        // Edge case from spec: nested ${list[index]} is captured as a single
        // entry (no sub-expression detection).
        writeTemplate("webapp/WEB-INF/templates/nested.ftl",
                "${list[index]} ${list[index]}");
        List<Diagnostic> sink = new ArrayList<>();

        Artifact a = extractor.extract(projectRoot, null, sink::add).get(0);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> modelVars = (List<Map<String, Object>>) a.fields().get("modelVars");
        assertThat(modelVars).hasSize(1);
        assertThat(modelVars.get(0)).containsEntry("name", "list[index]");
    }

    @Test
    void multipleMacrosArePreservedInSourceOrder() throws IOException {
        writeTemplate("webapp/WEB-INF/templates/macros.ftl", String.join("\n",
                "<#macro alpha>",
                "<#macro beta>",
                "<#macro gamma>"));
        List<Diagnostic> sink = new ArrayList<>();

        Artifact a = extractor.extract(projectRoot, null, sink::add).get(0);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> macros = (List<Map<String, Object>>) a.fields().get("macros");
        assertThat(macros).extracting(e -> e.get("name"))
                .containsExactly("alpha", "beta", "gamma");
        assertThat(macros).extracting(e -> e.get("line")).containsExactly(1, 2, 3);
    }

    @Test
    void scriptRefsCaptureAllScriptSrcAttributes() throws IOException {
        writeTemplate("webapp/WEB-INF/templates/scripts.ftl", String.join("\n",
                "<script src=\"a.js\"></script>",
                "<script type=\"text/javascript\" src=\"b.js\"></script>",
                "<#macro x>${y}</#macro>"));
        List<Diagnostic> sink = new ArrayList<>();

        Artifact a = extractor.extract(projectRoot, null, sink::add).get(0);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> scriptRefs = (List<Map<String, Object>>) a.fields().get("scriptRefs");
        assertThat(scriptRefs).hasSize(2);
        assertThat(scriptRefs).extracting(e -> e.get("src")).containsExactly("a.js", "b.js");
    }

    @Test
    void securityExpressionsCaptureMultipleAuthorizeBlocks() throws IOException {
        writeTemplate("webapp/WEB-INF/templates/sec.ftl", String.join("\n",
                "<@security.authorize access=\"hasRole('USER')\">",
                "<@security.authorize access=\"hasAnyRole('A','B')\">",
                "${nav.label}"));
        List<Diagnostic> sink = new ArrayList<>();

        Artifact a = extractor.extract(projectRoot, null, sink::add).get(0);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> secs = (List<Map<String, Object>>) a.fields().get("securityExpressions");
        assertThat(secs).hasSize(2);
        assertThat(secs.get(0)).containsEntry("expression", "hasRole('USER')").containsEntry("line", 1);
        assertThat(secs.get(1)).containsEntry("expression", "hasAnyRole('A','B')").containsEntry("line", 2);
    }

    @Test
    void artifactSourceLocationMatchesProjectRootRelativePath() throws IOException {
        writeTemplate("custom/path/inner/deep.ftl", "${x}");
        ProjectProfile profile = profile(
                Map.of("freemarker", Map.of("roots", List.of("custom/path"))));
        List<Diagnostic> sink = new ArrayList<>();

        Artifact a = extractor.extract(projectRoot, profile, sink::add).get(0);

        assertThat(a.sourceLocation()).isEqualTo("custom/path/inner/deep.ftl");
    }

    @Test
    void emptyFormsAreFilteredOut() throws IOException {
        // A form without action is not captured.
        writeTemplate("webapp/WEB-INF/templates/no-action.ftl",
                "<form method=\"POST\"></form>${anyVar}");
        List<Diagnostic> sink = new ArrayList<>();

        Artifact a = extractor.extract(projectRoot, null, sink::add).get(0);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> formActions = (List<Map<String, Object>>) a.fields().get("formActions");
        assertThat(formActions).isEmpty();
    }

    @Test
    void blankRootsListEntryIsRejected() throws IOException {
        writeTemplate("webapp/WEB-INF/templates/x.ftl", "${y}");
        ProjectProfile profile = profile(
                Map.of("freemarker", Map.of("roots", List.of("valid", "   "))));
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, profile, sink::add);

        // Default is used; one malformed diagnostic; default root has the .ftl file.
        assertThat(artifacts).hasSize(1);
        assertThat(sink).hasSize(1);
        assertThat(sink.get(0).code()).isEqualTo("freemarker.malformed_settings");
    }

    @Test
    void multipleFilesAreSortedDeterministically() throws IOException {
        writeTemplate("webapp/WEB-INF/templates/z.ftl", "${z}");
        writeTemplate("webapp/WEB-INF/templates/a.ftl", "${a}");
        writeTemplate("webapp/WEB-INF/templates/m.ftl", "${m}");
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, null, sink::add);

        assertThat(artifacts).extracting(Artifact::name)
                .containsExactly("a.ftl", "m.ftl", "z.ftl");
    }

    @Test
    @SuppressWarnings("unchecked")
    void importDirectivesAreExtractedInSourceOrder() throws IOException {
        // Feature 073: <#import "..."> (macro library imports) populate the new `imports` field.
        writeTemplate("webapp/WEB-INF/templates/page.ftl", String.join("\n",
                "<#import \"/lib/common.ftl\" as c>",   // line 1
                "<#import \"/lib/forms.ftl\" as f>",    // line 2
                "<#include \"header.ftl\">",            // line 3 (still an include, not an import)
                "<p>${title}</p>"));                    // line 4
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, null, sink::add);

        Map<String, Object> fields = artifacts.get(0).fields();
        List<Map<String, Object>> imports = (List<Map<String, Object>>) fields.get("imports");
        assertThat(imports).hasSize(2);
        assertThat(imports.get(0)).containsEntry("path", "/lib/common.ftl").containsEntry("line", 1);
        assertThat(imports.get(1)).containsEntry("path", "/lib/forms.ftl").containsEntry("line", 2);
        // includes and imports are kept distinct.
        List<Map<String, Object>> includes = (List<Map<String, Object>>) fields.get("includes");
        assertThat(includes).hasSize(1);
        assertThat(includes.get(0)).containsEntry("path", "header.ftl");
    }

    @Test
    @SuppressWarnings("unchecked")
    void templateWithoutImportHasEmptyImportsField() throws IOException {
        writeTemplate("webapp/WEB-INF/templates/noimp.ftl", "<#include \"x.ftl\">\n${v}");
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, null, sink::add);

        Map<String, Object> fields = artifacts.get(0).fields();
        assertThat(fields).containsKey("imports");
        assertThat((List<Map<String, Object>>) fields.get("imports")).isEmpty();
    }

    @Test
    @SuppressWarnings("unchecked")
    void formInputSelectAndTextareaNamesAreExtractedInSourceOrder() throws IOException {
        // Feature 078: generic HTML form field names from input/select/textarea name attributes.
        writeTemplate("webapp/WEB-INF/templates/form.ftl", String.join("\n",
                "<form action=\"/save\" method=\"POST\">",         // line 1
                "  <input type=\"text\" name=\"orgSid\"/>",          // line 2
                "  <select name=\"filterByState\"></select>",        // line 3
                "  <textarea name=\"comments\"></textarea>",         // line 4
                "  <input type=\"submit\" value=\"Go\"/>",           // line 5 (no name → not a field)
                "</form>"));
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, null, sink::add);

        List<Map<String, Object>> formFields = (List<Map<String, Object>>) artifacts.get(0).fields().get("formFields");
        assertThat(formFields).extracting(e -> e.get("name"))
                .containsExactly("orgSid", "filterByState", "comments");
        assertThat(formFields.get(0)).containsEntry("line", 2);
    }

    private void writeTemplate(String relativePath, String content) throws IOException {
        Path p = projectRoot.resolve(relativePath);
        Files.createDirectories(p.getParent());
        Files.writeString(p, content);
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
