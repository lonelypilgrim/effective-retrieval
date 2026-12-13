package io.effective.retrieval.core.runtime.review;

import io.effective.retrieval.core.api.model.review.Candidate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 212 (RC1a, T009): a deterministic in-memory {@link ReviewTargetSearch} test double. Returns
 * whatever candidates the test registers for a name/path query, IN REGISTRATION ORDER (so that any
 * deterministic ordering the resolver produces is its own doing, not the stub's), bounded by {@code cap}.
 *
 * <p>Use {@link #onName}/{@link #onPath} to register a query → candidate list mapping; an unregistered
 * query yields an empty list (the resolver's UNRESOLVED path).
 */
final class ReviewTargetSearchStub implements ReviewTargetSearch {

    private final Map<String, List<Candidate>> byName = new LinkedHashMap<>();
    private final Map<String, List<Candidate>> byPath = new LinkedHashMap<>();

    ReviewTargetSearchStub onName(String name, Candidate... candidates) {
        byName.put(name, List.of(candidates));
        return this;
    }

    ReviewTargetSearchStub onPath(String path, Candidate... candidates) {
        byPath.put(path, List.of(candidates));
        return this;
    }

    @Override
    public List<Candidate> byName(String name, int cap) {
        return bounded(byName.getOrDefault(name, List.of()), cap);
    }

    @Override
    public List<Candidate> byPath(String path, int cap) {
        return bounded(byPath.getOrDefault(path, List.of()), cap);
    }

    private static List<Candidate> bounded(List<Candidate> source, int cap) {
        if (source.size() <= cap) {
            return List.copyOf(source);
        }
        List<Candidate> out = new ArrayList<>();
        for (int i = 0; i < cap; i++) {
            out.add(source.get(i));
        }
        return List.copyOf(out);
    }

    /** Convenience candidate factory with a known qualifiedName + path + line. */
    static Candidate candidate(String artifactId, String kind, String qualifiedName,
                               String sourcePath, Integer line) {
        return new Candidate(artifactId, kind, qualifiedName, sourcePath, line);
    }
}
