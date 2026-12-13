package io.effective.retrieval.tests.incremental;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Feature 157 oracle fixture: a GENERIC, PER-FILE-SAFE plugin that reads {@code *.node} files. Each
 * non-blank line is {@code id|name|target1,target2,...}:
 * <ul>
 *   <li>emits one {@code test.node:<id>} artifact (kind {@code test.node}) sourced at the file;</li>
 *   <li>emits one {@code test.refs} link to {@code test.node:<targetId>} for each target — RESOLVED
 *       against the FULL project artifact set (so a cross-file link dangles and is dropped by the
 *       snapshot if its target is not present, exactly like a real link extractor).</li>
 * </ul>
 *
 * <p>It DECLARES the {@link io.effective.retrieval.core.api.plugin.IncrementalCapabilities#PER_FILE_SAFE}
 * capability in its descriptor so the coordinator's incremental fast path engages — per-file-safety is a
 * plugin-declared capability read generically by core, NOT a hardcoded core-side plugin-id list. Both
 * extractors honor {@code context.accepts(rel)} for the file being processed, so it is genuinely
 * per-file-safe (artifacts/links for a file are a pure function of THAT file's content + the resolution
 * set).
 */
public final class NodeFixturePlugin implements RetrievalPlugin {

    static final String PLUGIN_ID = "java-source"; // arbitrary id; PER_FILE_SAFE is declared as a capability
    static final String NODE_KIND = "test.node";
    static final String LINK_TYPE = "test.refs";
    static final String EXTENSION = ".node";

    @Override
    public PluginDescriptor descriptor() {
        // Declares the per-file-safe capability (both extractors honor accepts() for the file being
        // processed) so the incremental fast path engages for this fixture.
        return new PluginDescriptor(PLUGIN_ID, "0.1.0", List.of(), List.of(),
                List.of(NODE_KIND), List.of(LINK_TYPE), List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(),
                List.of(io.effective.retrieval.core.api.plugin.IncrementalCapabilities.PER_FILE_SAFE),
                List.of());
    }

    @Override
    public List<ArtifactExtractor> artifactExtractors() {
        return List.of((projectRoot, context) -> {
            List<Artifact> artifacts = new ArrayList<>();
            forEachNodeFile(projectRoot, (relpath, lines) -> {
                if (!context.accepts(relpath)) {
                    return; // PER-FILE-SAFE: skip files the (changed-file) selector rejects.
                }
                int lineNo = 0;
                for (String line : lines) {
                    lineNo++;
                    Row row = parse(line);
                    if (row == null) {
                        continue;
                    }
                    Evidence ev = new Evidence(PLUGIN_ID, relpath, lineNo, lineNo,
                            row.name, "node declared", Confidence.EXACT);
                    artifacts.add(new Artifact(NODE_KIND + ":" + row.id, NODE_KIND, "root", row.name,
                            row.id, "node " + row.name, row.name + " " + row.id, relpath,
                            Map.of(), PLUGIN_ID, "gen-fixture", List.of(ev)));
                }
            });
            return artifacts;
        });
    }

    @Override
    public List<LinkExtractor> linkExtractors() {
        return List.of((LinkContext context) -> {
            // Re-link-all: the link pass reads EVERY node file (the project selector), resolving each
            // target against the full artifact set in context.artifacts().
            java.util.Set<String> presentIds = new java.util.HashSet<>();
            context.artifacts().forEach(a -> presentIds.add(a.id()));
            Path projectRoot = context.projectProfile().projectRoot();
            List<Link> links = new ArrayList<>();
            forEachNodeFile(projectRoot, (relpath, lines) -> {
                if (!context.accepts(relpath)) {
                    return;
                }
                int lineNo = 0;
                for (String line : lines) {
                    lineNo++;
                    Row row = parse(line);
                    if (row == null) {
                        continue;
                    }
                    String sourceId = NODE_KIND + ":" + row.id;
                    for (String target : row.targets) {
                        String targetId = NODE_KIND + ":" + target;
                        Evidence ev = new Evidence(PLUGIN_ID, relpath, lineNo, lineNo,
                                row.id + "->" + target, "node reference", Confidence.EXACT);
                        // Emit the link regardless of resolution; the snapshot drops it if the target id
                        // is not registered (dangling-drop against the COMPLETE set).
                        links.add(new Link(LINK_TYPE + ":" + sourceId + "->" + targetId, sourceId, targetId,
                                LINK_TYPE, Confidence.EXACT, "node " + row.id + " references " + target,
                                Map.of("resolved", presentIds.contains(targetId)), PLUGIN_ID, "gen-fixture",
                                List.of(ev)));
                    }
                }
            });
            return links;
        });
    }

    private interface NodeFileConsumer {
        void accept(String relpath, List<String> lines);
    }

    private static void forEachNodeFile(Path projectRoot, NodeFileConsumer consumer) {
        try (Stream<Path> walk = Files.walk(projectRoot)) {
            walk.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(EXTENSION))
                    .sorted()
                    .forEach(p -> {
                        String rel = projectRoot.relativize(p).toString().replace('\\', '/');
                        try {
                            consumer.accept(rel, Files.readAllLines(p));
                        } catch (IOException ex) {
                            throw new UncheckedIOException(ex);
                        }
                    });
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private record Row(String id, String name, List<String> targets) {
    }

    private static Row parse(String line) {
        if (line == null || line.isBlank() || line.startsWith("#")) {
            return null;
        }
        String[] parts = line.split("\\|", -1);
        String id = parts[0].trim();
        if (id.isEmpty()) {
            return null;
        }
        String name = parts.length > 1 && !parts[1].isBlank() ? parts[1].trim() : id;
        List<String> targets = new ArrayList<>();
        if (parts.length > 2 && !parts[2].isBlank()) {
            for (String t : parts[2].split(",")) {
                if (!t.isBlank()) {
                    targets.add(t.trim());
                }
            }
        }
        return new Row(id, name, targets);
    }
}
