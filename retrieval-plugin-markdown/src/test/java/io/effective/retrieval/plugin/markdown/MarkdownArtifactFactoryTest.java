package io.effective.retrieval.plugin.markdown;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * T019 (FR-002/FR-021/FR-022/FR-030) — exact ids, the 14 served fields, searchableText heading-path
 * prepend, codeRefs (inline spans, trimmed/de-duped/ordered/bounded), and evidence/confidence.
 */
class MarkdownArtifactFactoryTest {

    @Test
    void emitsExactFileAndSectionIdsWithThe14Fields() {
        String src = "# Persistence\n\n## Optimistic Locking\n\nUse `version` and `org.example.Foo`.\n";
        MarkdownTestSupport.Extracted r =
                MarkdownTestSupport.extract("docs/guides/persistence.md", src,
                        MarkdownConfig.defaults(List.of(), false, false));

        Artifact file = r.byId("doc.file:docs/guides/persistence.md");
        Artifact section = r.byId("doc.section:docs/guides/persistence.md#optimistic-locking");

        // doc.file Block 1 + Block 2 (empty heading triplet, file-level trust fields).
        assertThat(file.fields().get("docKind")).isEqualTo("guide");
        assertThat(file.fields().get("docStatus")).isEqualTo("active");
        assertThat(file.fields().get("docTrust")).isEqualTo("VERIFIED");
        assertThat(file.fields().get("heading")).isEqualTo("");
        assertThat(file.fields().get("headingPath")).isEqualTo("");
        assertThat(file.fields().get("sectionId")).isEqualTo("");
        assertThat(file.fields()).containsKeys("codeRefs", "supersededBy", "docDate", "docTags",
                "trustAdvisory", "docBody", "contentTruncated", "lineApproximate");

        // doc.section Block 2 fully populated.
        assertThat(section.fields().get("heading")).isEqualTo("Optimistic Locking");
        assertThat(section.fields().get("headingPath")).isEqualTo("Persistence > Optimistic Locking");
        assertThat(section.fields().get("sectionId")).isEqualTo("#optimistic-locking");
        assertThat(section.fields().get("docKind")).isEqualTo("guide");
        assertThat(section.fields().get("docTrust")).isEqualTo("VERIFIED");
    }

    @Test
    void searchableTextPrependsTheHeadingPath() {
        String src = "# Architecture\n\n## Persistence\n\nbody about transactions\n";
        Artifact section = MarkdownTestSupport.extract("docs/guides/a.md", src)
                .byId("doc.section:docs/guides/a.md#persistence");
        // The heading path appears before the body in searchableText (content contribution, FR-021).
        String searchable = section.searchableText();
        assertThat(searchable).contains("Architecture > Persistence");
        assertThat(searchable.indexOf("Architecture > Persistence"))
                .isLessThan(searchable.indexOf("transactions"));
    }

    @SuppressWarnings("unchecked")
    @Test
    void codeRefsAreInlineSpansTrimmedDedupedDocumentOrdered() {
        String src = "# H\n\nUse `org.example.Foo`, `bar()`, then `org.example.Foo` again.\n\n"
                + "```\nfenced `notARef`\n```\n";
        Artifact section = MarkdownTestSupport.extract("docs/guides/r.md", src)
                .byId("doc.section:docs/guides/r.md#h");
        List<String> codeRefs = (List<String>) section.fields().get("codeRefs");
        assertThat(codeRefs).containsExactly("org.example.Foo", "bar()"); // de-duped, ordered, no fenced
    }

    @Test
    void evidenceCarriesProducerRelpathAnd1BasedHeadingLine() {
        String src = "# Title\n\nintro\n\n## Setup\n\nbody\n";
        Artifact section = MarkdownTestSupport.extract("README.md", src)
                .byId("doc.section:README.md#setup");
        Evidence e = section.evidence().get(0);
        assertThat(e.producer()).isEqualTo("markdown");
        assertThat(e.sourcePath()).isEqualTo("README.md");
        assertThat(e.lineStart()).isEqualTo(5); // "## Setup" is on line 5
        assertThat(e.confidence()).isEqualTo(Confidence.EXACT);
    }

