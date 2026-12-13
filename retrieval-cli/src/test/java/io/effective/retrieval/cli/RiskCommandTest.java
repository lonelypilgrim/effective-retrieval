package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.fixcontext.ChangePacketWire;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket;
import io.effective.retrieval.core.runtime.fixcontext.FixContextService;
import io.effective.retrieval.core.runtime.fixcontext.risk.RiskBlock;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 181 (FR-012, SC-007) — the CLI {@code risk} operator returns the SAME risk block the MCP tools embed:
 * its wire {@code .equals} the {@code risk} sub-map of the same subject's {@code assemble_fix_context} payload
 * (one service path), and NO new MCP tool/schema is registered (the surface is CLI-only).
 */
class RiskCommandTest {

    private static final String GEN = "gen-1";
    private static final String SUBJECT = "java.method:com.example.Obs#setPerson(Person)";
    private static final String TYPE = "java.class:com.example.Obs";
    private static final String TYPE_FQN = "com.example.Obs";

    private Path indexedRoot(Path root) throws Exception {
        List<Artifact> artifacts = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        artifacts.add(art(SUBJECT, "java.method", "setPerson"));
        artifacts.add(art(TYPE, "java.class", TYPE_FQN));
        artifacts.add(art("jpa.entity:" + TYPE_FQN, "jpa.entity", TYPE_FQN));
        artifacts.add(art("db.table:obs", "db.table", "obs"));
        links.add(link(TYPE, SUBJECT, "declares"));
        links.add(link("jpa.entity:" + TYPE_FQN, "db.table:obs", "maps_to"));
        for (int i = 0; i < 30; i++) {
            String caller = "java.method:com.example.C" + i + "#x()";
            artifacts.add(art(caller, "java.method", "x" + i));
            links.add(link(caller, SUBJECT, "calls"));
        }
        GraphSnapshot snapshot = new GraphSnapshotStore().build(GEN, GEN, artifacts, links);
        Path snapshotPath = IndexingCoordinator.graphSnapshotPath(root);
        Files.createDirectories(snapshotPath.getParent());
        new GraphSnapshotStore().save(snapshotPath, snapshot);
        return root;
    }

    @Test
    void riskWireEqualsTheFixContextRiskSubMap(@TempDir Path root) throws Exception {
        indexedRoot(root);
        FixContextService service = new FixContextService();
        GraphSnapshotStore store = new GraphSnapshotStore();

        RiskBlock standalone = service.risk(root, SUBJECT, store);
        FixContextPacket packet = service.assemble(root, SUBJECT, store);

        Map<String, Object> standaloneWire = ChangePacketWire.riskWire(standalone);
        @SuppressWarnings("unchecked")
        Map<String, Object> embedded = (Map<String, Object>) ChangePacketWire.toWire(packet).get("risk");

        assertThat(standaloneWire).isEqualTo(embedded);
    }

    @Test
    void noNewMcpRiskToolSchemaIsRegistered() {
        // FR-012/SC-007: the standalone risk surface is CLI-only — no risk MCP tool schema resource exists.
        Path mcpToolsDir = Path.of("..", "retrieval-mcp", "src", "main", "resources", "mcp", "tools");
        if (Files.isDirectory(mcpToolsDir)) {
            try (var paths = Files.list(mcpToolsDir)) {
                assertThat(paths.map(p -> p.getFileName().toString()))
                        .noneMatch(name -> name.equals("risk.json") || name.startsWith("risk_")
                                || name.equals("risk.yaml"));
            } catch (Exception ex) {
                throw new RuntimeException(ex);
            }
        }
    }

    private static Artifact art(String id, String kind, String name) {
        return new Artifact(id, kind, "root", name, name, name, name, "a/" + name + ".java",
                Map.of(), "test", GEN,
                List.of(new Evidence("test", "a/" + name + ".java", 1, 1, "s", "fixture", Confidence.EXACT)));
    }

    private static Link link(String sourceId, String targetId, String type) {
        return new Link(type + ":" + sourceId + "->" + targetId, sourceId, targetId, type, Confidence.EXACT,
                "fixture-link", Map.of(), "test", GEN,
                List.of(new Evidence("test", "Link.java", 1, 1, "s", "fixture", Confidence.EXACT)));
    }
}
