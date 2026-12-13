package io.effective.retrieval.plugin.markdown;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Feature 161 (FR-006) — mints the EXACT {@code doc.file --doc.contains--> doc.section} link for every
 * section of a file, with evidence (the file's relative path + the section heading line). Operates on
 * the artifact snapshot: a {@code doc.section:<relpath>#<slug>} belongs to {@code doc.file:<relpath>}.
 */
final class ContainsLinker {

    private ContainsLinker() {
    }

    /** Build contains links from the full snapshot (file present + its sections). */
    static List<Link> extract(List<Artifact> artifacts) {
        java.util.Set<String> fileIds = new java.util.HashSet<>();
        for (Artifact a : artifacts) {
            if (MarkdownNames.KIND_FILE.equals(a.kind())) {
                fileIds.add(a.id());
            }
        }
        List<Link> links = new ArrayList<>();
        for (Artifact section : artifacts) {
            if (!MarkdownNames.KIND_SECTION.equals(section.kind())) {
                continue;
            }
            String fileId = fileIdOf(section.id());
            if (fileId != null && fileIds.contains(fileId)) {
                links.add(containsLink(fileId, section));
            }
        }
        return links.stream().sorted(Comparator.comparing(Link::id)).toList();
    }

    /** Build contains links directly from a file + its freshly-built sections (used in unit tests). */
    static List<Link> linksFor(Artifact file, List<Artifact> sections) {
        List<Link> links = new ArrayList<>();
        for (Artifact section : sections) {
            links.add(containsLink(file.id(), section));
        }
        return links;
    }

    private static String fileIdOf(String sectionId) {
        // doc.section:<relpath>#<slug> → doc.file:<relpath>
        String prefix = MarkdownNames.KIND_SECTION + ":";
        if (!sectionId.startsWith(prefix)) {
            return null;
        }
        String rest = sectionId.substring(prefix.length());
        int hash = rest.lastIndexOf('#');
        String relpath = hash >= 0 ? rest.substring(0, hash) : rest;
        return MarkdownNames.KIND_FILE + ":" + relpath;
    }

    private static Link containsLink(String fileId, Artifact section) {
        int line = firstLine(section);
        String reason = fileId + " contains " + section.id();
        Evidence evidence = new Evidence(MarkdownNames.PRODUCER, section.sourceLocation(), line, line, "",
                reason, Confidence.EXACT, EvidencePrecision.EXACT_LINE);
        String id = fileId + ":" + MarkdownNames.LINK_CONTAINS + ":" + section.id();
        return new Link(id, fileId, section.id(), MarkdownNames.LINK_CONTAINS, Confidence.EXACT,
                reason, Map.of(), MarkdownNames.PRODUCER, MarkdownNames.LINK_GENERATION_ID,
                List.of(evidence));
    }

    private static int firstLine(Artifact a) {
        if (a.evidence().isEmpty() || a.evidence().get(0).lineStart() == null) {
            return 1;
        }
        return a.evidence().get(0).lineStart();
    }
}
