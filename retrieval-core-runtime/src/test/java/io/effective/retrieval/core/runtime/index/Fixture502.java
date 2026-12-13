package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.IncrementalCapabilities;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

/**
 * Feature 502: a small per-file project for the hand-over and upgrade tests. There is one {@code java.class}
 * artifact per {@code src/TypeNN.java}, and two link types ({@code calls} along the sorted chain,
 * {@code uses} from the first type to every third), so the validation summary's link-type counts have two
 * rows in a fixed order. {@link #shrink()} makes the next runs emit only the first type. With
 * {@link #wholeProject} that trips the 337 shrink guard after a one-file edit.
 */
public final class Fixture502 {

    public static final String PLUGIN = "fixture-502";
    public static final List<String> NAMES =
            IntStream.range(0, 24).mapToObj(i -> String.format("Type%02d", i)).toList();

    public final Path root;
    public final RecordingGraphSnapshotStore coordinatorStore = new RecordingGraphSnapshotStore();
    public final LuceneArtifactSearch lucene = new LuceneArtifactSearch();
    public final IndexingManifestStore manifests = new IndexingManifestStore();
    public final IndexingCoordinator coordinator;
    private final boolean perFileSafe;
    private volatile boolean shrink;
    private int revision;

    public Fixture502(Path root) throws IOException {
        this(root, true, true);
    }

    private Fixture502(Path root, boolean writeSources, boolean perFileSafe) throws IOException {
        this.root = root;
        this.perFileSafe = perFileSafe;
        if (writeSources) {
            Files.createDirectories(root.resolve("src"));
            for (String name : NAMES) {
                write(name);
            }
        } else {
            revision = 1_000;
        }
        coordinator = new IndexingCoordinator(lucene, coordinatorStore, manifests, List.of(plugin()));
    }

    /**
     * A new coordinator and new stores over the SAME tree, leaving the sources untouched. This is what a
     * fresh JVM (an upgraded build) sees: no in-memory snapshot body from an earlier save.
     */
    public static Fixture502 reopen(Path root) throws IOException {
        return new Fixture502(root, false, true);
    }

    /**
     * The same project with a plugin that does NOT declare per-file safety, so every run re-extracts every
     * file, as in the 337 shrink-guard tests. Only then can {@link #shrink()} lose artifacts that a one-file
     * edit does not account for. A per-file-safe run would reuse the untouched files' facts.
     */
    public static Fixture502 wholeProject(Path root) throws IOException {
        return new Fixture502(root, true, false);
    }

    /** A service over this fixture's coordinator whose OWN snapshot store is {@code serviceStore}. */
    public RetrievalService service(GraphSnapshotStore serviceStore) {
        return new RetrievalService(coordinator, lucene, new GraphTraversalService(), serviceStore, manifests, root);
    }

    /**
     * The server's wiring: the coordinator and the service over ONE snapshot store, as
     * {@code RetrievalRuntimeFactory} builds them around a single {@code CachingGraphSnapshotStore}. A new
     * coordinator over this fixture's project, plugin, Lucene index and manifests.
     */
    public RetrievalService serviceSharing(GraphSnapshotStore shared) {
        IndexingCoordinator sharing = new IndexingCoordinator(lucene, shared, manifests, List.of(plugin()));
        return new RetrievalService(sharing, lucene, new GraphTraversalService(), shared, manifests, root);
    }

    public void touch(String name) throws IOException {
        write(name);
    }

    public void shrink() {
        shrink = true;
    }

    private void write(String name) throws IOException {
        Files.writeString(root.resolve("src").resolve(name + ".java"),
                "package app; public class " + name + " {} // revision " + (++revision) + "\n");
    }

    private static String relpath(String name) {
        return "src/" + name + ".java";
    }

    private RetrievalPlugin plugin() {
        ArtifactExtractor artifacts = (project, context) -> {
            List<Artifact> out = new ArrayList<>();
            for (String name : shrink ? NAMES.subList(0, 1) : NAMES) {
                if (context.accepts(relpath(name)) && Files.exists(project.resolve(relpath(name)))) {
                    out.add(artifact(name));
                }
            }
            return out;
        };
        LinkExtractor links = context -> {
            List<String> ids = context.artifacts().stream().map(Artifact::id).sorted().toList();
            List<Link> out = new ArrayList<>();
            for (int i = 1; i < ids.size(); i++) {
                out.add(link("calls", ids.get(i - 1), ids.get(i)));
                if (i % 3 == 0) {
                    out.add(link("uses", ids.get(0), ids.get(i)));
                }
            }
            return out;
        };
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor(PLUGIN, "1", List.of(), List.of(), List.of("java.class"),
                        List.of("calls", "uses"), List.of(), List.of(), List.of(), List.of(), List.of(),
                        List.of(), List.of(), perFileSafe ? List.of(IncrementalCapabilities.PER_FILE_SAFE) : List.of(), List.of());
            }

            @Override
            public List<ArtifactExtractor> artifactExtractors() {
                return List.of(artifacts);
            }

            @Override
            public List<LinkExtractor> linkExtractors() {
                return List.of(links);
            }
        };
    }

    private static Artifact artifact(String name) {
        return new Artifact("java.class:app." + name, "java.class", "app", name, "app." + name,
                "summary " + name, name + " search", relpath(name) + ":1", Map.of(), PLUGIN,
                "fixture-generation", List.of(evidence(name)));
    }

    private static Link link(String type, String from, String to) {
        return new Link(type + ":" + from + "->" + to, from, to, type, Confidence.EXACT, "fixture " + type,
                Map.of(), PLUGIN, "fixture-generation", List.of(evidence(to.substring(to.lastIndexOf('.') + 1))));
    }

    private static Evidence evidence(String name) {
        return new Evidence(PLUGIN, relpath(name), 1, 1, "class " + name, "fixture", Confidence.EXACT);
    }
}
