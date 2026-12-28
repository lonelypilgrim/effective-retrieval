package io.effective.retrieval.core.runtime.coverage;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.TestReferences;
import io.effective.retrieval.core.api.model.TestReferences.Item;
import io.effective.retrieval.core.api.plugin.LinkFacetFields;
import io.effective.retrieval.core.runtime.schema.LinkTypeGroupRegistry;
import io.effective.retrieval.core.runtime.index.CoverageVerdictEvaluator;
import io.effective.retrieval.graph.snapshot.DefaultWalkPolicy;
import io.effective.retrieval.core.runtime.index.GenerationPublication;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;

/** One bounded request across all explicit class subjects. No filesystem lookup or method expansion. */
public final class TestReferenceEvidence {
    private static final int LIMIT = 50;
    private static final Comparator<Item> WITNESS = Comparator.comparing(Item::sourcePath)
            .thenComparingInt(Item::lineStart).thenComparing(Item::linkId).thenComparing(Item::ownerId);
    private static final class Providers {
        static final LinkTypeGroupRegistry TYPES = LinkTypeGroupRegistry.fromServiceLoader(
                Thread.currentThread().getContextClassLoader());
    }

    private final GraphSnapshot graph;
    private final Map<String,Map<String,String>> ownersByFile = new HashMap<>();
    private int remaining = 20_000;
    private boolean partial;

    private TestReferenceEvidence(GraphSnapshot graph) {
        this.graph = graph;
    }

    public static boolean enabled() {
        return Boolean.getBoolean("er.testReferences");
    }

    /** Experimental, opt-in only. All three clients run inside the existing verified generation read. */
    public static TestReferences forRequest(Path root, IndexingManifestStore store, GraphSnapshot graph,
                                            List<String> subjects) {
        return forRequest(root, store, graph, subjects, Confidence.HEURISTIC);
    }

    public static TestReferences forRequest(Path root, IndexingManifestStore store, GraphSnapshot graph,
                                            List<String> subjects, Confidence minimum) {
        if (!enabled() || store == null || graph == null || subjects.isEmpty()
                || !GenerationPublication.verifiedReadInFlight(root)) return null;
        try {
            var manifest = store.load(IndexingCoordinator.manifestPath(root)).orElse(null);
            if (manifest == null || !graph.graphGenerationId().equals(manifest.generationId())
                    || CoverageVerdictEvaluator.evaluate(manifest).demotesToInvalid()) return null;
            var state = GenerationPublication.inspect(root,manifest);
            if (!state.allowsBootstrap() || !manifest.generationId().equals(state.generation())) return null;
            return select(graph, subjects, link -> link.confidence().weight() >= minimum.weight()
                    && Providers.TYPES.confirmsTypeUse(link));
        } catch (RuntimeException | java.util.ServiceConfigurationError unavailable) {
            return null;
        }
    }

    public static TestReferences discover(GraphSnapshot graph, List<String> ids) {
        return select(graph, ids, Providers.TYPES::confirmsTypeUse);
    }

    static TestReferences select(GraphSnapshot graph, List<String> ids, Predicate<Link> confirmed) {
        if (graph == null || graph.graphGenerationId() == null || graph.graphGenerationId().isBlank()
                || !graph.graphGenerationId().equals(graph.artifactGenerationId())) return null;
        return new TestReferenceEvidence(graph).collect(ids, confirmed);
    }

    private TestReferences collect(List<String> ids, Predicate<Link> confirmed) {
        var subjects = new TreeSet<String>();
        for (String id : ids) {
            if (id == null || !TestCoverageReadModel.KIND_JAVA_CLASS.equals(ArtifactIds.kindOf(id))) continue;
            subjects.add(id);
            if (subjects.size() > LIMIT) {
                subjects.pollLast();
                partial = true;
            }
        }
        var pairs = new TreeMap<Item,Item>(Comparator.comparing(Item::subjectId).thenComparing(Item::testClassId));
        outer: for (String id : subjects) {
            if (!eligibleSubject(graph, id)) continue;
            var links = graph.linksTo(id).iterator();
            while (links.hasNext()) {
                if (!take()) break outer;
                Link link = links.next();
                if (!id.equals(link.targetId()) || !qualifies(link) || !confirmed.test(link)) continue;
                Item witness = witness(link);
                if (witness == null) continue;
                pairs.merge(witness,witness,(a,b) -> WITNESS.compare(a,b) <= 0 ? a : b);
                if (pairs.size() > LIMIT) {
                    pairs.pollLastEntry();
                    partial = true;
                }
            }
        }
        return pairs.isEmpty() && !partial ? null : new TestReferences(List.copyOf(pairs.values()),partial);
    }

    private boolean take() {
        if (remaining == 0) {
            partial = true;
            return false;
        }
        remaining--;
        return true;
    }

    private static boolean qualifies(Link link) {
        return DefaultWalkPolicy.leaf(link)
                && link.fields().get(LinkFacetFields.SITES) instanceof List<?> sites
                && !sites.isEmpty() && sites.size() <= 64
                && sites.stream().allMatch(s -> s instanceof String name && !name.isBlank())
                && link.evidence().size() == 1;
    }

