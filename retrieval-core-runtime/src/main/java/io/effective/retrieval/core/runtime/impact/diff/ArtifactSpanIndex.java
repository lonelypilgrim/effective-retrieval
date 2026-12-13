package io.effective.retrieval.core.runtime.impact.diff;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.SourceLocation;
import io.effective.retrieval.core.api.model.SourceLocationDeriver;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 531 (plan R4, D6): every snapshot artifact with a served line range, grouped by project-root-relative
 * path. A span is the location {@code get_artifact} serves ({@code SourceLocationDeriver.served}); an artifact
 * without lines is never listed, so it is never a seed.
 */
public final class ArtifactSpanIndex {

    /** One artifact's 1-based inclusive line range. */
    public record Span(String artifactId, int startLine, int endLine) {
        public int length() {
            return endLine - startLine;
        }
    }

    private static final Comparator<Span> ORDER = Comparator.comparingInt(Span::length)
            .thenComparing(Span::artifactId);

    private final Map<String, List<Span>> byPath;

    private ArtifactSpanIndex(Map<String, List<Span>> byPath) {
        this.byPath = byPath;
    }

    public static ArtifactSpanIndex build(GraphSnapshot snapshot) {
        Map<String, List<Span>> byPath = new HashMap<>();
        for (Artifact artifact : snapshot.artifacts()) {
            SourceLocation location = SourceLocationDeriver.served(artifact);
            if (location.path() == null || location.startLine() == null || location.endLine() == null
                    || location.startLine() < 1 || location.endLine() < location.startLine()) {
                continue;
            }
            byPath.computeIfAbsent(normalize(location.path()), k -> new ArrayList<>())
                    .add(new Span(artifact.id(), location.startLine(), location.endLine()));
        }
        Map<String, List<Span>> sorted = new HashMap<>(byPath.size() * 2);
        byPath.forEach((path, spans) -> {
            spans.sort(ORDER);
            sorted.put(path, List.copyOf(spans));
        });
        return new ArtifactSpanIndex(sorted);
    }

    /** The spans in {@code path}, shortest first, then by artifact id. */
    public List<Span> forPath(String path) {
        return path == null ? List.of() : byPath.getOrDefault(normalize(path), List.of());
    }

    private static String normalize(String path) {
        String slashed = path.replace('\\', '/');
        return slashed.startsWith("./") ? slashed.substring(2) : slashed;
    }
}
