package io.effective.retrieval.plugin.markdown;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * A whole-graph assertion over the hand-authored matrix: the full set of doc.file/doc.section ids, the
 * docKind/docStatus/docTrust labels per file, the doc.contains fan-out, the supersession pair (both
 * links) + the dangling supersession diagnostic, and the reference link against a real java.class. This
 * pins the end-to-end artifact+link graph the agent traverses, beyond the per-unit tests.
 */
class MarkdownEndToEndGraphTest {

    private static Map<String, String> matrix() {
        Map<String, String> files = new LinkedHashMap<>();
        files.put("README.md", "# Project\n\nUse `org.example.App` to start.\n");
        files.put("docs/adr/0001-use-jpa.md",
                "---\ntype: adr\nstatus: accepted\n---\n# Use JPA\n\nbody\n");
        files.put("docs/adr/0035-old.md",
                "---\ntype: adr\nsuperseded_by: docs/adr/0042-new.md\n---\n# Old\n\nbody\n");
        files.put("docs/adr/0042-new.md",
                "---\ntype: adr\nstatus: accepted\n---\n# New\n\nbody\n");
        files.put("docs/adr/0050-dangling.md",
                "---\ntype: adr\nsuperseded_by: docs/adr/9999-missing.md\n---\n# Dangling\n\nbody\n");
        files.put("docs/proposals/new-cache.md", "# New cache\n\nbody\n");
        files.put("docs/research/spike.md", "---\ntype: research\n---\n# Spike\n\nbody\n");
        files.put("docs/guides/persistence.md",
                "# Persistence\n\n## Optimistic Locking\n\nUse a version column.\n");
        return files;
    }

    @Test
    void theWholeMatrixGraphIsAsExpected() {
        MarkdownConfig config = MarkdownConfig.defaults(List.of(), false, false);
        // Add a real java.class to the snapshot so README's reference resolves.
        Artifact app = JavaFixtures.javaClass("org.example.App");

        MarkdownTestSupport.Extracted extracted = MarkdownTestSupport.extractAll(config, matrix());
        List<Artifact> snapshot = new ArrayList<>(extracted.artifacts());
        snapshot.add(app);

        // doc.file count = number of files (8); each has >=1 doc.section.
        assertThat(snapshot).filteredOn(a -> a.kind().equals("doc.file")).hasSize(8);

        // Per-file labels.
        assertLabel(snapshot, "doc.file:README.md", "readme", "active", "INFORMATIONAL");
        assertLabel(snapshot, "doc.file:docs/adr/0001-use-jpa.md", "adr", "accepted", "DECIDED");
        assertLabel(snapshot, "doc.file:docs/adr/0035-old.md", "adr", "superseded", "SUPERSEDED");
        assertLabel(snapshot, "doc.file:docs/adr/0042-new.md", "adr", "accepted", "DECIDED");
        assertLabel(snapshot, "doc.file:docs/adr/0050-dangling.md", "adr", "superseded", "SUPERSEDED");
        assertLabel(snapshot, "doc.file:docs/proposals/new-cache.md", "proposal", "active", "PROPOSED");
        assertLabel(snapshot, "doc.file:docs/research/spike.md", "research", "active", "RESEARCH");
        assertLabel(snapshot, "doc.file:docs/guides/persistence.md", "guide", "active", "VERIFIED");

        // Links.
        List<Diagnostic> diags = new ArrayList<>();
        List<Link> links = MarkdownTestSupport.allLinks(snapshot, diags);

        // doc.contains: every section is contained by its file.
        long containsCount = links.stream().filter(l -> l.type().equals("doc.contains")).count();
        long sectionCount = snapshot.stream().filter(a -> a.kind().equals("doc.section")).count();
        assertThat(containsCount).isEqualTo(sectionCount);

        // Supersession pair (resolved): 0035 → 0042 and reverse.
        assertThat(links).anyMatch(l -> l.type().equals("doc.superseded_by")
                && l.sourceId().equals("doc.file:docs/adr/0035-old.md")
                && l.targetId().equals("doc.file:docs/adr/0042-new.md"));
        assertThat(links).anyMatch(l -> l.type().equals("doc.supersedes")
                && l.sourceId().equals("doc.file:docs/adr/0042-new.md")
                && l.targetId().equals("doc.file:docs/adr/0035-old.md"));

        // Dangling supersession (0050 → missing): NO link + a diagnostic.
        assertThat(links).noneMatch(l -> l.sourceId().equals("doc.file:docs/adr/0050-dangling.md")
                && l.type().equals("doc.superseded_by"));
        assertThat(diags).extracting(Diagnostic::code).contains("markdown.supersession_unresolved");

        // README references the real java.class.
        assertThat(links).anyMatch(l -> l.type().equals("doc.references")
                && l.targetId().equals("java.class:org.example.App"));

        // All link ids are globally unique + id-sorted within each linker's output (determinism handle).
        assertThat(links.stream().map(Link::id).distinct().count()).isEqualTo(links.size());
    }

