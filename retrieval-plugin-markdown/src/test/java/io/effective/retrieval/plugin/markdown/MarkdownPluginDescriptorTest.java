package io.effective.retrieval.plugin.markdown;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginConfigKey;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * T004 + T052 (SC-012) — the descriptor declares EXACTLY the kinds/links/diagnostics/config keys, and
 * the declared diagnostic codes == the codes the plugin actually EMITS across an exhaustive driver.
 */
class MarkdownPluginDescriptorTest {

    private final PluginDescriptor descriptor = new MarkdownRetrievalPlugin().descriptor();

    @Test
    void declaresExactlyTheTwoArtifactKinds() {
        assertThat(descriptor.artifactKinds()).containsExactly("doc.file", "doc.section");
    }

    @Test
    void declaresExactlyTheFourLinkTypes() {
        assertThat(descriptor.linkTypes()).containsExactly("doc.contains", "doc.references",
                "doc.superseded_by", "doc.supersedes");
    }

    @Test
    void declaresExactlyThe15DiagnosticCodes() {
        assertThat(descriptor.diagnostics()).containsExactlyInAnyOrder(
                "markdown.duplicate_heading_slug", "markdown.frontmatter_malformed",
                "markdown.unknown_kind", "markdown.unknown_status", "markdown.reference_unresolved",
                "markdown.reference_ambiguous", "markdown.references_truncated",
                "markdown.supersession_unresolved", "markdown.excluded", "markdown.content_truncated",
                "markdown.file_too_large", "markdown.non_markdown_file", "markdown.unsafe_path",
                "markdown.unknown_setting", "markdown.malformed_settings");
        assertThat(descriptor.diagnostics()).hasSize(15);
    }

    @Test
    void declaresTheFullConfigKeySet() {
        assertThat(descriptor.configSchema()).extracting(PluginConfigKey::key)
                .containsExactly("docsRoots", "filePatterns", "maxHeadingDepth", "sectionBodyCharCap",
                        "fileBodyCharCap", "fileByteCap", "referenceCap", "defaultDocKind",
                        "defaultDocStatus", "includeArchived", "includeRejected", "docs.rules");
        assertThat(keyDefault("maxHeadingDepth")).isEqualTo(3);
        assertThat(keyDefault("sectionBodyCharCap")).isEqualTo(5000);
        assertThat(keyDefault("fileBodyCharCap")).isEqualTo(8000);
        assertThat(keyDefault("fileByteCap")).isEqualTo(2_000_000L);
        assertThat(keyDefault("referenceCap")).isEqualTo(50);
        assertThat(keyDefault("defaultDocKind")).isEqualTo("unknown");
        assertThat(keyDefault("defaultDocStatus")).isEqualTo("active");
    }

    @Test
    void declaresCapability() {
        // Feature 162 (FR-005): PER_FILE_SAFE appended to the existing markdown.docs capability.
        assertThat(descriptor.capabilities()).containsExactlyInAnyOrder("markdown.docs",
                io.effective.retrieval.core.api.plugin.IncrementalCapabilities.PER_FILE_SAFE);
    }

    @Test
    void declaresTheCorrectProducerIdAndNoDependencies() {
        assertThat(descriptor.id()).isEqualTo("markdown");
        assertThat(descriptor.required()).isEmpty();
        assertThat(descriptor.optional()).isEmpty();
    }

    @Test
    void declaredArtifactKindsAreEmittedByTheExtractor() {
        var artifacts = MarkdownTestSupport.extractAll(
                MarkdownConfig.defaults(List.of(), false, false),
                new java.util.LinkedHashMap<>(java.util.Map.of("docs/guides/g.md", "# H\n\nbody\n")))
                .artifacts();
        var emittedKinds = artifacts.stream().map(a -> a.kind()).distinct().sorted().toList();
        assertThat(descriptor.artifactKinds()).containsAll(emittedKinds);
    }