    /**
     * Feature 338 (FR-005a) — the doc.file evidence hardcodes (1, 1) for a line it never located, so
     * it must declare FILE_LEVEL. Before 338 it was indistinguishable from a genuine one-line span.
     */
    @Test
    void docFileEvidenceDeclaresFileLevelForItsFabricatedLine() {
        String src = "# Title\n\nintro\n\n## Setup\n\nbody\n";
        Artifact file = MarkdownTestSupport.extract("README.md", src).byId("doc.file:README.md");
        Evidence e = file.evidence().get(0);
        // The coordinates are unchanged: a whole-file placeholder that LOOKS like a one-line span.
        assertThat(e.lineStart()).isEqualTo(1);
        assertThat(e.lineEnd()).isEqualTo(1);
        assertThat(e.precision()).isEqualTo(EvidencePrecision.FILE_LEVEL);
        assertThat(e.precision()).isNotEqualTo(EvidencePrecision.EXACT_RANGE);
        assertThat(e.precision()).isNotEqualTo(EvidencePrecision.EXACT_LINE);
    }

    /**
     * Feature 338 — the discriminating pair: the file artifact's (1, 1) and the section artifact's
     * (line, line) are the same SHAPE, and the precision member is the only thing separating a
     * fabricated whole-file placeholder from a located heading line.
     */
    @Test
    void fileAndSectionEvidenceOfTheSameShapeCarryOppositePrecision() {
        String src = "# Title\n\nintro\n\n## Setup\n\nbody\n";
        MarkdownTestSupport.Extracted r = MarkdownTestSupport.extract("README.md", src);
        Evidence fileEvidence = r.byId("doc.file:README.md").evidence().get(0);
        Evidence sectionEvidence = r.byId("doc.section:README.md#setup").evidence().get(0);
        assertThat(fileEvidence.lineStart()).isEqualTo(fileEvidence.lineEnd());
        assertThat(sectionEvidence.lineStart()).isEqualTo(sectionEvidence.lineEnd());
        assertThat(fileEvidence.precision()).isEqualTo(EvidencePrecision.FILE_LEVEL);
        assertThat(sectionEvidence.precision()).isEqualTo(EvidencePrecision.EXACT_LINE);
    }

    @Test
    void docFileEvidenceIsLine1Approximate() {
        Artifact file = MarkdownTestSupport.extract("README.md", "# H\n\nbody\n")
                .byId("doc.file:README.md");
        assertThat(file.evidence().get(0).lineStart()).isEqualTo(1);
        assertThat(file.fields().get("lineApproximate")).isEqualTo(true);
    }

    @Test
    void rootSectionIsLine1Approximate() {
        Artifact section = MarkdownTestSupport.extract("docs/guides/plain.md", "just text\n")
                .byId("doc.section:docs/guides/plain.md#_root");
        assertThat(section.evidence().get(0).lineStart()).isEqualTo(1);
        assertThat(section.fields().get("lineApproximate")).isEqualTo(true);
    }

    @SuppressWarnings("unchecked")
    @Test
    void frontmatterDateAndTagsPopulateTheServedFields() {
        String src = "---\ntype: guide\ndate: 2026-06-08\ntags: [jpa, locking]\n---\n# H\n\nbody\n";
        Artifact section = MarkdownTestSupport.extract("docs/guides/d.md", src)
                .byId("doc.section:docs/guides/d.md#h");
        assertThat(section.fields().get("docDate")).isEqualTo("2026-06-08");
        assertThat((List<String>) section.fields().get("docTags")).contains("jpa", "locking");
    }

    @Test
    void emptyFrontmatterFieldsServeAsEmptyStrings() {
        Artifact section = MarkdownTestSupport.extract("docs/guides/n.md", "# H\n\nbody\n")
                .byId("doc.section:docs/guides/n.md#h");
        assertThat(section.fields().get("docDate")).isEqualTo("");
        assertThat(section.fields().get("supersededBy")).isEqualTo("");
        assertThat(section.fields().get("trustAdvisory")).isEqualTo("");
    }

    @Test
    void fileBodyAggregatesContentAcrossSections() {
        String src = "# A\n\nalpha body\n\n## B\n\nbeta body\n";
        Artifact file = MarkdownTestSupport.extract("docs/guides/agg.md", src)
                .byId("doc.file:docs/guides/agg.md");
        String body = (String) file.fields().get("docBody");
        assertThat(body).contains("alpha body").contains("beta body");
    }

