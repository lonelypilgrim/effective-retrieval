package io.effective.retrieval.plugin.markdown;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * T015 (SC-001/SC-002/SC-003) — the artifact-extraction matrix: exact doc.file/doc.section counts, ids,
 * and slugs for multi-heading, duplicate-slug, non-ASCII, preamble, and no-heading files.
 */
class MarkdownMatrixTest {

    @Test
    void markdownExtensionFilesAreAlsoIndexed() {
        MarkdownTestSupport.Extracted r = MarkdownTestSupport.extract("docs/guides/x.markdown",
                "# H\n\nbody\n");
        assertThat(r.ids()).contains("doc.file:docs/guides/x.markdown");
    }

    @Test
    void frontmatterOnlyFileYieldsFileAndRootSection() {
        MarkdownTestSupport.Extracted r = MarkdownTestSupport.extract("docs/guides/fm.md",
                "---\ntype: guide\n---\n");
        assertThat(r.ids()).containsExactlyInAnyOrder(
                "doc.file:docs/guides/fm.md", "doc.section:docs/guides/fm.md#_root");
    }

    @Test
    void preambleAndMultipleHeadingsCoexist() {
        String src = "intro\n\n# A\n\nabody\n\n## B\n\nbbody\n";
        MarkdownTestSupport.Extracted r = MarkdownTestSupport.extract("docs/guides/p.md", src);
        assertThat(r.ids()).contains(
                "doc.section:docs/guides/p.md#_preamble",
                "doc.section:docs/guides/p.md#a",
                "doc.section:docs/guides/p.md#b");
    }

    @Test
    void multiHeadingFileEmitsOneFileAndOneSectionPerInScopeHeading() {
        String src = "# Title\n\nintro\n\n## A\n\nbodyA\n\n### A1\n\nbodyA1\n\n## B\n\nbodyB\n";
        MarkdownTestSupport.Extracted r = MarkdownTestSupport.extract("docs/guides/m.md", src);
        assertThat(r.ids()).containsExactlyInAnyOrder(
                "doc.file:docs/guides/m.md",
                "doc.section:docs/guides/m.md#title",
                "doc.section:docs/guides/m.md#a",
                "doc.section:docs/guides/m.md#a1",
                "doc.section:docs/guides/m.md#b");
        assertThat(r.artifacts()).filteredOn(a -> a.kind().equals("doc.file")).hasSize(1);
        assertThat(r.artifacts()).filteredOn(a -> a.kind().equals("doc.section")).hasSize(4);
    }

    @Test
    void duplicateSetupHeadingsYieldSetupAndSetupOneWithOneDiagnostic() {
        String src = "## Setup\n\nfirst\n\n## Setup\n\nsecond\n";
        MarkdownTestSupport.Extracted r = MarkdownTestSupport.extract("docs/guides/dupes.md", src);
        assertThat(r.ids()).contains(
                "doc.section:docs/guides/dupes.md#setup",
                "doc.section:docs/guides/dupes.md#setup-1");
        assertThat(r.codes()).filteredOn(c -> c.equals("markdown.duplicate_heading_slug")).hasSize(1);
    }

    @Test
    void punctuationOnlyHeadingYieldsSection() {
        String src = "## ‼️\n\nbody\n";
        MarkdownTestSupport.Extracted r = MarkdownTestSupport.extract("docs/guides/p.md", src);
        assertThat(r.ids()).contains("doc.section:docs/guides/p.md#section");
    }

    @Test
    void twoDistinctAllNonAsciiHeadingsYieldSectionAndSectionOne() {
        String src = "## 日本語\n\nja\n\n## 中文\n\nzh\n";
        MarkdownTestSupport.Extracted r = MarkdownTestSupport.extract("docs/guides/na.md", src);
        assertThat(r.ids()).contains(
                "doc.section:docs/guides/na.md#section",
                "doc.section:docs/guides/na.md#section-1");
        assertThat(r.codes()).filteredOn(c -> c.equals("markdown.duplicate_heading_slug")).hasSize(1);
    }

    @Test
    void collidingHeadingAfterAccentFoldDeDups() {
        // Héading folds to "heading"; a later Heading collides → heading-1.
        String src = "## Héading\n\na\n\n## Heading\n\nb\n";
        MarkdownTestSupport.Extracted r = MarkdownTestSupport.extract("docs/guides/c.md", src);
        assertThat(r.ids()).contains(
                "doc.section:docs/guides/c.md#heading",
                "doc.section:docs/guides/c.md#heading-1");
    }

    @Test
    void everySectionGetsAStableSectionIdMatchingItsSlug() {
        MarkdownTestSupport.Extracted r = MarkdownTestSupport.extract("docs/guides/m.md",
                "# A\n\n## B\n\nbody\n");
        Artifact a = r.byId("doc.section:docs/guides/m.md#a");
        Artifact b = r.byId("doc.section:docs/guides/m.md#b");
        assertThat(a.fields().get("sectionId")).isEqualTo("#a");
        assertThat(b.fields().get("sectionId")).isEqualTo("#b");
    }

    @Test
    void h4OnlyFileHasNoSeparateSectionForTheH4() {
        // An H4 with no enclosing in-scope heading folds into the preamble/root section.
        MarkdownTestSupport.Extracted r = MarkdownTestSupport.extract("docs/guides/h4.md",
                "#### Deep\n\nbody\n");
        assertThat(r.ids()).noneMatch(id -> id.endsWith("#deep"));
        assertThat(r.ids()).contains("doc.section:docs/guides/h4.md#_root");
    }

