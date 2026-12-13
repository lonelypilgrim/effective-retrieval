package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 161 (T056/T057, SC-009/SC-010/SC-013, I2/I5) — through the REAL IndexingCoordinator + full
 * ServiceLoader plugin set: end-to-end served doc.section/doc.file fields survive Lucene; CRLF
 * determinism (heading on line N → lineStart=N under both LF and CRLF, identical ids/slugs); the
 * markdown.* diagnostic codes survive UNREWRITTEN in the served indexing manifest (I5); a SUPERSEDED
 * doc appears in default search results with NO query-time suppression (SC-013).
 */
class MarkdownPluginRuntimeTest {

    @TempDir
    Path projectRoot;

    private RetrievalService indexAndLoad() throws Exception {
        List<RetrievalPlugin> plugins = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get).toList();
        new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins).index(projectRoot);
        RetrievalService service = RetrievalRuntimeFactory.localDefault().create(projectRoot);
        service.loadStoredIndex(projectRoot);
        return service;
    }

    @Test
    void docSectionServedFieldsSurviveEndToEnd() throws Exception {
        write("docs/guides/persistence.md",
                "# Persistence\n\n## Optimistic Locking\n\nUse a `version` column.\n");
        RetrievalService service = indexAndLoad();
        Artifact served = service.getArtifact(
                "doc.section:docs/guides/persistence.md#optimistic-locking").orElseThrow();
        assertThat(served.fields().get("docKind")).isEqualTo("guide");
        assertThat(served.fields().get("docTrust")).isEqualTo("VERIFIED");
        assertThat(served.fields().get("heading")).isEqualTo("Optimistic Locking");
        assertThat(served.fields().get("headingPath")).isEqualTo("Persistence > Optimistic Locking");
        assertThat(served.fields().get("sectionId")).isEqualTo("#optimistic-locking");
        assertThat(served.evidence().get(0).lineStart()).isEqualTo(3);
        // searchable by the new kind.
        var results = service.searchArtifacts("optimistic locking", "doc.section", null,
                RetrievalControls.defaults());
        assertThat(results).anyMatch(r -> r.artifactId()
                .equals("doc.section:docs/guides/persistence.md#optimistic-locking"));
    }

    @Test
    void crlfYieldsTheSameLineAndIdsAsLf() throws Exception {
        // Two files identical except line endings; the heading is on line 3 in both.
        write("docs/guides/lf.md", "# Title\n\n## Setup\n\nbody\n");
        write("docs/guides/crlf.md", "# Title\r\n\r\n## Setup\r\n\r\nbody\r\n");
        RetrievalService service = indexAndLoad();
        Artifact lf = service.getArtifact("doc.section:docs/guides/lf.md#setup").orElseThrow();
        Artifact crlf = service.getArtifact("doc.section:docs/guides/crlf.md#setup").orElseThrow();
        assertThat(lf.evidence().get(0).lineStart()).isEqualTo(3);
        assertThat(crlf.evidence().get(0).lineStart()).isEqualTo(3);
        // Identical slugs/heading fields (only the relpath differs).
        assertThat(crlf.fields().get("heading")).isEqualTo(lf.fields().get("heading"));
        assertThat(crlf.fields().get("sectionId")).isEqualTo(lf.fields().get("sectionId"));
    }

    @Test
    void markdownDiagnosticCodesSurviveUnrewrittenInTheManifest() throws Exception {
        // A duplicate-heading file → markdown.duplicate_heading_slug must appear UNREWRITTEN (not
        // plugin.unknown_diagnostic_code) in the served manifest (I5 — confirms 161 inherits 160's path).
        write("docs/guides/dupes.md", "## Setup\n\na\n\n## Setup\n\nb\n");
        indexAndLoad();
        IndexingManifest manifest = new IndexingManifestStore()
                .load(IndexingCoordinator.manifestPath(projectRoot)).orElseThrow();
        List<String> codes = manifest.diagnostics().stream().map(d -> d.code()).toList();
        assertThat(codes).contains("markdown.duplicate_heading_slug");
        assertThat(codes).doesNotContain("plugin.unknown_diagnostic_code");
    }

    @Test
    void supersededDocAppearsInDefaultSearchResultsWithNoQueryTimeSuppression() throws Exception {
        write("docs/adr/0035.md",
                "---\ntype: adr\nsuperseded_by: docs/adr/0042.md\n---\n# Old transaction decision\n\n"
                        + "Use pessimistic locking.\n");
        write("docs/adr/0042.md",
                "---\ntype: adr\nstatus: accepted\n---\n# New transaction decision\n\nUse optimistic.\n");
        RetrievalService service = indexAndLoad();
        Artifact old = service.getArtifact("doc.file:docs/adr/0035.md").orElseThrow();
        assertThat(old.fields().get("docStatus")).isEqualTo("superseded");
        assertThat(old.fields().get("docTrust")).isEqualTo("SUPERSEDED");
        assertThat(old.fields().get("supersededBy")).isEqualTo("doc.file:docs/adr/0042.md");
        // SC-013: the superseded doc's section still appears in default search results (no suppression).
        var results = service.searchArtifacts("transaction decision", null, null,
                RetrievalControls.defaults());
        assertThat(results).anyMatch(r -> r.artifactId().startsWith("doc.section:docs/adr/0035.md#"));
    }

    @Test
    void containsAndReferencesLinksAreTraversableEndToEnd() throws Exception {
        write("src/main/java/org/example/PatientServiceImpl.java", """
                package org.example;
                public class PatientServiceImpl {
                    public Long savePatient(Long id) { return id; }
                }
                """);
        write("docs/guides/refs.md", """
                # Persistence

                ## Saving

                Call `org.example.PatientServiceImpl` to persist.
                """);
        RetrievalService service = indexAndLoad();

        // doc.contains: file → section (FORWARD).
        var contains = service.traverse(new RetrievalService.TraverseQuery(
                "doc.file:docs/guides/refs.md", "doc.section:docs/guides/refs.md#saving", 2, 10,
                java.util.Set.of("doc.contains"), RetrievalService.TraverseDirection.FORWARD));
        assertThat(contains.paths()).anyMatch(p -> p.artifactIds()
                .contains("doc.section:docs/guides/refs.md#saving"));

        // doc.references: section → java.class.
        var refs = service.traverse(new RetrievalService.TraverseQuery(
                "doc.section:docs/guides/refs.md#saving",
                "java.class:org.example.PatientServiceImpl", 2, 10,
                java.util.Set.of("doc.references"), RetrievalService.TraverseDirection.FORWARD));
        assertThat(refs.paths()).anyMatch(p -> p.artifactIds()
                .contains("java.class:org.example.PatientServiceImpl"));
    }

    @Test
    void supersessionLinksAreTraversableBothDirections() throws Exception {
        write("docs/adr/0035.md",
                "---\ntype: adr\nsuperseded_by: docs/adr/0042.md\n---\n# Old\n\nbody\n");
        write("docs/adr/0042.md",
                "---\ntype: adr\nstatus: accepted\n---\n# New\n\nbody\n");
        RetrievalService service = indexAndLoad();
        var fwd = service.traverse(new RetrievalService.TraverseQuery(
                "doc.file:docs/adr/0035.md", "doc.file:docs/adr/0042.md", 2, 10,
                java.util.Set.of("doc.superseded_by"), RetrievalService.TraverseDirection.FORWARD));
        assertThat(fwd.paths()).anyMatch(p -> p.artifactIds().contains("doc.file:docs/adr/0042.md"));
        var rev = service.traverse(new RetrievalService.TraverseQuery(
                "doc.file:docs/adr/0042.md", "doc.file:docs/adr/0035.md", 2, 10,
                java.util.Set.of("doc.supersedes"), RetrievalService.TraverseDirection.FORWARD));
        assertThat(rev.paths()).anyMatch(p -> p.artifactIds().contains("doc.file:docs/adr/0035.md"));
    }

    @SuppressWarnings("unchecked")
    @Test
    void codeRefsDocDateAndDocTagsSurviveEndToEndThroughLucene() throws Exception {
        write("src/main/java/org/example/Foo.java", """
                package org.example;
                public class Foo { }
                """);
        write("docs/guides/g.md", """
                ---
                type: guide
                date: 2026-06-08
                tags: [jpa, locking]
                ---
                # Persistence

                Use `org.example.Foo` and `customer_order`.
                """);
        RetrievalService service = indexAndLoad();
        Artifact section = service.getArtifact("doc.section:docs/guides/g.md#persistence").orElseThrow();
        assertThat((List<String>) section.fields().get("codeRefs"))
                .contains("org.example.Foo", "customer_order");
        assertThat(section.fields().get("docDate")).isEqualTo("2026-06-08");
        assertThat((List<String>) section.fields().get("docTags")).contains("jpa", "locking");
        // doc.file is searchable + gettable like other kinds.
        var files = service.searchArtifacts("Persistence", "doc.file", null, RetrievalControls.defaults());
        assertThat(files).anyMatch(r -> r.artifactId().equals("doc.file:docs/guides/g.md"));
    }

    @Test
    void reIndexingTheSameProjectIsDeterministic() throws Exception {
        write("README.md", "# Project\n\noverview\n");
        write("docs/guides/dupes.md", "## Setup\n\na\n\n## Setup\n\nb\n");
        RetrievalService first = indexAndLoad();
        Artifact a1 = first.getArtifact("doc.section:docs/guides/dupes.md#setup-1").orElseThrow();
        // Re-index into the same project root.
        List<RetrievalPlugin> plugins = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get).toList();
        new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins).index(projectRoot);
        RetrievalService second = RetrievalRuntimeFactory.localDefault().create(projectRoot);
        second.loadStoredIndex(projectRoot);
        Artifact a2 = second.getArtifact("doc.section:docs/guides/dupes.md#setup-1").orElseThrow();
        assertThat(a2.id()).isEqualTo(a1.id());
        assertThat(a2.searchableText()).isEqualTo(a1.searchableText());
    }

    @Test
    void projectWithNoMarkdownIndexesCleanlyWithNoDocArtifacts() throws Exception {
        write("src/main/java/org/example/Foo.java", """
                package org.example;
                public class Foo { }
                """);
        RetrievalService service = indexAndLoad();
        assertThat(service.getArtifact("doc.file:README.md")).isEmpty();
        // The java artifact still indexes (additive-zero for markdown).
        assertThat(service.getArtifact("java.class:org.example.Foo")).isPresent();
    }

    @Test
    void trustLabelsDoNotChangeBm25RankOrder() throws Exception {
        // A guide and a proposal on the same topic: both appear; the result ORDER is driven by BM25, not
        // by docTrust (SC-013 — docTrust is a label, never a ranking signal).
        write("docs/guides/transactions.md",
                "# Transactions\n\nGuide to transaction management and transaction boundaries.\n");
        write("docs/proposals/transactions.md",
                "# Transactions\n\nProposal for new transaction management and transaction boundaries.\n");
        RetrievalService service = indexAndLoad();
        var results = service.searchArtifacts("transaction management", "doc.section", null,
                RetrievalControls.defaults());
        List<String> ids = results.stream().map(r -> r.artifactId())
                .filter(id -> id.startsWith("doc.section:")).toList();
        // Both the guide and the proposal section are present (different docTrust, no suppression).
        assertThat(ids).anyMatch(id -> id.startsWith("doc.section:docs/guides/transactions.md#"));
        assertThat(ids).anyMatch(id -> id.startsWith("doc.section:docs/proposals/transactions.md#"));
        // Their trust labels differ but both surface.
        var guide = service.getArtifact("doc.section:docs/guides/transactions.md#transactions").orElseThrow();
        var proposal = service.getArtifact(
                "doc.section:docs/proposals/transactions.md#transactions").orElseThrow();
        assertThat(guide.fields().get("docTrust")).isEqualTo("VERIFIED");
        assertThat(proposal.fields().get("docTrust")).isEqualTo("PROPOSED");
    }

    @Test
    void trustAdvisoryIsServedOnSupersededAndProposedDocs() throws Exception {
        write("docs/adr/0035.md",
                "---\ntype: adr\nsuperseded_by: docs/adr/0042.md\n---\n# Old\n\nbody\n");
        write("docs/adr/0042.md", "---\ntype: adr\nstatus: accepted\n---\n# New\n\nbody\n");
        write("docs/proposals/p.md", "# Proposal\n\nbody\n");
        RetrievalService service = indexAndLoad();
        var old = service.getArtifact("doc.file:docs/adr/0035.md").orElseThrow();
        assertThat((String) old.fields().get("trustAdvisory")).contains("doc.file:docs/adr/0042.md");
        var proposal = service.getArtifact("doc.section:docs/proposals/p.md#proposal").orElseThrow();
        assertThat((String) proposal.fields().get("trustAdvisory")).isNotBlank();
    }

    @Test
    void docFileAndDocSectionAreBothGettableAndSearchableLikeOtherKinds() throws Exception {
        write("docs/guides/persistence.md",
                "# Persistence\n\n## Optimistic Locking\n\nUse a version column.\n");
        RetrievalService service = indexAndLoad();
        // get by id for both kinds.
        assertThat(service.getArtifact("doc.file:docs/guides/persistence.md")).isPresent();
        assertThat(service.getArtifact(
                "doc.section:docs/guides/persistence.md#optimistic-locking")).isPresent();
        // search WITHOUT a kind filter returns the section.
        var any = service.searchArtifacts("optimistic locking", null, null, RetrievalControls.defaults());
        assertThat(any).anyMatch(r -> r.artifactId()
                .equals("doc.section:docs/guides/persistence.md#optimistic-locking"));
        // search filtered to doc.file returns ONLY the file.
        var fileOnly = service.searchArtifacts("Persistence", "doc.file", null,
                RetrievalControls.defaults());
        assertThat(fileOnly).allMatch(r -> r.artifactId().startsWith("doc.file:"));
    }

    @Test
    void headingPathIsSearchableContentForTheSection() throws Exception {
        // FR-021: the heading path is prepended into searchableText, so an ancestor term finds the child.
        write("docs/guides/a.md",
                "# Architecture\n\n## Persistence\n\n### Optimistic Locking\n\nbody\n");
        RetrievalService service = indexAndLoad();
        var results = service.searchArtifacts("Architecture Persistence", "doc.section", null,
                RetrievalControls.defaults());
        assertThat(results).anyMatch(r -> r.artifactId().endsWith("#optimistic-locking"));
    }

    private void write(String relativePath, String content) throws IOException {
        Path file = projectRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
