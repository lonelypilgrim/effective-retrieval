package io.effective.retrieval.plugin.markdown;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * T033 (FR-019/FR-020, SC-006) — resolved supersession (status/trust/supersededBy + EXACT
 * doc.superseded_by + reverse doc.supersedes + trustAdvisory by stable code + supersededBy contains),
 * and dangling supersession (status set, no link, markdown.supersession_unresolved).
 */
class SupersessionLinkerTest {

    @Test
    void resolvedSupersessionMintsBothLinksAndStampsTrust() {
        String old = "---\ntype: adr\nsuperseded_by: docs/adr/0042.md\n---\n# Old\n\nbody\n";
        String repl = "---\ntype: adr\nstatus: accepted\n---\n# New\n\nbody\n";
        MarkdownTestSupport.Extracted r = MarkdownTestSupport.extractAll(
                MarkdownConfig.defaults(List.of(), false, false),
                new java.util.LinkedHashMap<>(Map.of(
                        "docs/adr/0035.md", old,
                        "docs/adr/0042.md", repl)));

        Artifact oldFile = r.byId("doc.file:docs/adr/0035.md");
        assertThat(oldFile.fields().get("docStatus")).isEqualTo("superseded");
        assertThat(oldFile.fields().get("docTrust")).isEqualTo("SUPERSEDED");
        assertThat(oldFile.fields().get("supersededBy")).isEqualTo("doc.file:docs/adr/0042.md");
        // trustAdvisory by stable code + contains-check on the supersededBy id (not full-string equality).
        String advisory = (String) oldFile.fields().get("trustAdvisory");
        assertThat(advisory).isEqualTo(
                TrustAdvisory.SUPERSEDED.render("doc.file:docs/adr/0042.md"));
        assertThat(advisory).contains("doc.file:docs/adr/0042.md");

        List<Diagnostic> diags = new ArrayList<>();
        List<Link> links = SupersessionLinker.extract(r.artifacts(), diags::add);
        Link supersededBy = links.stream().filter(l -> l.type().equals("doc.superseded_by"))
                .findFirst().orElseThrow();
        assertThat(supersededBy.sourceId()).isEqualTo("doc.file:docs/adr/0035.md");
        assertThat(supersededBy.targetId()).isEqualTo("doc.file:docs/adr/0042.md");
        assertThat(supersededBy.confidence()).isEqualTo(Confidence.EXACT);
        Link supersedes = links.stream().filter(l -> l.type().equals("doc.supersedes"))
                .findFirst().orElseThrow();
        assertThat(supersedes.sourceId()).isEqualTo("doc.file:docs/adr/0042.md");
        assertThat(supersedes.targetId()).isEqualTo("doc.file:docs/adr/0035.md");
        assertThat(diags).isEmpty();
    }

    @Test
    void danglingSupersessionSetsStatusButEmitsNoLink() {
        String old = "---\ntype: adr\nsuperseded_by: docs/adr/9999-missing.md\n---\n# Old\n\nbody\n";
        MarkdownTestSupport.Extracted r = MarkdownTestSupport.extract("docs/adr/0050.md", old);
        Artifact oldFile = r.byId("doc.file:docs/adr/0050.md");
        assertThat(oldFile.fields().get("docStatus")).isEqualTo("superseded");
        assertThat(oldFile.fields().get("docTrust")).isEqualTo("SUPERSEDED");

        List<Diagnostic> diags = new ArrayList<>();
        List<Link> links = SupersessionLinker.extract(r.artifacts(), diags::add);
        assertThat(links).isEmpty();
        assertThat(diags).extracting(Diagnostic::code)
                .containsExactly("markdown.supersession_unresolved");
    }

    @Test
    void reverseSupersedesLinkIsAnchoredAtTheReplacementPath() {
        String old = "---\ntype: adr\nsuperseded_by: docs/adr/0042.md\n---\n# Old\n\nbody\n";
        String repl = "---\ntype: adr\nstatus: accepted\n---\n# New\n\nbody\n";
        MarkdownTestSupport.Extracted r = MarkdownTestSupport.extractAll(
                MarkdownConfig.defaults(List.of(), false, false),
                new java.util.LinkedHashMap<>(Map.of(
                        "docs/adr/0035.md", old, "docs/adr/0042.md", repl)));
        List<Diagnostic> diags = new ArrayList<>();
        Link supersedes = SupersessionLinker.extract(r.artifacts(), diags::add).stream()
                .filter(l -> l.type().equals("doc.supersedes")).findFirst().orElseThrow();
        assertThat(supersedes.evidence().get(0).sourcePath()).isEqualTo("docs/adr/0042.md");
        assertThat(supersedes.evidence().get(0).confidence()).isEqualTo(Confidence.EXACT);
    }

