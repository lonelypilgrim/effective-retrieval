package io.effective.retrieval.core.runtime.review;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.review.ArchitectureSection.HubFact;
import io.effective.retrieval.core.api.model.review.ArchitectureSection.InstabilityFact;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Feature 214 (RC2a): a deterministic, snapshot-only, bounded index of the architecture facts the
 * {@code architecture-reviewer} role projects per target — built ONCE per call by {@link #of(GraphSnapshot)}
 * in a single pass over {@code snapshot.artifacts()} (bounded by {@code artifactCount}; never
 * {@code linksUnboundedScan}). Computes the module {@code declares_dependency} graph (keyed by module-node
 * id, with a {@code modulePath -> nodeId} bridge) for instability + cycle detection, and a top-N-by-degree
 * hub set. Class-level instability does not exist in the graph, so instability is MODULE-level.
 */
public final class ArchitectureFactsIndex {

    static final String KIND_BUILD_MAVEN_MODULE = "build.maven.module";
    static final String LINK_DECLARES_DEPENDENCY = "declares_dependency";
    static final int HUB_TOP_N = 25;
    static final int CYCLE_PATH_CAP = 16;

    private final Map<String, String> modulePathToNodeId;
    private final Map<String, Integer> nodeCe;
    private final Map<String, Integer> nodeCa;
    private final Map<String, List<String>> nodeOut;
    private final Map<String, String> nodeIdToModulePath;
    private final Set<String> hubIds;

    private ArchitectureFactsIndex(Map<String, String> modulePathToNodeId, Map<String, Integer> nodeCe,
                                   Map<String, Integer> nodeCa, Map<String, List<String>> nodeOut,
                                   Map<String, String> nodeIdToModulePath, Set<String> hubIds) {
        this.modulePathToNodeId = modulePathToNodeId;
        this.nodeCe = nodeCe;
        this.nodeCa = nodeCa;
        this.nodeOut = nodeOut;
        this.nodeIdToModulePath = nodeIdToModulePath;
        this.hubIds = hubIds;
    }

    public static ArchitectureFactsIndex of(GraphSnapshot snapshot) {
        Map<String, String> modulePathToNodeId = new TreeMap<>();
        Map<String, Integer> nodeCe = new LinkedHashMap<>();
        Map<String, Integer> nodeCa = new LinkedHashMap<>();
        Map<String, List<String>> nodeOut = new LinkedHashMap<>();
        Map<String, String> nodeIdToModulePath = new LinkedHashMap<>();
        List<DegreeEntry> degrees = new ArrayList<>();

        for (Artifact artifact : snapshot.artifacts()) {
            String id = artifact.id();
            int efferent = 0;
            for (Link ignoredLink : iterable(snapshot.linksFrom(id))) {
                efferent++;
            }
            int afferent = 0;
            for (Link ignoredLink : iterable(snapshot.linksTo(id))) {
                afferent++;
            }
            degrees.add(new DegreeEntry(id, efferent + afferent));

            if (KIND_BUILD_MAVEN_MODULE.equals(artifact.kind())) {
                String modulePath = artifact.module() == null ? "" : artifact.module();
                modulePathToNodeId.putIfAbsent(modulePath, id);
                nodeIdToModulePath.put(id, modulePath);
                int ce = 0;
                List<String> out = new ArrayList<>();
                for (Link link : snapshot.linksFrom(id)) {
                    if (LINK_DECLARES_DEPENDENCY.equals(link.type())) {
                        ce++;
                        out.add(link.targetId());
                    }
                }
                int ca = 0;
                for (Link link : snapshot.linksTo(id)) {
                    if (LINK_DECLARES_DEPENDENCY.equals(link.type())) {
                        ca++;
                    }
                }
                out.sort(Comparator.naturalOrder());
                nodeCe.put(id, ce);
                nodeCa.put(id, ca);
                nodeOut.put(id, List.copyOf(out));
            }
        }

        degrees.sort(Comparator.comparingInt((DegreeEntry e) -> e.degree).reversed()
                .thenComparing(e -> e.id));
        Set<String> hubIds = new HashSet<>();
        for (int i = 0; i < degrees.size() && i < HUB_TOP_N; i++) {
            if (degrees.get(i).degree > 0) {
                hubIds.add(degrees.get(i).id);
            }
        }
        return new ArchitectureFactsIndex(modulePathToNodeId, nodeCe, nodeCa, nodeOut, nodeIdToModulePath,
                hubIds);
    }

    /** Whether a {@code build.maven.module} node exists for this module path (RC2b no-cycle unverifiable gate). */
    boolean knowsModule(String modulePath) {
        return modulePathToNodeId.containsKey(modulePath == null ? "" : modulePath);
    }

    /** Module-level Martin instability {@code I=Ce/(Ca+Ce)}; null when the module is unknown or Ce+Ca==0. */
    public InstabilityFact instability(String modulePath) {
        String nodeId = modulePathToNodeId.get(modulePath == null ? "" : modulePath);
        if (nodeId == null) {
            return null;
        }
        int ce = nodeCe.getOrDefault(nodeId, 0);
        int ca = nodeCa.getOrDefault(nodeId, 0);
        if (ce + ca == 0) {
            return null;
        }
        double value = (double) ce / (ce + ca);
        return new InstabilityFact(value, ce, ca);
    }

    /** Deterministic bounded DFS for a {@code start -> ... -> start} module cycle (path in module paths). */
    public CycleResult cycle(String modulePath) {
        String startId = modulePathToNodeId.get(modulePath == null ? "" : modulePath);
        if (startId == null) {
            return CycleResult.NONE;
        }
        Deque<String> path = new ArrayDeque<>();
        Set<String> onPath = new HashSet<>();
        path.addLast(startId);
        onPath.add(startId);
        boolean[] truncated = {false};
        List<String> found = dfs(startId, startId, path, onPath, truncated);
        if (found == null) {
            // No cycle found: `truncated` means the bounded DFS abandoned a branch at the cap and so could
            // not CONFIRM acyclicity (honest "couldn't determine within the bound").
            return new CycleResult(false, List.of(), truncated[0]);
        }
        // A cycle WAS found and closed within the cap, so the returned path is complete — the cap flag set by
        // an abandoned SIBLING branch is irrelevant here (it would be a false truncation signal on complete
        // evidence). Report truncated=false for a found cycle.
        List<String> asPaths = new ArrayList<>(found.size());
        for (String nodeId : found) {
            asPaths.add(nodeIdToModulePath.getOrDefault(nodeId, nodeId));
        }
        return new CycleResult(true, List.copyOf(asPaths), false);
    }

    private List<String> dfs(String startId, String curId, Deque<String> path, Set<String> onPath,
                             boolean[] truncated) {
        for (String nb : nodeOut.getOrDefault(curId, List.of())) {
            if (nb.equals(startId)) {
                List<String> cyclePath = new ArrayList<>(path);
                cyclePath.add(startId); // close the loop: start -> ... -> start
                return cyclePath;
            }
            if (onPath.contains(nb)) {
                continue;
            }
            if (path.size() >= CYCLE_PATH_CAP) {
                truncated[0] = true;
                continue;
            }
            path.addLast(nb);
            onPath.add(nb);
            List<String> r = dfs(startId, nb, path, onPath, truncated);
            if (r != null) {
                return r;
            }
            path.removeLast();
            onPath.remove(nb);
        }
        return null;
    }

    public HubFact hub(GraphSnapshot snapshot, String artifactId) {
        int efferent = 0;
        for (Link ignored : iterable(snapshot.linksFrom(artifactId))) {
            efferent++;
        }
        int afferent = 0;
        for (Link ignored : iterable(snapshot.linksTo(artifactId))) {
            afferent++;
        }
        return new HubFact(afferent, efferent, hubIds.contains(artifactId));
    }

    private static Iterable<Link> iterable(Iterable<Link> links) {
        return links == null ? List.of() : links;
    }

    /**
     * Feature 236: the top-degree hub artifact-id set (the SAME set {@link #hub} uses for {@code isHub}).
     * Returned sorted ascending so callers (e.g. {@code GraphSmellService}) iterate deterministically.
     */
    public List<String> hubIds() {
        List<String> ids = new ArrayList<>(hubIds);
        ids.sort(Comparator.naturalOrder());
        return List.copyOf(ids);
    }

    /**
     * Feature 236: the known {@code build.maven.module} module PATHS (the keys of the module-dependency
     * graph), sorted ascending — the deterministic enumeration {@code GraphSmellService} scans for
     * cycle/instability findings without re-walking {@code snapshot.artifacts()}.
     */
    public List<String> moduleNodePaths() {
        return List.copyOf(modulePathToNodeId.keySet()); // modulePathToNodeId is a TreeMap → already ASC.
    }

    /** A bounded module-cycle result: whether cyclic, the module-path evidence, and the build-time cap flag. */
    public record CycleResult(boolean cyclic, List<String> path, boolean truncated) {
        static final CycleResult NONE = new CycleResult(false, List.of(), false);
    }

    private record DegreeEntry(String id, int degree) {
    }
}