    @SuppressWarnings("unchecked")
    @Test
    void codeRefsAreBoundedByTheReferenceCap() {
        MarkdownConfig config = new MarkdownConfigBuilder().referenceCap(2).build();
        String src = "# H\n\nUse `a.B`, `c.D`, `e.F`, `g.H`.\n";
        Artifact section = MarkdownTestSupport.extract("docs/guides/cap.md", src, config)
                .byId("doc.section:docs/guides/cap.md#h");
        assertThat((List<String>) section.fields().get("codeRefs")).hasSize(2);
    }

    @SuppressWarnings("unchecked")
    @Test
    void inlineSpansBeyondTheCapEmitOneReferencesTruncatedDiagnostic() {
        // 4 distinct inline spans, cap 2 → 2 dropped before resolution; per the no-silent-drops rule
        // exactly ONE markdown.references_truncated INFO is emitted (with the exact overflow count).
        MarkdownConfig config = new MarkdownConfigBuilder().referenceCap(2).build();
        String src = "# H\n\nUse `a.B`, `c.D`, `e.F`, `g.H`.\n";
        MarkdownTestSupport.Extracted r = MarkdownTestSupport.extract("docs/guides/cap.md", src, config);
        Artifact section = r.byId("doc.section:docs/guides/cap.md#h");
        assertThat((List<String>) section.fields().get("codeRefs")).hasSize(2); // bounded
        java.util.List<io.effective.retrieval.core.api.model.Diagnostic> truncations =
                r.diagnostics().stream()
                        .filter(d -> d.code().equals("markdown.references_truncated")).toList();
        assertThat(truncations).hasSize(1);
        io.effective.retrieval.core.api.model.Diagnostic d = truncations.get(0);
        assertThat(d.severity())
                .isEqualTo(io.effective.retrieval.core.api.model.DiagnosticSeverity.INFO);
        assertThat(d.details()).containsEntry("overflow", 2).containsEntry("cap", 2);
        assertThat(d.affectedArtifactIds()).containsExactly("doc.section:docs/guides/cap.md#h");
    }

    @SuppressWarnings("unchecked")
    @Test
    void inlineSpansAtOrUnderTheCapEmitNoTruncationDiagnostic() {
        MarkdownConfig config = new MarkdownConfigBuilder().referenceCap(4).build();
        String src = "# H\n\nUse `a.B`, `c.D`, `e.F`, `g.H`.\n";
        MarkdownTestSupport.Extracted r = MarkdownTestSupport.extract("docs/guides/ok.md", src, config);
        assertThat((List<String>) r.byId("doc.section:docs/guides/ok.md#h").fields().get("codeRefs"))
                .hasSize(4);
        assertThat(r.codes()).doesNotContain("markdown.references_truncated");
    }

    @Test
    void exactlyAtTheCapEmitsNoTruncationDiagnostic() {
        // Boundary: distinct-span count == cap → all kept, NO truncation (off-by-one guard).
        MarkdownConfig config = new MarkdownConfigBuilder().referenceCap(3).build();
        String src = "# H\n\nUse `a.B`, `c.D`, `e.F`.\n";
        MarkdownTestSupport.Extracted r = MarkdownTestSupport.extract("docs/guides/edge.md", src, config);
        assertThat(r.codes()).doesNotContain("markdown.references_truncated");
    }

    @Test
    void duplicateInlineSpansAreDedupedBeforeTheCapSoNoFalseTruncation() {
        // 4 raw spans but only 2 DISTINCT, cap 2 → de-dup happens first, so NO truncation diagnostic.
        MarkdownConfig config = new MarkdownConfigBuilder().referenceCap(2).build();
        String src = "# H\n\nUse `a.B`, `c.D`, `a.B`, `c.D`.\n";
        MarkdownTestSupport.Extracted r = MarkdownTestSupport.extract("docs/guides/dup.md", src, config);
        assertThat(r.codes()).doesNotContain("markdown.references_truncated");
    }

    @Test
    void docFileNeverEmitsACodeRefsTruncationEvenWithManyInlineSpans() {
        // The whole-file body has many inline spans, but doc.file always carries an EMPTY codeRefs list,
        // so the codeRefs-truncation path is section-only (a doc.file must never report it).
        MarkdownConfig config = new MarkdownConfigBuilder().referenceCap(1).build();
        String src = "Just preamble `a.B`, `c.D`, `e.F` with no heading.\n";
        MarkdownTestSupport.Extracted r = MarkdownTestSupport.extract("docs/guides/file.md", src, config);
        long fileTruncations = r.diagnostics().stream()
                .filter(d -> d.code().equals("markdown.references_truncated"))
                .filter(d -> d.affectedArtifactIds().stream().anyMatch(idv -> idv.startsWith("doc.file:")))
                .count();
        assertThat(fileTruncations).isZero();
    }

