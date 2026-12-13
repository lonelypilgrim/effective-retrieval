package io.effective.retrieval.plugin.markdown;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;
import java.util.function.Consumer;

/**
 * Feature 161 (FR-002/FR-021/FR-022/FR-030) — builds the {@code doc.file} + {@code doc.section}
 * artifacts for one file from its {@link DocSectionChunker.Section} list and {@link DocMetadata}.
 * Block-1 doc-trust fields ({@code docKind}/{@code docStatus}/{@code docTrust}/{@code docBody}/
 * {@code contentTruncated}/{@code lineApproximate}) + Block-2 doc.section fields ({@code heading}/
 * {@code headingPath}/{@code sectionId}/{@code codeRefs}/{@code supersededBy}/{@code docDate}/
 * {@code docTags}/{@code trustAdvisory}); searchableText PREPENDS the heading path; codeRefs = inline
 * backtick spans (trimmed, de-duped, document-ordered, bounded by the reference cap).
 */
final class MarkdownArtifactFactory {

    private final int sectionBodyCharCap;
    private final int fileBodyCharCap;
    private final int referenceCap;

    MarkdownArtifactFactory(int sectionBodyCharCap, int fileBodyCharCap, int referenceCap) {
        this.sectionBodyCharCap = sectionBodyCharCap;
        this.fileBodyCharCap = fileBodyCharCap;
        this.referenceCap = referenceCap;
    }

    /** Result of building one file: the doc.file + its doc.sections. */
    record FileArtifacts(Artifact file, List<Artifact> sections) {
        List<Artifact> all() {
            List<Artifact> out = new ArrayList<>();
            out.add(file);
            out.addAll(sections);
            return out;
        }
    }

    FileArtifacts build(String relativePath, String wholeFileBody,
            List<DocSectionChunker.Section> sections, DocMetadata metadata, Consumer<Diagnostic> sink) {
        String supersededById = metadata.supersededByTargetPath() == null
                ? "" : MarkdownNames.KIND_FILE + ":" + metadata.supersededByTargetPath();
        TrustAdvisory advisory = TrustAdvisory.forTrust(metadata.trust());
        String advisoryText = advisory == null ? "" : advisory.render(
                metadata.trust() == DocTrust.SUPERSEDED && !supersededById.isBlank()
                        ? supersededById : null);

        Artifact file = buildFileArtifact(relativePath, wholeFileBody, metadata, supersededById,
                advisoryText, sink);
        List<Artifact> sectionArtifacts = new ArrayList<>();
        for (DocSectionChunker.Section section : sections) {
            sectionArtifacts.add(buildSectionArtifact(relativePath, section, metadata, supersededById,
                    advisoryText, sink));
        }
        return new FileArtifacts(file, sectionArtifacts);
    }

    private Artifact buildFileArtifact(String relativePath, String wholeFileBody, DocMetadata metadata,
            String supersededById, String advisoryText, Consumer<Diagnostic> sink) {
        String id = MarkdownNames.KIND_FILE + ":" + relativePath;
        MarkdownContentBounds.Bounded body = MarkdownContentBounds.bound(wholeFileBody, fileBodyCharCap);
        if (body.truncated()) {
            sink.accept(contentTruncated(id, relativePath, fileBodyCharCap));
        }
        List<String> tags = metadata.docTags() == null ? List.of() : metadata.docTags();

        Map<String, Object> fields = new LinkedHashMap<>();
        putBlock1(fields, metadata, body.text(), body.truncated(), true);
        // Block 2: a doc.file carries empty heading/headingPath/sectionId/codeRefs.
        fields.put("heading", "");
        fields.put("headingPath", "");
        fields.put("sectionId", "");
        fields.put("codeRefs", List.of());
        fields.put("supersededBy", supersededById);
        fields.put("docDate", metadata.docDate() == null ? "" : metadata.docDate());
        fields.put("docTags", tags);
        fields.put("trustAdvisory", advisoryText);

        StringJoiner searchable = new StringJoiner(" ");
        searchable.add(id).add(MarkdownNames.KIND_FILE).add(relativePath).add(body.text());

        // Feature 338: (1, 1) is a whole-file placeholder, not a one-line span — the fact being
        // recorded is "this file exists", which no line locates. FILE_LEVEL, never EXACT_LINE.
        Evidence evidence = new Evidence(MarkdownNames.PRODUCER, relativePath, 1, 1, "",
                "Markdown file " + relativePath, Confidence.EXACT, EvidencePrecision.FILE_LEVEL);
        String summary = "Documentation file " + relativePath + " (" + metadata.kindLiteral() + ")";
        return new Artifact(id, MarkdownNames.KIND_FILE, "root", fileName(relativePath), relativePath,
                summary, searchable.toString(), relativePath, fields, MarkdownNames.PRODUCER,
                MarkdownNames.ARTIFACT_GENERATION_ID, List.of(evidence));
    }

