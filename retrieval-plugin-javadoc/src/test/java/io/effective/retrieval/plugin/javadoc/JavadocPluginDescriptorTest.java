package io.effective.retrieval.plugin.javadoc;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.PluginConfigKey;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * T035 (SC-010, FR-023, contracts/diagnostics.md) — the in-code descriptor declares EXACTLY the
 * kinds/links/diagnostics/capability/config keys, and declared diagnostics == emitted across the matrix
 * + edge fixtures (the R8 item-7 conformance).
 */
class JavadocPluginDescriptorTest {

    private final PluginDescriptor descriptor = new JavadocRetrievalPlugin().descriptor();

    @Test
    void declaresExactlyTheTwoArtifactKinds() {
        assertThat(descriptor.artifactKinds())
                .containsExactly("javadoc.class", "javadoc.method");
    }

    @Test
    void declaresExactlyTheTwoLinkTypes() {
        assertThat(descriptor.linkTypes()).containsExactly("documents", "javadoc.references");
    }

    @Test
    void declaresExactlyThe15DiagnosticsIncludingDocumentsAmbiguous() {
        assertThat(descriptor.diagnostics()).containsExactlyInAnyOrder(
                "javadoc.parse_failure", "javadoc.unrecognized_layout", "javadoc.non_javadoc_html",
                "javadoc.missing_class_section", "javadoc.unparseable_method_anchor",
                "javadoc.documents_unresolved", "javadoc.documents_ambiguous", "javadoc.reference_unresolved",
                "javadoc.references_truncated", "javadoc.content_truncated", "javadoc.file_too_large",
                "javadoc.no_roots_match", "javadoc.unsafe_path", "javadoc.unknown_setting",
                "javadoc.duplicate_section");
        assertThat(descriptor.diagnostics()).hasSize(15);
    }

    @Test
    void declaresCapabilityAndConfigKeyDefaults() {
        assertThat(descriptor.capabilities()).containsExactly("javadoc.html-docs");
        assertThat(descriptor.configSchema()).extracting(PluginConfigKey::key)
                .containsExactly("filePatterns", "roots", "classBodyCharCap", "methodBodyCharCap",
                        "fileByteCap", "referenceCap");
        assertThat(keyDefault("classBodyCharCap")).isEqualTo(5000);
        assertThat(keyDefault("methodBodyCharCap")).isEqualTo(2000);
        assertThat(keyDefault("fileByteCap")).isEqualTo(2_000_000L);
        assertThat(keyDefault("referenceCap")).isEqualTo(50);
    }

    @Test
    void declaredDiagnosticsEqualEmittedAcrossFixturesAndDrivers(@TempDir Path tempDir) throws Exception {
        Set<String> emitted = new LinkedHashSet<>();
        // Matrix: extraction + linking.
        JavadocTestSupport.extractMatrix().diagnostics().forEach(d -> emitted.add(d.code()));
        JavadocTestSupport.resolveMatrixLinks().diagnostics().forEach(d -> emitted.add(d.code()));
        // Edge fixtures (unrecognized_layout, non_javadoc_html, missing_class_section,
        // unparseable_method_anchor, duplicate_section).
        JavadocTestSupport.extract(JavadocTestSupport.EDGE_ROOT, JavadocHtmlExtractor.DEFAULT_ROOTS)
                .diagnostics().forEach(d -> emitted.add(d.code()));

        // The remaining declared codes are not reachable from the static fixtures; drive each one
        // deterministically so SC-010 can assert TRUE bidirectional declared == emitted.
        emitted.addAll(driveRemainingCodes(tempDir));

        // SC-010: the declared set EQUALS the emitted set — no unemittable declared code, no undeclared
        // emission.
        assertThat(emitted).containsExactlyInAnyOrderElementsOf(descriptor.diagnostics());
    }