    /**
     * Feature 338 (FR-005a) — the reverse doc.supersedes link anchors at the REPLACEMENT's path with
     * a hardcoded (1, 1); no line in that document was ever located, so it must say FILE_LEVEL. The
     * forward doc.superseded_by link, whose line comes from the source artifact, stays EXACT_LINE.
     */
    @Test
    void reverseSupersedesEvidenceDeclaresFileLevelWhileTheForwardLinkStaysLineLevel() {
        Map<String, String> files = new java.util.LinkedHashMap<>();
        files.put("docs/adr/0035.md", "---\ntype: adr\nsuperseded_by: docs/adr/0042.md\n---\n# A\n\nx\n");
        files.put("docs/adr/0042.md", "---\ntype: adr\nstatus: accepted\n---\n# B\n\ny\n");
        MarkdownTestSupport.Extracted r = MarkdownTestSupport.extractAll(
                MarkdownConfig.defaults(List.of(), false, false), files);
        List<Diagnostic> diags = new ArrayList<>();
        List<Link> links = SupersessionLinker.extract(r.artifacts(), diags::add);

        Evidence reverse = links.stream().filter(l -> l.type().equals("doc.supersedes"))
                .findFirst().orElseThrow().evidence().get(0);
        assertThat(reverse.sourcePath()).isEqualTo("docs/adr/0042.md");
        assertThat(reverse.lineStart()).isEqualTo(1);
        assertThat(reverse.lineEnd()).isEqualTo(1);
        assertThat(reverse.precision()).isEqualTo(EvidencePrecision.FILE_LEVEL);
        assertThat(reverse.precision()).isNotEqualTo(EvidencePrecision.EXACT_RANGE);
        assertThat(reverse.precision()).isNotEqualTo(EvidencePrecision.EXACT_LINE);

        Evidence forward = links.stream().filter(l -> l.type().equals("doc.superseded_by"))
                .findFirst().orElseThrow().evidence().get(0);
        assertThat(forward.precision()).isEqualTo(EvidencePrecision.EXACT_LINE);
    }

    @Test
    void aFileWithNoSupersededByEmitsNoSupersessionLink() {
        MarkdownTestSupport.Extracted r = MarkdownTestSupport.extract("docs/adr/x.md",
                "---\ntype: adr\nstatus: accepted\n---\n# H\n\nbody\n");
        List<Diagnostic> diags = new ArrayList<>();
        assertThat(SupersessionLinker.extract(r.artifacts(), diags::add)).isEmpty();
        assertThat(diags).isEmpty();
    }

    @Test
    void supersededByLinkIsIdSortedDeterministic() {
        Map<String, String> files = new java.util.LinkedHashMap<>();
        files.put("docs/adr/0001.md", "---\ntype: adr\nsuperseded_by: docs/adr/0002.md\n---\n# A\n\nx\n");
        files.put("docs/adr/0002.md", "---\ntype: adr\nstatus: accepted\n---\n# B\n\ny\n");
        files.put("docs/adr/0003.md", "---\ntype: adr\nsuperseded_by: docs/adr/0002.md\n---\n# C\n\nz\n");
        MarkdownTestSupport.Extracted r = MarkdownTestSupport.extractAll(
                MarkdownConfig.defaults(List.of(), false, false), files);
        List<Diagnostic> diags = new ArrayList<>();
        List<Link> links = SupersessionLinker.extract(r.artifacts(), diags::add);
        assertThat(links).extracting(Link::id).isSorted();
    }

    @Test
    void multipleDocsSupersededByTheSameReplacementEachGetTheirOwnLinks() {
        Map<String, String> files = new java.util.LinkedHashMap<>();
        files.put("docs/adr/0001.md", "---\ntype: adr\nsuperseded_by: docs/adr/0099.md\n---\n# A\n\nx\n");
        files.put("docs/adr/0002.md", "---\ntype: adr\nsuperseded_by: docs/adr/0099.md\n---\n# B\n\ny\n");
        files.put("docs/adr/0099.md", "---\ntype: adr\nstatus: accepted\n---\n# Z\n\nz\n");
        MarkdownTestSupport.Extracted r = MarkdownTestSupport.extractAll(
                MarkdownConfig.defaults(List.of(), false, false), files);
        List<Diagnostic> diags = new ArrayList<>();
        List<Link> links = SupersessionLinker.extract(r.artifacts(), diags::add);
        assertThat(links).filteredOn(l -> l.type().equals("doc.superseded_by")).hasSize(2);
        assertThat(links).filteredOn(l -> l.type().equals("doc.supersedes")).hasSize(2);
        assertThat(diags).isEmpty();
    }

    @Test
    void supersededByLinkConfidenceAndProducerAreCorrect() {
        Map<String, String> files = new java.util.LinkedHashMap<>();
        files.put("docs/adr/0035.md", "---\ntype: adr\nsuperseded_by: docs/adr/0042.md\n---\n# A\n\nx\n");
        files.put("docs/adr/0042.md", "---\ntype: adr\nstatus: accepted\n---\n# B\n\ny\n");
        MarkdownTestSupport.Extracted r = MarkdownTestSupport.extractAll(
                MarkdownConfig.defaults(List.of(), false, false), files);
        List<Diagnostic> diags = new ArrayList<>();
        Link link = SupersessionLinker.extract(r.artifacts(), diags::add).stream()
                .filter(l -> l.type().equals("doc.superseded_by")).findFirst().orElseThrow();
        assertThat(link.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(link.producer()).isEqualTo("markdown");
        assertThat(link.id()).isEqualTo(
                "doc.file:docs/adr/0035.md:doc.superseded_by:doc.file:docs/adr/0042.md");
    }

    @Test
    void onlyDocFileArtifactsAreSupersessionSources() {
        // A doc.section carrying a supersededBy field is NOT a supersession source (only doc.file is).
        Artifact section = JavaFixtures.docSection("doc.section:docs/adr/0035.md#h", List.of());
        Artifact target = JavaFixtures.docFile("doc.file:docs/adr/0042.md");
        List<Diagnostic> diags = new ArrayList<>();
        assertThat(SupersessionLinker.extract(List.of(section, target), diags::add)).isEmpty();
    }

    @Test
    void proposedDocCarriesAnExploratoryAdvisory() {
        String src = "---\ntype: proposal\n---\n# New cache\n\nbody\n";
        Artifact section = MarkdownTestSupport.extract("docs/proposals/new-cache.md", src)
                .byId("doc.section:docs/proposals/new-cache.md#new-cache");
        assertThat(section.fields().get("docTrust")).isEqualTo("PROPOSED");
        assertThat(section.fields().get("trustAdvisory"))
                .isEqualTo(TrustAdvisory.PROPOSED.render(null));
    }
}
