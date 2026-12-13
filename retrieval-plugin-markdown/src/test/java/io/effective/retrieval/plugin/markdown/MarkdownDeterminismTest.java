package io.effective.retrieval.plugin.markdown;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * T051 (SC-009) — re-extracting + re-linking the same fixture set TWICE yields byte-identical artifact
 * ids, link ids, slugs, ordering, searchableText, and diagnostic codes.
 */
class MarkdownDeterminismTest {

    private static Map<String, String> matrixFiles() {
        Map<String, String> files = new LinkedHashMap<>();
        files.put("README.md", "# Project\n\noverview with `org.example.Foo`\n");
        files.put("docs/adr/0035.md",
                "---\ntype: adr\nsuperseded_by: docs/adr/0042.md\n---\n# Old\n\nbody\n");
        files.put("docs/adr/0042.md", "---\ntype: adr\nstatus: accepted\n---\n# New\n\nbody\n");
        files.put("docs/guides/dupes.md", "## Setup\n\na\n\n## Setup\n\nb\n");
        files.put("docs/guides/na.md", "## 日本語\n\nja\n\n## 中文\n\nzh\n");
        return files;
    }

    @Test
    void reExtractionIsByteIdentical() {
        MarkdownConfig config = MarkdownConfig.defaults(List.of(), false, false);
        MarkdownTestSupport.Extracted first = MarkdownTestSupport.extractAll(config, matrixFiles());
        MarkdownTestSupport.Extracted second = MarkdownTestSupport.extractAll(config, matrixFiles());

        assertThat(idsAndText(second.artifacts())).isEqualTo(idsAndText(first.artifacts()));
        assertThat(second.codes()).isEqualTo(first.codes());

        List<Diagnostic> ld1 = new java.util.ArrayList<>();
        List<Diagnostic> ld2 = new java.util.ArrayList<>();
        List<Link> links1 = MarkdownTestSupport.allLinks(first.artifacts(), ld1);
        List<Link> links2 = MarkdownTestSupport.allLinks(second.artifacts(), ld2);
        assertThat(links2.stream().map(Link::id).toList())
                .isEqualTo(links1.stream().map(Link::id).toList());
        assertThat(ld2.stream().map(Diagnostic::code).toList())
                .isEqualTo(ld1.stream().map(Diagnostic::code).toList());
    }

    @Test
    void crlfAndLfProduceIdenticalArtifactsExceptRelpath() {
        String lf = "# Title\n\nintro `org.example.Foo`\n\n## Setup\n\nbody\n";
        String crlf = lf.replace("\n", "\r\n");
        MarkdownTestSupport.Extracted lfR = MarkdownTestSupport.extract("docs/guides/lf.md", lf);
        MarkdownTestSupport.Extracted crlfR = MarkdownTestSupport.extract("docs/guides/crlf.md", crlf);
        // Same slugs, same heading fields, same bodies, same searchableText suffix (after the relpath).
        Artifact lfSetup = lfR.byId("doc.section:docs/guides/lf.md#setup");
        Artifact crlfSetup = crlfR.byId("doc.section:docs/guides/crlf.md#setup");
        assertThat(crlfSetup.fields().get("heading")).isEqualTo(lfSetup.fields().get("heading"));
        assertThat(crlfSetup.fields().get("docBody")).isEqualTo(lfSetup.fields().get("docBody"));
        assertThat(crlfSetup.fields().get("codeRefs")).isEqualTo(lfSetup.fields().get("codeRefs"));
        assertThat(crlfSetup.evidence().get(0).lineStart())
                .isEqualTo(lfSetup.evidence().get(0).lineStart());
    }

    @Test
    void determinismHoldsWithProfileRulesApplied() {
        DocRule rule = new DocRule("docs/legacy/**",
                new io.effective.retrieval.core.api.plugin.sdk.AntPathMatcher("docs/legacy/**"),
                DocKind.GUIDE, DocStatus.ARCHIVED, false, null, false);
        MarkdownConfig config = MarkdownConfig.defaults(List.of(rule), true, false);
        Map<String, String> files = new LinkedHashMap<>();
        files.put("docs/legacy/old.md", "# Old\n\nbody\n");
        files.put("docs/guides/new.md", "# New\n\nbody\n");
        MarkdownTestSupport.Extracted a = MarkdownTestSupport.extractAll(config, files);
        MarkdownTestSupport.Extracted b = MarkdownTestSupport.extractAll(config, files);
        assertThat(idsAndText(b.artifacts())).isEqualTo(idsAndText(a.artifacts()));
    }

    @Test
    void diagnosticSetIsByteIdenticalAcrossReExtraction() {
        MarkdownConfig config = MarkdownConfig.defaults(List.of(), false, false);
        MarkdownTestSupport.Extracted a = MarkdownTestSupport.extractAll(config, matrixFiles());
        MarkdownTestSupport.Extracted b = MarkdownTestSupport.extractAll(config, matrixFiles());
        assertThat(b.codes()).isEqualTo(a.codes());
    }

    @Test
    void fieldOrderingWithinArtifactsIsStable() {
        MarkdownConfig config = MarkdownConfig.defaults(List.of(), false, false);
        MarkdownTestSupport.Extracted a = MarkdownTestSupport.extractAll(config, matrixFiles());
        MarkdownTestSupport.Extracted b = MarkdownTestSupport.extractAll(config, matrixFiles());
        // The fields map keys appear in the same order (LinkedHashMap insertion order is deterministic).
        for (int i = 0; i < a.artifacts().size(); i++) {
            assertThat(b.artifacts().get(i).fields().keySet().toString())
                    .isEqualTo(a.artifacts().get(i).fields().keySet().toString());
        }
    }

    private static List<String> idsAndText(List<Artifact> artifacts) {
        return artifacts.stream().map(a -> a.id() + "|" + a.searchableText()).toList();
    }
}
