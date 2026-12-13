package io.effective.retrieval.plugin.markdown;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import org.junit.jupiter.api.Test;

/**
 * T031 (edge cases, diagnostics.md) — an unrecognized frontmatter {@code type}/{@code status} is kept
 * as the literal string on the artifact; {@code docTrust} derives conservatively; INFO diagnostics are
 * emitted. Exact stored strings + codes.
 */
class UnknownVocabularyTest {

    @Test
    void unknownKindKeptAsLiteralWithInformationalFloorAndDiagnostic() {
        String src = "---\ntype: videoguide\n---\n# H\n\nbody\n";
        MarkdownTestSupport.Extracted r = MarkdownTestSupport.extract("docs/guides/u.md", src);
        Artifact section = r.byId("doc.section:docs/guides/u.md#h");
        assertThat(section.fields().get("docKind")).isEqualTo("videoguide"); // literal kept
        assertThat(section.fields().get("docTrust")).isEqualTo("INFORMATIONAL"); // conservative floor
        assertThat(r.codes()).contains("markdown.unknown_kind");
    }

    @Test
    void unknownStatusKeptAsLiteralTreatedAsActiveAndDiagnostic() {
        // type:guide + status:wip → kind guide, unknown status folds to active → VERIFIED.
        String src = "---\ntype: guide\nstatus: wip\n---\n# H\n\nbody\n";
        MarkdownTestSupport.Extracted r = MarkdownTestSupport.extract("docs/guides/u.md", src);
        Artifact section = r.byId("doc.section:docs/guides/u.md#h");
        assertThat(section.fields().get("docStatus")).isEqualTo("wip"); // literal kept
        assertThat(section.fields().get("docTrust")).isEqualTo("VERIFIED"); // status treated as active
        assertThat(r.codes()).contains("markdown.unknown_status");
    }

    @Test
    void recognizedVocabularyEmitsNoUnknownDiagnostics() {
        String src = "---\ntype: adr\nstatus: accepted\n---\n# H\n\nbody\n";
        MarkdownTestSupport.Extracted r = MarkdownTestSupport.extract("docs/adr/x.md", src);
        assertThat(r.codes()).doesNotContain("markdown.unknown_kind", "markdown.unknown_status");
    }

    @Test
    void bothUnknownKindAndStatusEmitTwoDiagnostics() {
        String src = "---\ntype: videoguide\nstatus: wip\n---\n# H\n\nbody\n";
        MarkdownTestSupport.Extracted r = MarkdownTestSupport.extract("docs/guides/u.md", src);
        assertThat(r.codes()).contains("markdown.unknown_kind", "markdown.unknown_status");
    }

    @Test
    void unknownKindStillProducesArtifactsWithTheLiteralLabel() {
        String src = "---\ntype: videoguide\n---\n# H\n\nbody\n";
        MarkdownTestSupport.Extracted r = MarkdownTestSupport.extract("docs/guides/u.md", src);
        assertThat(r.byId("doc.file:docs/guides/u.md").fields().get("docKind")).isEqualTo("videoguide");
        assertThat(r.byId("doc.file:docs/guides/u.md").fields().get("docTrust")).isEqualTo("INFORMATIONAL");
    }

    @Test
    void noFrontmatterEmitsNoUnknownDiagnostics() {
        MarkdownTestSupport.Extracted r = MarkdownTestSupport.extract("docs/guides/g.md", "# H\n\nbody\n");
        assertThat(r.codes()).doesNotContain("markdown.unknown_kind", "markdown.unknown_status");
    }
}