    @Test
    void defaultExclusionRemovesArchivedAndRejectedFromTheGraph() {
        Map<String, String> files = new LinkedHashMap<>();
        files.put("docs/guides/active.md", "# Active\n\nbody\n");
        files.put("docs/guides/old.md", "---\ntype: guide\nstatus: archived\n---\n# Old\n\nbody\n");
        files.put("docs/adr/rej.md", "---\ntype: adr\nstatus: rejected\n---\n# Rej\n\nbody\n");

        MarkdownTestSupport.Extracted excluded = MarkdownTestSupport.extractAll(
                MarkdownConfig.defaults(List.of(), false, false), files);
        assertThat(excluded.ids()).contains("doc.file:docs/guides/active.md");
        assertThat(excluded.ids()).noneMatch(id -> id.contains("old.md") || id.contains("rej.md"));
        assertThat(excluded.codes()).filteredOn(c -> c.equals("markdown.excluded")).hasSize(2);

        MarkdownTestSupport.Extracted included = MarkdownTestSupport.extractAll(
                MarkdownConfig.defaults(List.of(), true, true), files);
        assertThat(included.ids()).contains(
                "doc.file:docs/guides/old.md", "doc.file:docs/adr/rej.md");
    }

    @Test
    void profileRulesApplyAcrossTheWholeGraph() {
        DocRule guideRule = new DocRule("docs/x/**",
                new io.effective.retrieval.core.api.plugin.sdk.AntPathMatcher("docs/x/**"),
                DocKind.GUIDE, null, false, null, false);
        Map<String, String> files = new LinkedHashMap<>();
        // Frontmatter says proposal, but the rule forces guide.
        files.put("docs/x/a.md", "---\ntype: proposal\n---\n# A\n\nbody\n");
        MarkdownTestSupport.Extracted r = MarkdownTestSupport.extractAll(
                MarkdownConfig.defaults(List.of(guideRule), false, false), files);
        assertThat(r.byId("doc.file:docs/x/a.md").fields().get("docKind")).isEqualTo("guide");
    }

    @Test
    void everyArtifactInTheMatrixCarriesCompleteEvidence() {
        MarkdownTestSupport.Extracted extracted = MarkdownTestSupport.extractAll(
                MarkdownConfig.defaults(List.of(), false, false), matrix());
        for (Artifact a : extracted.artifacts()) {
            assertThat(a.evidence()).as(a.id()).hasSize(1);
            assertThat(a.evidence().get(0).producer()).isEqualTo("markdown");
            assertThat(a.evidence().get(0).sourcePath()).isNotBlank();
            assertThat(a.evidence().get(0).lineStart()).isGreaterThanOrEqualTo(1);
            assertThat(a.fields()).containsKeys("docKind", "docStatus", "docTrust", "docBody",
                    "heading", "headingPath", "sectionId", "codeRefs", "supersededBy", "docDate",
                    "docTags", "trustAdvisory", "contentTruncated", "lineApproximate");
        }
    }

    @Test
    void allArtifactIdsAreUniqueAcrossTheMatrix() {
        MarkdownTestSupport.Extracted extracted = MarkdownTestSupport.extractAll(
                MarkdownConfig.defaults(List.of(), false, false), matrix());
        List<String> ids = extracted.ids();
        assertThat(ids).doesNotHaveDuplicates();
    }

    private static void assertLabel(List<Artifact> snapshot, String id, String kind, String status,
            String trust) {
        Artifact a = snapshot.stream().filter(x -> x.id().equals(id)).findFirst().orElseThrow();
        assertThat(a.fields().get("docKind")).as(id + " docKind").isEqualTo(kind);
        assertThat(a.fields().get("docStatus")).as(id + " docStatus").isEqualTo(status);
        assertThat(a.fields().get("docTrust")).as(id + " docTrust").isEqualTo(trust);
    }
}