    private Artifact buildSectionArtifact(String relativePath, DocSectionChunker.Section section,
            DocMetadata metadata, String supersededById, String advisoryText, Consumer<Diagnostic> sink) {
        String id = MarkdownNames.KIND_SECTION + ":" + relativePath + "#" + section.slug();
        MarkdownContentBounds.Bounded body = MarkdownContentBounds.bound(section.body(), sectionBodyCharCap);
        if (body.truncated()) {
            sink.accept(contentTruncated(id, relativePath, sectionBodyCharCap));
        }
        List<String> codeRefs = boundedCodeRefs(section.inlineCodeSpans(), id, relativePath, sink);
        List<String> tags = metadata.docTags() == null ? List.of() : metadata.docTags();

        Map<String, Object> fields = new LinkedHashMap<>();
        putBlock1(fields, metadata, body.text(), body.truncated(), section.lineApproximate());
        fields.put("heading", section.heading());
        fields.put("headingPath", section.headingPath());
        fields.put("sectionId", "#" + section.slug());
        fields.put("codeRefs", codeRefs);
        fields.put("supersededBy", supersededById);
        fields.put("docDate", metadata.docDate() == null ? "" : metadata.docDate());
        fields.put("docTags", tags);
        fields.put("trustAdvisory", advisoryText);

        // searchableText PREPENDS the heading path (FR-021) — a content contribution, not a weighted field.
        StringJoiner searchable = new StringJoiner(" ");
        searchable.add(id).add(MarkdownNames.KIND_SECTION);
        if (!section.headingPath().isBlank()) {
            searchable.add(section.headingPath());
        }
        if (!section.heading().isBlank()) {
            searchable.add(section.heading());
        }
        searchable.add(body.text());
        for (String span : codeRefs) {
            searchable.add(span);
        }

        int line = section.line();
        Evidence evidence = new Evidence(MarkdownNames.PRODUCER, relativePath, line, line, "",
                "Markdown section " + section.slug() + " in " + relativePath, Confidence.EXACT,
                EvidencePrecision.EXACT_LINE);
        String headingLabel = section.heading().isBlank() ? section.slug() : section.heading();
        String summary = "Documentation section " + headingLabel + " in " + relativePath;
        return new Artifact(id, MarkdownNames.KIND_SECTION, "root", headingLabel,
                relativePath + "#" + section.slug(), summary, searchable.toString(), relativePath,
                fields, MarkdownNames.PRODUCER, MarkdownNames.ARTIFACT_GENERATION_ID, List.of(evidence));
    }

    private void putBlock1(Map<String, Object> fields, DocMetadata metadata, String body,
            boolean truncated, boolean lineApproximate) {
        fields.put("docKind", metadata.kindLiteral());
        fields.put("docStatus", metadata.statusLiteral());
        fields.put("docTrust", metadata.trust().name());
        fields.put("docBody", body);
        fields.put("contentTruncated", truncated);
        fields.put("lineApproximate", lineApproximate);
    }

    /**
     * Trim, de-dup (first wins), preserve document order, bound by the reference cap. When the de-duped
     * span count exceeds the cap, the overflow is dropped HERE (before resolution) so it would never
     * surface as {@code references_truncated} from the resolver; per the no-silent-drops principle we
     * emit one budgeted {@code markdown.references_truncated} INFO for the dropped inline spans.
     */
    private List<String> boundedCodeRefs(List<String> spans, String sectionId, String relativePath,
            Consumer<Diagnostic> sink) {
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        for (String span : spans) {
            if (span == null) {
                continue;
            }
            String trimmed = span.trim();
            if (!trimmed.isEmpty()) {
                seen.add(trimmed);
            }
        }
        List<String> out = new ArrayList<>();
        for (String span : seen) {
            if (out.size() >= referenceCap) {
                break;
            }
            out.add(span);
        }
        int overflow = seen.size() - out.size();
        if (overflow > 0) {
            sink.accept(codeRefsTruncated(sectionId, relativePath, overflow));
        }
        return out;
    }

    private static String fileName(String relativePath) {
        int slash = relativePath.lastIndexOf('/');
        return slash >= 0 ? relativePath.substring(slash + 1) : relativePath;
    }

    private Diagnostic codeRefsTruncated(String artifactId, String relativePath, int overflow) {
        return new Diagnostic(MarkdownDiagnosticCodes.REFERENCES_TRUNCATED, DiagnosticSeverity.INFO,
                artifactId + " has more inline backtick spans than the cap " + referenceCap + "; "
                        + overflow + " dropped before resolution (retained set is document-ordered).",
                List.of(artifactId), relativePath, List.of(),
                "Increase pluginSettings.markdown.referenceCap if more references are needed.",
                MarkdownNames.ARTIFACT_GENERATION_ID, MarkdownDiagnosticCodes.PRODUCER,
                Map.of("artifactId", artifactId, "overflow", overflow, "cap", referenceCap));
    }

    private static Diagnostic contentTruncated(String artifactId, String relativePath, int cap) {
        return new Diagnostic(MarkdownDiagnosticCodes.CONTENT_TRUNCATED, DiagnosticSeverity.INFO,
                "Doc body for " + artifactId + " exceeded the " + cap + "-char cap; truncated.",
                List.of(artifactId), relativePath, List.of(),
                "Increase pluginSettings.markdown.sectionBodyCharCap/fileBodyCharCap if more context "
                        + "is needed.",
                MarkdownNames.ARTIFACT_GENERATION_ID, MarkdownDiagnosticCodes.PRODUCER,
                Map.of("artifactId", artifactId, "cap", cap));
    }
}