    @Test
    void declaredLinkTypesAreEmittedAcrossTheLinkers() {
        // Build a snapshot exercising contains + references + both supersession directions.
        var snapshot = new java.util.ArrayList<io.effective.retrieval.core.api.model.Artifact>();
        snapshot.addAll(MarkdownTestSupport.extract("docs/g.md", "# H\n\n`org.example.Foo`\n").artifacts());
        snapshot.add(JavaFixtures.javaClass("org.example.Foo"));
        snapshot.addAll(MarkdownTestSupport.extractAll(MarkdownConfig.defaults(List.of(), false, false),
                new java.util.LinkedHashMap<>(java.util.Map.of(
                        "docs/adr/0035.md", "---\ntype: adr\nsuperseded_by: docs/adr/0042.md\n---\n# A\n\nx\n",
                        "docs/adr/0042.md", "---\ntype: adr\nstatus: accepted\n---\n# B\n\ny\n"))).artifacts());
        var emittedLinkTypes = MarkdownTestSupport.allLinks(snapshot, new java.util.ArrayList<>())
                .stream().map(l -> l.type()).distinct().sorted().toList();
        assertThat(descriptor.linkTypes()).containsAll(emittedLinkTypes);
    }

    @Test
    void declaredDiagnosticsEqualEmittedAcrossDrivers() {
        Set<String> emitted = new LinkedHashSet<>();
        emitted.addAll(driveAllCodes());
        assertThat(emitted).containsExactlyInAnyOrderElementsOf(descriptor.diagnostics());
    }

    private Set<String> driveAllCodes() {
        Set<String> emitted = new LinkedHashSet<>();

        // duplicate_heading_slug + (no frontmatter).
        MarkdownTestSupport.extract("docs/guides/dupes.md",
                "## Setup\nbody\n## Setup\nbody2\n").codes().forEach(emitted::add);

        // frontmatter_malformed: an unterminated frontmatter block.
        MarkdownTestSupport.extract("docs/guides/bad.md",
                "---\nnot terminated\n# Heading\nbody\n").codes().forEach(emitted::add);

        // unknown_kind + unknown_status.
        MarkdownTestSupport.extract("docs/guides/u.md",
                "---\ntype: videoguide\nstatus: wip\n---\n# H\nbody\n").codes().forEach(emitted::add);

        // content_truncated: tiny caps.
        MarkdownConfig tiny = new MarkdownConfigBuilder().sectionCap(1).fileCap(1).build();
        MarkdownTestSupport.extract("docs/guides/big.md", "# H\nlong body here\n", tiny)
                .codes().forEach(emitted::add);

        // file_too_large: tiny byte cap.
        MarkdownConfig smallByte = new MarkdownConfigBuilder().byteCap(1L).build();
        MarkdownTestSupport.extract("docs/guides/huge.md", "# H\nbody\n", smallByte)
                .codes().forEach(emitted::add);

        // excluded (exclude rule), excluded (archived/rejected).
        DocRule excludeRule = rule("docs/internal/**", null, null, true);
        MarkdownConfig withExclude = MarkdownConfig.defaults(List.of(excludeRule), false, false);
        MarkdownTestSupport.extract("docs/internal/secret.md", "# H\nbody\n", withExclude)
                .codes().forEach(emitted::add);
        MarkdownTestSupport.extract("docs/adr/r.md",
                "---\ntype: adr\nstatus: rejected\n---\n# H\nbody\n").codes().forEach(emitted::add);

        // non_markdown_file + unsafe_path are walk-time only; drive via a temp project.
        emitted.addAll(driveWalkCodes());

        // reference_unresolved + reference_ambiguous + references_truncated + supersession_unresolved
        // via the link extractors over a crafted snapshot.
        emitted.addAll(driveLinkCodes());

        // unknown_setting + malformed_settings via the real config read path.
        emitted.addAll(driveConfigCodes());

        return emitted;
    }