    @Test
    void noHeadingFileYieldsOneFileAndOneRootSection() {
        String src = "Just a paragraph.\n\nAnother.\n";
        MarkdownTestSupport.Extracted r = MarkdownTestSupport.extract("docs/guides/plain.md", src);
        assertThat(r.ids()).containsExactlyInAnyOrder(
                "doc.file:docs/guides/plain.md",
                "doc.section:docs/guides/plain.md#_root");
    }

    @Test
    void preambleBeforeFirstHeadingBecomesPreambleSection() {
        String src = "Some intro text.\n\n# First\n\nbody\n";
        MarkdownTestSupport.Extracted r = MarkdownTestSupport.extract("docs/guides/pre.md", src);
        assertThat(r.ids()).contains(
                "doc.section:docs/guides/pre.md#_preamble",
                "doc.section:docs/guides/pre.md#first");
    }

    @Test
    void changelogAutoDetectsChangelogKind() {
        Artifact file = MarkdownTestSupport.extract("CHANGELOG.md", "# Changelog\n\n## 1.0\n\ninit\n")
                .byId("doc.file:CHANGELOG.md");
        assertThat(file.fields().get("docKind")).isEqualTo("changelog");
        assertThat(file.fields().get("docTrust")).isEqualTo("INFORMATIONAL");
    }

    @Test
    void specPathAutoDetectsSpecKind() {
        Artifact file = MarkdownTestSupport.extract("docs/specs/feature.md", "# Spec\n\nbody\n")
                .byId("doc.file:docs/specs/feature.md");
        assertThat(file.fields().get("docKind")).isEqualTo("spec");
    }

    @Test
    void wikiPathAutoDetectsWikiKind() {
        Artifact file = MarkdownTestSupport.extract("docs/wiki/page.md", "# Page\n\nbody\n")
                .byId("doc.file:docs/wiki/page.md");
        assertThat(file.fields().get("docKind")).isEqualTo("wiki");
    }

    @Test
    void decisionsPathAutoDetectsAdrKind() {
        Artifact file = MarkdownTestSupport.extract("docs/decisions/0001.md",
                "---\nstatus: accepted\n---\n# D\n\nbody\n").byId("doc.file:docs/decisions/0001.md");
        assertThat(file.fields().get("docKind")).isEqualTo("adr");
        assertThat(file.fields().get("docTrust")).isEqualTo("DECIDED");
    }

    @Test
    void rfcsPathAutoDetectsProposalKind() {
        Artifact file = MarkdownTestSupport.extract("rfcs/0001.md", "# RFC\n\nbody\n")
                .byId("doc.file:rfcs/0001.md");
        assertThat(file.fields().get("docKind")).isEqualTo("proposal");
        assertThat(file.fields().get("docTrust")).isEqualTo("PROPOSED");
    }

    @Test
    void catchAllDocsPathAutoDetectsGuideKind() {
        Artifact file = MarkdownTestSupport.extract("docs/misc/notes.md", "# Notes\n\nbody\n")
                .byId("doc.file:docs/misc/notes.md");
        assertThat(file.fields().get("docKind")).isEqualTo("guide");
    }

    @Test
    void unmatchedPathIsUnknownKindInformational() {
        Artifact file = MarkdownTestSupport.extract("notes/random.md", "# R\n\nbody\n")
                .byId("doc.file:notes/random.md");
        assertThat(file.fields().get("docKind")).isEqualTo("unknown");
        assertThat(file.fields().get("docTrust")).isEqualTo("INFORMATIONAL");
    }

    @Test
    void adrWithoutFrontmatterStatusUsesTheStatusScanThroughTheFullPipeline() {
        String src = "# Decision\n\n## Status\n\nAccepted\n\n## Context\n\nbody\n";
        Artifact file = MarkdownTestSupport.extract("docs/adr/0001.md", src)
                .byId("doc.file:docs/adr/0001.md");
        assertThat(file.fields().get("docKind")).isEqualTo("adr");
        assertThat(file.fields().get("docStatus")).isEqualTo("accepted");
        assertThat(file.fields().get("docTrust")).isEqualTo("DECIDED");
    }

    @Test
    void adrWithRejectedStatusScanIsExcludedByDefault() {
        String src = "# Decision\n\n## Status\n\nRejected\n\n## Context\n\nbody\n";
        MarkdownTestSupport.Extracted r = MarkdownTestSupport.extract("docs/adr/0002.md", src);
        // Scanned status=rejected → excluded by default (includeRejected=false).
        assertThat(r.artifacts()).isEmpty();
        assertThat(r.codes()).contains("markdown.excluded");
    }

    @Test
    void profileRuleKindBeatsFrontmatterThroughTheFullPipeline() {
        DocRule rule = new DocRule("docs/x.md",
                new io.effective.retrieval.core.api.plugin.sdk.AntPathMatcher("docs/x.md"),
                DocKind.GUIDE, null, false, null, false);
        String src = "---\ntype: proposal\n---\n# H\n\nbody\n";
        Artifact file = MarkdownTestSupport.extract("docs/x.md", src,
                MarkdownConfig.defaults(List.of(rule), false, false)).byId("doc.file:docs/x.md");
        assertThat(file.fields().get("docKind")).isEqualTo("guide"); // rule wins
        assertThat(file.fields().get("docTrust")).isEqualTo("VERIFIED");
    }

    @Test
    void readmeAutoDetectsReadmeKindActiveInformational() {
        Artifact file = MarkdownTestSupport.extract("README.md", "# Project\n\noverview\n")
                .byId("doc.file:README.md");
        assertThat(file.fields().get("docKind")).isEqualTo("readme");
        assertThat(file.fields().get("docStatus")).isEqualTo("active");
        assertThat(file.fields().get("docTrust")).isEqualTo("INFORMATIONAL");
    }
}
