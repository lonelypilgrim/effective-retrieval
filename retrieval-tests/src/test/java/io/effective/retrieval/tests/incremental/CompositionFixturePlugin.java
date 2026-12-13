package io.effective.retrieval.tests.incremental;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Feature 165 (T013): the CROSS-FILE CONTENT-COMPOSITION fixture — the case the rejected provenance/
 * source-path changed-set MISSES (FR-002a, case iv). It is a NON-per-file-safe producer (declares no
 * {@code PER_FILE_SAFE} token, so it re-extracts fully every run, like spring re-extracting all {@code .java}
 * on a {@code .java} edit). It scans ALL {@code .node} files and emits ONE composed artifact
 * {@code comp:CHILD} whose {@code searchableText} is composed from a DIFFERENT file's line:
 *
 * <ul>
 *   <li>the {@code CHILD} node line determines the artifact's owning file + evidence sourcePath;</li>
 *   <li>the {@code PARENT} node line (typically in ANOTHER file) determines part of the artifact's
 *       composed {@code searchableText} (analogous to a spring endpoint's full path being composed from a
 *       parent class's {@code @RequestMapping}).</li>
 * </ul>
 *
 * <p>So editing the PARENT file's node name changes {@code comp:CHILD}'s served content, but
 * {@code comp:CHILD}'s evidence path is the CHILD file — a provenance/source-path diff keyed on the changed
 * (parent) file's produced ids would NOT include {@code comp:CHILD}, yielding a silent stale doc. The
 * content fingerprint compares the actual composed content, so {@code comp:CHILD} IS in the changed
 * write-set (re-written) — the point the test proves.
 */
public final class CompositionFixturePlugin implements RetrievalPlugin {

    static final String PLUGIN_ID = "spring-mvc"; // intrinsically unsafe (no PER_FILE_SAFE token)
    static final String COMP_KIND = "comp.endpoint";
    static final String EXTENSION = ".node";
    static final String PARENT_ID = "PARENT";
    static final String CHILD_ID = "CHILD";

    @Override
    public PluginDescriptor descriptor() {
        return new PluginDescriptor(PLUGIN_ID, "0.1.0", List.of(), List.of(),
                List.of(COMP_KIND), List.of(), List.of(), List.of(), List.of(), List.of());
    }

    @Override
    public List<ArtifactExtractor> artifactExtractors() {
        return List.of((projectRoot, context) -> {
            // Aggregate scan over ALL .node files (cross-file → unsafe). Find the PARENT line (its name is
            // composed into the child's content) and the CHILD line (it owns the artifact + evidence path).
            Map<String, Line> parentLine = new LinkedHashMap<>();
            Map<String, Line> childLine = new LinkedHashMap<>();
            try (Stream<Path> walk = Files.walk(projectRoot)) {
                walk.filter(Files::isRegularFile)
                        .filter(p -> p.getFileName().toString().endsWith(EXTENSION))
                        .sorted()
                        .forEach(p -> {
                            String rel = projectRoot.relativize(p).toString().replace('\\', '/');
                            try {
                                int lineNo = 0;
                                for (String raw : Files.readAllLines(p)) {
                                    lineNo++;
                                    String line = raw.trim();
                                    if (line.isEmpty() || line.startsWith("#")) {
                                        continue;
                                    }
                                    String[] parts = line.split("\\|", -1);
                                    String id = parts[0].trim();
                                    String name = parts.length > 1 && !parts[1].isBlank()
                                            ? parts[1].trim() : id;
                                    if (PARENT_ID.equals(id)) {
                                        parentLine.put(id, new Line(rel, lineNo, name));
                                    } else if (CHILD_ID.equals(id)) {
                                        childLine.put(id, new Line(rel, lineNo, name));
                                    }
                                }
                            } catch (IOException ex) {
                                throw new UncheckedIOException(ex);
                            }
                        });
            } catch (IOException ex) {
                throw new UncheckedIOException(ex);
            }
            Line child = childLine.get(CHILD_ID);
            Line parent = parentLine.get(PARENT_ID);
            if (child == null) {
                return List.of();
            }
            // The composed content depends on the PARENT (a DIFFERENT file) but the evidence is the CHILD's.
            String parentName = parent == null ? "<none>" : parent.name;
            String composed = parentName + "/" + child.name;
            Evidence ev = new Evidence(PLUGIN_ID, child.rel, child.lineNo, child.lineNo,
                    composed, "composed endpoint", Confidence.EXACT);
            List<Artifact> artifacts = new ArrayList<>();
            artifacts.add(new Artifact(COMP_KIND + ":" + child.name, COMP_KIND, "root", child.name,
                    composed, "endpoint " + composed, composed, child.rel,
                    Map.of("composedFrom", parentName), PLUGIN_ID, "gen-fixture", List.of(ev)));
            return artifacts;
        });
    }

    private record Line(String rel, int lineNo, String name) {
    }
}