    @Test
    void searchableTextIncludesCodeRefsAndCollapsesWhitespace() {
        String src = "# H\n\nUse   the    `org.example.Foo`   class.\n";
        Artifact section = MarkdownTestSupport.extract("docs/guides/s.md", src)
                .byId("doc.section:docs/guides/s.md#h");
        assertThat(section.searchableText()).contains("org.example.Foo");
        // Body is whitespace-collapsed in docBody.
        assertThat((String) section.fields().get("docBody")).doesNotContain("   ");
    }

    @Test
    void headingWithNoBodyStillEmitsASectionWithEmptyBody() {
        String src = "# Empty\n\n## Next\n\nbody\n";
        Artifact section = MarkdownTestSupport.extract("docs/guides/e.md", src)
                .byId("doc.section:docs/guides/e.md#empty");
        assertThat(section.fields().get("docBody")).isEqualTo("");
        assertThat(section.fields().get("heading")).isEqualTo("Empty");
    }

    @Test
    void researchDocCarriesAResearchAdvisory() {
        String src = "---\ntype: research\n---\n# Spike\n\nbody\n";
        Artifact section = MarkdownTestSupport.extract("docs/research/s.md", src)
                .byId("doc.section:docs/research/s.md#spike");
        assertThat(section.fields().get("docTrust")).isEqualTo("RESEARCH");
        assertThat(section.fields().get("trustAdvisory")).isEqualTo(TrustAdvisory.RESEARCH.render(null));
    }

    @Test
    void archivedDocWhenIncludedCarriesAnArchivedAdvisory() {
        String src = "---\ntype: guide\nstatus: archived\n---\n# H\n\nbody\n";
        Artifact section = MarkdownTestSupport.extract("docs/guides/old.md", src,
                MarkdownConfig.defaults(List.of(), true, false)).byId("doc.section:docs/guides/old.md#h");
        assertThat(section.fields().get("docTrust")).isEqualTo("ARCHIVED");
        assertThat(section.fields().get("trustAdvisory")).isEqualTo(TrustAdvisory.ARCHIVED.render(null));
    }

    @Test
    void docFileCarriesPopulatedSupersededByAndAdvisory() {
        String src = "---\ntype: adr\nsuperseded_by: docs/adr/0042.md\n---\n# Old\n\nbody\n";
        Artifact file = MarkdownTestSupport.extract("docs/adr/0035.md", src)
                .byId("doc.file:docs/adr/0035.md");
        assertThat(file.fields().get("supersededBy")).isEqualTo("doc.file:docs/adr/0042.md");
        assertThat((String) file.fields().get("trustAdvisory")).contains("doc.file:docs/adr/0042.md");
    }

    @SuppressWarnings("unchecked")
    @Test
    void docFileAlwaysHasEmptyCodeRefsList() {
        Artifact file = MarkdownTestSupport.extract("docs/guides/r.md", "# H\n\n`a.B` here\n")
                .byId("doc.file:docs/guides/r.md");
        assertThat((List<String>) file.fields().get("codeRefs")).isEmpty();
    }

    @Test
    void sectionSummaryAndQualifiedNameAreStable() {
        Artifact section = MarkdownTestSupport.extract("README.md", "# H\n\n## Setup\n\nbody\n")
                .byId("doc.section:README.md#setup");
        assertThat(section.qualifiedName()).isEqualTo("README.md#setup");
        assertThat(section.summary()).contains("Setup").contains("README.md");
        assertThat(section.producer()).isEqualTo("markdown");
    }

    @Test
    void fileArtifactSearchableTextAndSummaryAreStable() {
        Artifact file = MarkdownTestSupport.extract("docs/guides/g.md", "# Persistence\n\nbody about jpa\n")
                .byId("doc.file:docs/guides/g.md");
        assertThat(file.searchableText()).contains("docs/guides/g.md").contains("jpa");
        assertThat(file.summary()).contains("docs/guides/g.md").contains("guide");
        assertThat(file.name()).isEqualTo("g.md");
        assertThat(file.qualifiedName()).isEqualTo("docs/guides/g.md");
    }

