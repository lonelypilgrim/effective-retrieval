package io.effective.retrieval.plugin.markdown;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Feature 161 (FR-019) — mints the EXACT {@code doc.superseded_by} ({@code doc.file → doc.file}) link
 * and the reverse {@code doc.supersedes} link WHEN the target is an indexed {@code doc.file}. The
 * source's {@code docStatus=superseded}/{@code supersededBy}/{@code trustAdvisory} are already stamped
 * on the artifact at extraction time (set even for a dangling target). A dangling target → no link +
 * one {@code markdown.supersession_unresolved} INFO.
 */
final class SupersessionLinker {

    private SupersessionLinker() {
    }

    static List<Link> extract(List<Artifact> artifacts, Consumer<Diagnostic> sink) {
        MarkdownArtifactIndex index = MarkdownArtifactIndex.from(artifacts);
        List<Link> links = new ArrayList<>();
        for (Artifact artifact : artifacts) {
            if (!MarkdownNames.KIND_FILE.equals(artifact.kind())) {
                continue;
            }
            Object raw = artifact.fields().get("supersededBy");
            String targetId = raw == null ? "" : String.valueOf(raw).trim();
            if (targetId.isEmpty()) {
                continue;
            }
            if (index.hasDocFile(targetId)) {
                links.add(supersededByLink(artifact, targetId));
                links.add(supersedesLink(targetId, artifact));
            } else {
                sink.accept(supersessionUnresolved(artifact, targetId));
            }
        }
        return links.stream().sorted(Comparator.comparing(Link::id)).toList();
    }

    private static Link supersededByLink(Artifact source, String targetId) {
        int line = firstLine(source);
        String reason = source.id() + " is superseded by " + targetId;
        Evidence evidence = new Evidence(MarkdownNames.PRODUCER, source.sourceLocation(), line, line, "",
                reason, Confidence.EXACT, EvidencePrecision.EXACT_LINE);
        String id = source.id() + ":" + MarkdownNames.LINK_SUPERSEDED_BY + ":" + targetId;
        return new Link(id, source.id(), targetId, MarkdownNames.LINK_SUPERSEDED_BY, Confidence.EXACT,
                reason, Map.of(), MarkdownNames.PRODUCER, MarkdownNames.LINK_GENERATION_ID,
                List.of(evidence));
    }

    private static Link supersedesLink(String targetId, Artifact source) {
        // Reverse: the replacement (targetId) supersedes the source.
        int line = firstLine(source);
        String reason = targetId + " supersedes " + source.id();
        // Evidence anchored at the replacement's relpath = target id minus the kind prefix.
        String targetPath = targetId.substring((MarkdownNames.KIND_FILE + ":").length());
        // Feature 338: the (1, 1) below is a whole-file placeholder — this linker never located the
        // line in the REPLACEMENT document that declares the supersession, it only knows the path.
        Evidence evidence = new Evidence(MarkdownNames.PRODUCER, targetPath, 1, 1, "", reason,
                Confidence.EXACT, EvidencePrecision.FILE_LEVEL);
        String id = targetId + ":" + MarkdownNames.LINK_SUPERSEDES + ":" + source.id();
        return new Link(id, targetId, source.id(), MarkdownNames.LINK_SUPERSEDES, Confidence.EXACT,
                reason, Map.of(), MarkdownNames.PRODUCER, MarkdownNames.LINK_GENERATION_ID,
                List.of(evidence));
    }

    private static Diagnostic supersessionUnresolved(Artifact source, String targetId) {
        Map<String, Object> details = new java.util.LinkedHashMap<>();
        details.put("sourceId", source.id());
        details.put("target", targetId);
        return new Diagnostic(MarkdownDiagnosticCodes.SUPERSESSION_UNRESOLVED, DiagnosticSeverity.INFO,
                source.id() + " declares superseded_by " + targetId
                        + " but that document is not indexed; status set, no link.",
                List.of(source.id()), source.sourceLocation(), List.of(),
                "Index the replacement document, or correct the superseded_by path.",
                MarkdownNames.LINK_GENERATION_ID, MarkdownDiagnosticCodes.PRODUCER, details);
    }

    private static int firstLine(Artifact a) {
        if (a.evidence().isEmpty() || a.evidence().get(0).lineStart() == null) {
            return 1;
        }
        return a.evidence().get(0).lineStart();
    }
}