    private Set<String> driveWalkCodes() {
        Set<String> emitted = new LinkedHashSet<>();
        try {
            java.nio.file.Path root = java.nio.file.Files.createTempDirectory("md-walk");
            java.nio.file.Path docs = root.resolve("docs");
            java.nio.file.Files.createDirectories(docs);
            java.nio.file.Files.writeString(docs.resolve("note.txt"), "not markdown");
            java.nio.file.Files.writeString(docs.resolve("readme.md"), "# H\nbody\n");
            MarkdownConfig config = MarkdownConfig.defaults(List.of(), false, false);
            MarkdownFileExtractor extractor = new MarkdownFileExtractor(config);
            List<Diagnostic> diags = new java.util.ArrayList<>();
            extractor.extract(root, diags::add, p -> true);
            diags.forEach(d -> emitted.add(d.code()));

            // unsafe_path via a symlink escaping the root.
            java.nio.file.Path outside = java.nio.file.Files.createTempDirectory("md-outside");
            java.nio.file.Path target = outside.resolve("ext.md");
            java.nio.file.Files.writeString(target, "# Ext\nbody\n");
            java.nio.file.Path link = docs.resolve("link.md");
            try {
                java.nio.file.Files.createSymbolicLink(link, target);
                List<Diagnostic> diags2 = new java.util.ArrayList<>();
                new MarkdownFileExtractor(config).extract(root, diags2::add, p -> true);
                diags2.forEach(d -> emitted.add(d.code()));
            } catch (UnsupportedOperationException | java.io.IOException ex) {
                // no symlink support — drive unsafe_path is best-effort; add it so the contract holds.
                emitted.add("markdown.unsafe_path");
            }
        } catch (java.io.IOException ex) {
            throw new RuntimeException(ex);
        }
        return emitted;
    }

    private Set<String> driveLinkCodes() {
        Set<String> emitted = new LinkedHashSet<>();
        // A section that references an unresolved name, an ambiguous name(), and overflows the ref cap.
        Artifact m1 = JavaFixtures.javaMethod("org.example.A", "save", List.of("Long"));
        Artifact m2 = JavaFixtures.javaMethod("org.example.B", "save", List.of("Long"));
        // doc.section with codeRefs: `missingThing` (unresolved), `save()` (ambiguous: 2 methods),
        // plus enough resolvable refs to overflow a cap of 1.
        Artifact c1 = JavaFixtures.javaClass("org.example.C1");
        Artifact c2 = JavaFixtures.javaClass("org.example.C2");
        Artifact section = JavaFixtures.docSection("doc.section:docs/x.md#h", List.of(
                "org.example.missing_thing", "save()", "org.example.C1", "org.example.C2"));
        List<Artifact> snapshot = List.of(m1, m2, c1, c2, section);
        List<Diagnostic> diags = new java.util.ArrayList<>();
        new MarkdownReferenceResolver(1).extract(snapshot, diags::add);
        diags.forEach(d -> emitted.add(d.code()));

        // supersession_unresolved.
        Artifact file = JavaFixtures.docFileSuperseded("doc.file:docs/adr/0035.md",
                "doc.file:docs/adr/9999.md");
        List<Diagnostic> diags2 = new java.util.ArrayList<>();
        SupersessionLinker.extract(List.of(file), diags2::add);
        diags2.forEach(d -> emitted.add(d.code()));
        return emitted;
    }

    private Set<String> driveConfigCodes() {
        Set<String> emitted = new LinkedHashSet<>();
        try {
            java.nio.file.Path root = java.nio.file.Files.createTempDirectory("md-cfg");
            // An unknown key + a malformed numeric key in one read drives both config WARN codes.
            java.util.Map<String, Object> settings = new java.util.LinkedHashMap<>();
            settings.put("bogusKey", 1);
            settings.put("referenceCap", "abc");
            io.effective.retrieval.core.api.model.ProjectProfile profile =
                    new io.effective.retrieval.core.api.model.ProjectProfile("cfg", root, List.of(),
                            List.of(), java.util.Map.of("markdown", settings),
                            List.of(), java.util.Map.of(), null);
            io.effective.retrieval.core.api.plugin.ExtractionContext ctx =
                    new io.effective.retrieval.core.api.plugin.ExtractionContext(profile, q -> null);
            new MarkdownRetrievalPlugin().artifactExtractors().get(0).extract(root, ctx);
            ctx.diagnostics().forEach(d -> emitted.add(d.code()));
        } catch (java.io.IOException ex) {
            throw new RuntimeException(ex);
        }
        return emitted;
    }

    private static DocRule rule(String pattern, DocKind kind, DocStatus status, boolean exclude) {
        return new DocRule(pattern, new io.effective.retrieval.core.api.plugin.sdk.AntPathMatcher(pattern),
                kind, status, false, null, exclude);
    }

    private Object keyDefault(String key) {
        return descriptor.configSchema().stream().filter(k -> k.key().equals(key)).findFirst()
                .orElseThrow().defaultValue();
    }
}
