package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.trace.TableTraceResult;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.plugin.java.JavaSourceRetrievalPlugin;
import io.effective.retrieval.plugin.ofbiz.OfbizRetrievalPlugin;
import io.effective.retrieval.plugin.sql.SqlSchemaRetrievalPlugin;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 256 — US1 (FR-012/SC-005/RC-003, Constitution V). End-to-end boundary-flow proof: after
 * indexing a combined OFBiz corpus (one modeled {@code <entity>} reached by BOTH a delegator
 * {@code findOne} and a {@code create}) the minted {@code db.table} root is reached from caller
 * java.method(s) via BOTH a {@code reads} AND a {@code writes} hop, driven through the SHARED service
 * oracle {@link RetrievalService#traceFromTable} (the layer both MCP {@code trace_boundary_flow} and
 * CLI {@code trace-boundary-flow} call). The {@code writes} hop is asserted explicitly to guard silent
 * write-edge loss. Adapter-level MCP/CLI tests are out of scope (the service layer is the single oracle).
 *
 * <p>The combined corpus is written INLINE into the {@code @TempDir} project root via
 * {@link RuntimeEntrypointFixture} (NOT loaded from the plugin's own test-resources), so the runtime
 * fixture is self-contained.
 */
class OfbizEntityBoundaryFlowRuntimeTest {
    @TempDir
    Path projectRoot;

    private static final String PARTY_TABLE =
            "db.table:catalog=@missing;schema=@missing;table=u:PARTY";

    private void index() {
        new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(),
                List.of(new OfbizRetrievalPlugin(), new JavaSourceRetrievalPlugin(),
                        new SqlSchemaRetrievalPlugin()))
                .index(projectRoot);
    }

    private GraphSnapshot snapshot() {
        return new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot));
    }

    private RetrievalService service() {
        return new RetrievalService(null, new LuceneArtifactSearch(), new GraphTraversalService(),
                new GraphSnapshotStore(), new IndexingManifestStore(), projectRoot);
    }

    @Test
    void traceFromTableReachesPartyViaBothAReadsAndAWritesHop() throws Exception {
        RuntimeEntrypointFixture fixture = RuntimeEntrypointFixture.at(projectRoot);
        // The modeled <entity> (entitymodel*.xml activates the plugin).
        fixture.writeFile("entitydef/entitymodel.xml",
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<entitymodel>\n"
                        + "  <entity entity-name=\"Party\">\n"
                        + "    <field name=\"partyId\" type=\"id\"/>\n"
                        + "  </entity>\n"
                        + "</entitymodel>\n");
        // The delegator caller: Party is reached by BOTH a read (findOne) AND a write (create).
        fixture.writeFile("src/main/java/com/example/dao/PartyDao.java",
                "package com.example.dao;\n"
                        + "import org.apache.ofbiz.entity.Delegator;\n"
                        + "public class PartyDao {\n"
                        + "    private final Delegator delegator;\n"
                        + "    public PartyDao(Delegator delegator) { this.delegator = delegator; }\n"
                        + "    public Object read(String id) {\n"
                        + "        return delegator.findOne(\"Party\", false, \"partyId\", id);\n"
                        + "    }\n"
                        + "    public void write(String id) {\n"
                        + "        delegator.create(\"Party\", \"partyId\", id);\n"
                        + "    }\n"
                        + "}\n");

        index();

        // 1. Graph proof: BOTH a reads AND a writes link target the PARTY table and resolve (no dangling).
        GraphSnapshot snapshot = snapshot();
        List<Link> toParty = new ArrayList<>();
        snapshot.linksUnboundedScan().forEach(l -> {
            if (PARTY_TABLE.equals(l.targetId()) && ("reads".equals(l.type()) || "writes".equals(l.type()))) {
                toParty.add(l);
            }
        });
        assertThat(toParty).extracting(Link::type).contains("reads", "writes");
        assertThat(toParty).allSatisfy(l -> assertThat(snapshot.artifact(l.targetId())).isPresent());
        // Each edge source is a real java.method node (sourceId parity holds).
        assertThat(toParty).allSatisfy(l -> assertThat(snapshot.artifact(l.sourceId())).isPresent());

        // 2. Service-oracle proof: traceFromTable("party") resolves (NOT table.no_match).
        RetrievalService service = service();
        TableTraceResult trace = service.traceFromTable("party", RetrievalControls.defaults(), null);
        assertThat(trace.envelope().diagnostics()).extracting(Diagnostic::code)
                .doesNotContain("table.no_match", "table.ambiguous");

        // 3. impact() on the table reaches caller methods via BOTH reads AND writes (writes asserted
        //    explicitly to guard silent write-edge loss).
        ImpactResult impact = service.impact(PARTY_TABLE);
        assertThat(impact.impacted()).isNotEmpty();
        assertThat(impact.impacted()).extracting(h -> h.linkType()).contains("reads");
        assertThat(impact.impacted()).extracting(h -> h.linkType()).contains("writes");
    }
}