    private Item witness(Link link) {
        Artifact src = graph.artifact(link.sourceId()).orElse(null);
        if (!validType(src,true) || !src.id().equals(link.sourceId())
                || !(src.fields().get("packageName") instanceof String pkg)) return null;
        String path = src.sourceLocation();
        String prefix = pkg.isEmpty() ? "" : pkg + ".";
        String name = src.qualifiedName();
        if (!validPath(path) || !name.startsWith(prefix) || name.length() <= prefix.length()) return null;
        int dot = name.indexOf('.',prefix.length());
        String outer = dot < 0 ? name : name.substring(0,dot);
        if (outer.length() == prefix.length()) return null;
        Artifact top = graph.artifact(ArtifactIds.javaClass(outer)).orElse(null);
        if (!validType(top,true) || !outer.equals(top.qualifiedName()) || !path.equals(top.sourceLocation())
                || !pkg.equals(top.fields().get("packageName"))) return null;
        Evidence e = link.evidence().getFirst();
        if (!line(e,path) || e.confidence() != link.confidence() || !e.producer().equals(link.producer())
                || !contains(src,e) || !contains(top,e)) return null;
        String owner = ownersByFile.computeIfAbsent(path,this::owners).get(outer);
        if (owner == null) return null;
        return new Item(link.targetId(),top.id(),outer,src.id(),link.id(),owner,path,e.lineStart(),
                e.lineEnd(),e.precision(),e.producer(),e.reason(),e.confidence());
    }

    private Map<String,String> owners(String path) {
        var matches = graph.artifactsAtSource(path);
        if (matches.isEmpty()) return Map.of();
        var owners = new HashMap<String,String>();
        var rows = matches.get().iterator();
        while (rows.hasNext()) {
            if (!take()) return Map.of();
            Artifact method = rows.next();
            if (!TestCoverageReadModel.KIND_TEST_METHOD.equals(method.kind())
                    || method.fields().containsKey("duplicateOccurrenceCount")
                    || !path.equals(method.sourceLocation()) || method.evidence().size() != 1
                    || !(method.fields().get("testClass") instanceof String name) || name.isBlank()) continue;
            Evidence declaration = method.evidence().getFirst();
            if (!exact(method,declaration)) continue;
            String owner = name;
            if (method.fields().containsKey("declaringType")) {
                if (!(method.fields().get("declaringType") instanceof String nested)
                        || !nested.startsWith(name + ".") || !(nested + "#" + method.name()).equals(method.qualifiedName())) continue;
                Artifact type = graph.artifact(ArtifactIds.javaClass(nested)).orElse(null);
                if (!validType(type,true) || !nested.equals(type.qualifiedName())
                        || !path.equals(type.sourceLocation()) || !contains(type,declaration)) continue;
                owner = nested;
            }
            if (!method.id().equals(ArtifactIds.junitMethod(owner,method.name()))) continue;
            Artifact top = graph.artifact(ArtifactIds.javaClass(name)).orElse(null);
            if (validType(top,true) && path.equals(top.sourceLocation()) && contains(top,declaration)) {
                owners.merge(name,method.id(),(a,b) -> a.compareTo(b) <= 0 ? a : b);
            }
        }
        return owners;
    }

    public static boolean eligibleSubject(GraphSnapshot graph, String id) {
        if (graph == null || id == null) return false;
        Artifact subject = graph.artifact(id).orElse(null);
        return validType(subject, false) && id.equals(subject.id()) && validPath(subject.sourceLocation())
                && subject.evidence().size() == 1 && exact(subject, subject.evidence().getFirst());
    }

    private static boolean validType(Artifact a, boolean test) {
        return a != null && TestCoverageReadModel.KIND_JAVA_CLASS.equals(a.kind())
                && !a.fields().containsKey("duplicateOccurrenceCount")
                && a.qualifiedName() != null && !a.qualifiedName().isBlank()
                && a.id().equals(ArtifactIds.javaClass(a.qualifiedName()))
                && Boolean.valueOf(test).equals(a.fields().get("testScope"));
    }

    private static boolean validPath(String path) {
        if (path == null || path.isBlank() || path.contains("\\") || path.contains(":")
                || path.chars().anyMatch(Character::isISOControl)) return false;
        for (String segment : path.split("/",-1)) {
            if (segment.isBlank() || segment.equals(".") || segment.equals("..")) return false;
        }
        return true;
    }

    private static boolean contains(Artifact a, Evidence point) {
        if (a.evidence().size() != 1) return false;
        Evidence span = a.evidence().getFirst();
        return exact(a,span) && span.lineStart() <= point.lineStart() && point.lineEnd() <= span.lineEnd();
    }

    private static boolean exact(Artifact artifact, Evidence e) {
        return line(e,artifact.sourceLocation()) && e.confidence() == Confidence.EXACT
                && artifact.producer().equals(e.producer());
    }

    private static boolean line(Evidence e, String path) {
        return path.equals(e.sourcePath()) && e.precision() == EvidencePrecision.EXACT_RANGE
                && e.lineStart() != null && e.lineEnd() != null && e.lineStart() > 0 && e.lineEnd() >= e.lineStart();
    }
}