    /** Drive the codes the static fixtures cannot reach, returning every code emitted by the drivers. */
    private Set<String> driveRemainingCodes(Path tempDir) throws Exception {
        Set<String> emitted = new LinkedHashSet<>();

        // content_truncated: a tiny char cap on a real body.
        List<Diagnostic> truncDiags = new ArrayList<>();
        new JavadocArtifactFactory(1, 1).build(
                new JavadocSectionParser.ParsedPage("p.T", "T", "long class body", false, 3, true,
                        List.of(new JavadocSectionParser.MethodSection("m()", "m", List.of(), true,
                                "long method body", "", "", "", 5, true, List.of())),
                        List.of()),
                "apidocs/p/T.html", truncDiags::add);
        truncDiags.forEach(d -> emitted.add(d.code()));

        // file_too_large: a tiny byte cap.
        List<Diagnostic> bigDiags = new ArrayList<>();
        new JavadocHtmlExtractor(JavadocHtmlExtractor.DEFAULT_ROOTS, 5000, 2000, 1L)
                .extractFromContent("apidocs/Big.html", "<html></html>".getBytes(StandardCharsets.UTF_8),
                        bigDiags::add);
        bigDiags.forEach(d -> emitted.add(d.code()));

        // references_truncated + reference_unresolved: a source with more (resolvable) references than the
        // cap, plus a target that is not in the index.
        List<Diagnostic> refDiags = new ArrayList<>();
        Map<String, Object> aFields = new java.util.LinkedHashMap<>();
        aFields.put(JavadocArtifactFactory.REFERENCE_FQNS, List.of("p.B", "p.C", "p.Missing"));
        Artifact a = new Artifact("javadoc.class:p.A", "javadoc.class", "root", "A", "p.A", "s", "t",
                "apidocs/p/A.html", aFields, "javadoc", "g",
                List.of(new Evidence("javadoc", "apidocs/p/A.html", 1, 1, "", "r", Confidence.EXACT)));
        Artifact b = javadocClass("p.B");
        Artifact c = javadocClass("p.C");
        new JavadocLinkResolver(1).extract(List.of(a, b, c), refDiags::add);
        refDiags.forEach(d -> emitted.add(d.code()));

        // unknown_setting: an unrecognized pluginSettings.javadoc.* key, driven through the real plugin
        // extractor + ExtractionContext (the production config-read path).
        Path cfgRoot = tempDir.resolve("cfg-project");
        Files.createDirectories(cfgRoot);
        io.effective.retrieval.core.api.model.ProjectProfile profile =
                new io.effective.retrieval.core.api.model.ProjectProfile("cfg", cfgRoot, List.of(),
                        List.of(), Map.of("javadoc", Map.of("bogusKey", 1)), List.of(), Map.of(), null);
        io.effective.retrieval.core.api.plugin.ExtractionContext ctx =
                new io.effective.retrieval.core.api.plugin.ExtractionContext(profile, query -> null);
        new JavadocRetrievalPlugin().artifactExtractors().get(0).extract(cfgRoot, ctx);
        ctx.diagnostics().forEach(d -> emitted.add(d.code()));

        // no_roots_match: an empty project (no apidocs/javadoc roots) → INFO no_roots_match.
        List<Diagnostic> emptyDiags = new ArrayList<>();
        Path empty = tempDir.resolve("empty-project");
        Files.createDirectories(empty);
        new JavadocHtmlExtractor(JavadocHtmlExtractor.DEFAULT_ROOTS,
                JavadocRetrievalPlugin.DEFAULT_CLASS_BODY_CAP,
                JavadocRetrievalPlugin.DEFAULT_METHOD_BODY_CAP,
                JavadocRetrievalPlugin.DEFAULT_FILE_BYTE_CAP)
                .extract(empty, emptyDiags::add, p -> true);
        emptyDiags.forEach(d -> emitted.add(d.code()));

        // parse_failure: an unreadable .html file (POSIX-only).
        emitted.addAll(driveUnreadableParseFailure(tempDir));
        // unsafe_path: a symlink whose target escapes the project root (POSIX/symlink-only).
        emitted.addAll(driveUnsafePathSymlink(tempDir));

        return emitted;
    }

    private Set<String> driveUnreadableParseFailure(Path tempDir) throws Exception {
        Set<String> emitted = new LinkedHashSet<>();
        Path apidocs = tempDir.resolve("pf-project/apidocs");
        Files.createDirectories(apidocs);
        Path html = apidocs.resolve("Broken.html");
        Files.writeString(html, "<html><body>content</body></html>");
        try {
            Files.setPosixFilePermissions(html, Set.of());
        } catch (UnsupportedOperationException ex) {
            return emitted; // non-POSIX FS.
        }
        if (Files.isReadable(html)) {
            return emitted; // running as root.
        }
        List<Diagnostic> diags = new ArrayList<>();
        new JavadocHtmlExtractor(JavadocHtmlExtractor.DEFAULT_ROOTS, 5000, 2000,
                JavadocRetrievalPlugin.DEFAULT_FILE_BYTE_CAP)
                .extract(tempDir.resolve("pf-project"), diags::add, p -> true);
        diags.forEach(d -> emitted.add(d.code()));
        return emitted;
    }

    private Set<String> driveUnsafePathSymlink(Path tempDir) throws Exception {
        Set<String> emitted = new LinkedHashSet<>();
        Path projectRoot = tempDir.resolve("sym-project");
        Path apidocs = projectRoot.resolve("apidocs");
        Files.createDirectories(apidocs);
        Path source = JavadocTestSupport.MATRIX_ROOT.resolve("apidocs/org/example/matrix/Patient.html");
        Path outside = tempDir.resolve("sym-outside.html");
        Files.copy(source, outside);
        Path link = apidocs.resolve("link.html");
        try {
            Files.createSymbolicLink(link, outside);
        } catch (UnsupportedOperationException | java.io.IOException ex) {
            return emitted; // no symlink support.
        }
        List<Diagnostic> diags = new ArrayList<>();
        new JavadocHtmlExtractor(JavadocHtmlExtractor.DEFAULT_ROOTS,
                JavadocRetrievalPlugin.DEFAULT_CLASS_BODY_CAP,
                JavadocRetrievalPlugin.DEFAULT_METHOD_BODY_CAP,
                JavadocRetrievalPlugin.DEFAULT_FILE_BYTE_CAP)
                .extract(projectRoot, diags::add, p -> true);
        diags.forEach(d -> emitted.add(d.code()));
        return emitted;
    }

    private Artifact javadocClass(String fqn) {
        Map<String, Object> fields = new java.util.LinkedHashMap<>();
        fields.put(JavadocArtifactFactory.REFERENCE_FQNS, List.of());
        return new Artifact("javadoc.class:" + fqn, "javadoc.class", "root", "n", fqn, "s", "t",
                "apidocs/" + fqn + ".html", fields, "javadoc", "g",
                List.of(new Evidence("javadoc", "apidocs/" + fqn + ".html", 1, 1, "", "r",
                        Confidence.EXACT)));
    }

    private Object keyDefault(String key) {
        return descriptor.configSchema().stream().filter(k -> k.key().equals(key)).findFirst()
                .orElseThrow().defaultValue();
    }
}
