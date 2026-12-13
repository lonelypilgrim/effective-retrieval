package io.effective.retrieval.core.api.plugin;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

public class LinkContext extends ExtractionContext {
    private final List<Artifact> artifacts;
    private final LinkExtractionScope scope;
    // Feature 163 (FR-012): the per-file consulted-resolution-key sink. A BOUNDED_RELINK_SAFE link
    // extractor records, for each emitting file, the OPAQUE resolution keys its calls probed (hit OR
    // miss, FR-011) on the FULL re-link-all pass. Core persists this as the resolution-key reverse
    // index and uses it to bound the next incremental re-parse. Default-empty so existing extractors
    // (and the bounded pass itself) are unaffected.
    private final Map<String, TreeSet<String>> consultedResolutionKeysByFile = new LinkedHashMap<>();

    public LinkContext(ProjectProfile projectProfile, ArtifactLookup artifactLookup, List<Artifact> artifacts, LinkExtractionScope scope) {
        super(projectProfile, artifactLookup);
        this.artifacts = List.copyOf(artifacts);
        this.scope = scope;
    }

    public List<Artifact> artifacts() {
        return artifacts;
    }

    public LinkExtractionScope scope() {
        return scope;
    }

    /**
     * Feature 163 (FR-012): record the OPAQUE resolution keys the calls in {@code file}
     * (project-root-relative path) consulted while resolving links. Idempotent and additive — a file
     * resolved across multiple call sites unions all its consulted keys (multi-call key-dedup). Null/
     * blank file or null keys are ignored. Mirrors {@code context::emit} as a concrete result channel.
     */
    public void recordResolutionKeys(String file, Set<String> keys) {
        if (file == null || file.isBlank() || keys == null || keys.isEmpty()) {
            return;
        }
        consultedResolutionKeysByFile.computeIfAbsent(file, ignored -> new TreeSet<>()).addAll(keys);
    }

    /** Feature 163: the per-file consulted-resolution-key sets captured this run (sorted, deterministic). */
    public Map<String, Set<String>> consultedResolutionKeysByFile() {
        Map<String, Set<String>> out = new LinkedHashMap<>();
        consultedResolutionKeysByFile.forEach((file, keys) -> out.put(file, Set.copyOf(keys)));
        return out;
    }
}