    @Test
    void containedSectionsAllReferenceTheirFileViaTheSamePath() {
        MarkdownTestSupport.Extracted r = MarkdownTestSupport.extract("docs/guides/g.md",
                "# A\n\n## B\n\nbody\n");
        for (Artifact a : r.artifacts()) {
            assertThat(a.sourceLocation()).isEqualTo("docs/guides/g.md");
        }
    }

    @Test
    void supersededByIsEmptyOnNonSupersededDocs() {
        MarkdownTestSupport.Extracted r = MarkdownTestSupport.extract("docs/guides/g.md",
                "# H\n\nbody\n");
        for (Artifact a : r.artifacts()) {
            assertThat(a.fields().get("supersededBy")).isEqualTo("");
            assertThat(a.fields().get("trustAdvisory")).isEqualTo("");
        }
    }

    @Test
    void searchableTextStartsWithTheArtifactIdAndKind() {
        Artifact section = MarkdownTestSupport.extract("docs/guides/g.md", "# Heading\n\nbody\n")
                .byId("doc.section:docs/guides/g.md#heading");
        assertThat(section.searchableText()).startsWith(
                "doc.section:docs/guides/g.md#heading doc.section");
    }

    @Test
    void rootSectionHasEmptyHeadingAndHeadingPath() {
        Artifact section = MarkdownTestSupport.extract("docs/guides/plain.md", "just text\n")
                .byId("doc.section:docs/guides/plain.md#_root");
        assertThat(section.fields().get("heading")).isEqualTo("");
        assertThat(section.fields().get("headingPath")).isEqualTo("");
        assertThat(section.fields().get("sectionId")).isEqualTo("#_root");
    }

    @Test
    void everySectionOfAFileSharesTheFilesTrustLabels() {
        String src = "---\ntype: adr\nstatus: accepted\n---\n# Decision\n\n## Context\n\nbody\n";
        MarkdownTestSupport.Extracted r = MarkdownTestSupport.extract("docs/adr/x.md", src);
        for (Artifact a : r.artifacts()) {
            assertThat(a.fields().get("docKind")).as(a.id()).isEqualTo("adr");
            assertThat(a.fields().get("docStatus")).as(a.id()).isEqualTo("accepted");
            assertThat(a.fields().get("docTrust")).as(a.id()).isEqualTo("DECIDED");
        }
    }

    @SuppressWarnings("unchecked")
    @Test
    void sectionsShareTheFilesDateAndTags() {
        String src = "---\ntype: guide\ndate: 2026-06-08\ntags: [a, b]\n---\n# H1\n\n## H2\n\nbody\n";
        MarkdownTestSupport.Extracted r = MarkdownTestSupport.extract("docs/guides/g.md", src);
        for (Artifact a : r.artifacts()) {
            assertThat(a.fields().get("docDate")).as(a.id()).isEqualTo("2026-06-08");
            assertThat((List<String>) a.fields().get("docTags")).as(a.id()).contains("a", "b");
        }
    }

    @Test
    void everyArtifactCarriesExactlyOneEvidenceWithMarkdownProducer() {
        MarkdownTestSupport.Extracted r = MarkdownTestSupport.extract("docs/guides/g.md",
                "# A\n\n## B\n\nbody\n");
        for (Artifact a : r.artifacts()) {
            assertThat(a.evidence()).hasSize(1);
            assertThat(a.evidence().get(0).producer()).isEqualTo("markdown");
            assertThat(a.evidence().get(0).sourcePath()).isEqualTo("docs/guides/g.md");
            assertThat(a.evidence().get(0).lineStart()).isGreaterThanOrEqualTo(1);
        }
    }

    @Test
    void preambleSectionHasEmptyHeadingButOwnSectionId() {
        Artifact section = MarkdownTestSupport.extract("docs/guides/pre.md",
                "intro before headings\n\n# First\n\nbody\n").byId("doc.section:docs/guides/pre.md#_preamble");
        assertThat(section.fields().get("heading")).isEqualTo("");
        assertThat(section.fields().get("sectionId")).isEqualTo("#_preamble");
        assertThat(section.fields().get("lineApproximate")).isEqualTo(true);
    }
}
