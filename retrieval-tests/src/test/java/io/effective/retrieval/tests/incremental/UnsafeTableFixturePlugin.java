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
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Feature 162 (T013/FR-008(b)): a NON-per-file-safe producer of a {@code db.table} id that DELIBERATELY
 * CONVERGES with a per-file-safe producer's id (jpa-hibernate's {@code db.table:CUSTOMERS}). It is the
 * UNSAFE half of the cross-safety-boundary converging-id case: it derives the id from an aggregate scan
 * of ALL {@code *.tbl} files (cross-file → NOT per-file-safe, declares no PER_FILE_SAFE token), so on the
 * incremental path it re-extracts fresh while jpa's same-id table reloads from the cache. The
 * order-independent dedup MUST pick the same canonical survivor + merged evidence as a full rebuild.
 */
public final class UnsafeTableFixturePlugin implements RetrievalPlugin {

    static final String PLUGIN_ID = "spring-beans"; // does NOT declare PER_FILE_SAFE (intrinsically unsafe)
    static final String EXTENSION = ".tbl";

    @Override
    public PluginDescriptor descriptor() {
        return new PluginDescriptor(PLUGIN_ID, "0.1.0", List.of(), List.of(),
                List.of("db.table"), List.of(), List.of(), List.of(), List.of(), List.of());
    }

    @Override
    public List<ArtifactExtractor> artifactExtractors() {
        return List.of((projectRoot, context) -> {
            // Aggregate over ALL .tbl files (cross-file dependency → unsafe): emit one db.table per
            // declared table name, attributed to the FIRST .tbl file but derived from the whole set.
            List<Path> tblFiles = new java.util.ArrayList<>();
            try (Stream<Path> walk = Files.walk(projectRoot)) {
                walk.filter(Files::isRegularFile)
                        .filter(p -> p.getFileName().toString().endsWith(EXTENSION))
                        .sorted()
                        .forEach(tblFiles::add);
            } catch (IOException ex) {
                throw new UncheckedIOException(ex);
            }
            if (tblFiles.isEmpty()) {
                return List.of();
            }
            String firstRel = projectRoot.relativize(tblFiles.get(0)).toString().replace('\\', '/');
            java.util.Set<String> tables = new java.util.TreeSet<>();
            for (Path p : tblFiles) {
                try {
                    for (String line : Files.readAllLines(p)) {
                        String t = line.trim();
                        if (!t.isEmpty()) {
                            tables.add(t.toUpperCase());
                        }
                    }
                } catch (IOException ex) {
                    throw new UncheckedIOException(ex);
                }
            }
            List<Artifact> artifacts = new java.util.ArrayList<>();
            for (String table : tables) {
                Evidence ev = new Evidence(PLUGIN_ID, firstRel, 1, 1, "table " + table,
                        "aggregate table declaration", Confidence.HEURISTIC);
                artifacts.add(new Artifact("db.table:" + table, "db.table", "root", table,
                        table, "Database table " + table, "table " + table, firstRel,
                        Map.of("origin", "tbl-aggregate"), PLUGIN_ID, "gen-fixture", List.of(ev)));
            }
            return artifacts;
        });
    }
}
