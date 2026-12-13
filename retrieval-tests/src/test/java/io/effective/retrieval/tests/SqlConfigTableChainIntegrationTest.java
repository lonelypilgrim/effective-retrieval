package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.trace.TableTraceResult;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.plugin.lexicaljoin.LexicalLinkTypes;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 288 (T008, AC-013/AC-013a, SC-003) — cross-plugin GENERATED-graph integration proving the
 * full chain {@code java.method -> (287) config.property -> (288) db.table}: a java.method with a
 * distinctive literal {@code C_RESOURCES_READ}, a {@code config.property} with
 * {@code key=C_RESOURCES_READ} whose value is a SELECT naming {@code CMS_RESOURCES}.
 *
 * <p>{@code impact(originId)} walks BACKWARD (reverse reachability: what reaches/depends on the
 * origin). Asserts the 288 {@code reads} hop (config.property -&gt; db.table) is visible under DEFAULT
 * retrieval flags via the REVERSE {@code impact(table)} walk, which reaches {@code config.property} by
 * default (288 not gated) and additionally reaches {@code java.method} only with
 * {@code includeLexical=true} (287 IS gated) — the full java.method -&gt; config.property -&gt; db.table
 * path renders only under {@code includeLexical=true}. The complementary REVERSE {@code impact(property)}
 * walk shows the SAME 287 gating from the property's own perspective (java.method absent by default,
 * present with includeLexical). {@code trace_boundary_flow {tableName}} resolves (no
 * {@code table.no_match}) under default flags (SC-003).
 *
 * <p>NOTE (documented scope decision): {@code TableTraceResult.statementReadersWriters()} is a
 * MyBatis-idiom-SPECIFIC read model — {@code TableSectionWalker.myBatisSection} walks ONLY the
 * {@code table.read_by}/{@code table.written_by} reverse links that {@code SqlSchemaReverseLinkExtractor}
 * mints from a {@code mybatis.statement}'s {@code sqlType}/{@code tables} fields (hard-gated by kind in
 * {@code SqlSchemaRetrievalPlugin}). A {@code config.property} source structurally cannot appear there
 * without extending {@code retrieval-plugin-sql-schema} to recognize a new kind — OUT OF 288's approved
 * scope (properties-plugin + core-api only; no sql-schema change is in plan.md's Files Touched or
 * Complexity Tracking). The SAME limitation applies to feature 263's OFBiz {@code reads}/{@code writes}
 * edges: {@code OfbizEntityBoundaryFlowRuntimeTest} likewise proves boundary-flow reachability via
 * {@code traceFromTable} resolving (no {@code table.no_match}) plus a direct graph/{@code impact} check,
 * NOT via {@code statementReadersWriters}. This test follows that identical, established precedent.
 */
class SqlConfigTableChainIntegrationTest {

    @TempDir
    Path projectRoot;

    private static final String CMS_RESOURCES_TABLE =
            "db.table:catalog=@missing;schema=@missing;table=u:CMS_RESOURCES";
    private static final String CONFIG_PROPERTY_ID = "config.property:C_RESOURCES_READ";
    private static final String JAVA_METHOD_ID = "java.method:com.acme.ResourceDao#lookup()";

    private void writeAndIndex() throws Exception {
        write("src/main/java/com/acme/ResourceDao.java",
                "package com.acme;\n"
                        + "public class ResourceDao {\n"
                        + "  void lookup() {\n"
                        + "    String key = \"C_RESOURCES_READ\";\n"
                        + "  }\n"
                        + "}\n");
        write("src/main/resources/opencms.properties",
                "C_RESOURCES_READ=SELECT id FROM CMS_RESOURCES\n");

        List<RetrievalPlugin> plugins = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get).toList();
        new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins).index(projectRoot);
    }

    private void write(String relative, String content) throws Exception {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private GraphSnapshot snapshot() {
        return new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot));
    }

    private RetrievalService service() {
        return new RetrievalService(null, new LuceneArtifactSearch(), new GraphTraversalService(),
                new GraphSnapshotStore(), new IndexingManifestStore(), projectRoot);
    }

    @Test
    void generatedGraphCarriesTheSpecific288ReadsHopFromConfigPropertyToTheMintedTable() throws Exception {
        writeAndIndex();
        GraphSnapshot snapshot = snapshot();

        List<Link> reads288 = new ArrayList<>();
        snapshot.linksUnboundedScan().forEach(l -> {
            if (CONFIG_PROPERTY_ID.equals(l.sourceId()) && CMS_RESOURCES_TABLE.equals(l.targetId())
                    && "reads".equals(l.type())) {
                reads288.add(l);
            }
        });
        assertThat(reads288).singleElement().satisfies(l -> {
            assertThat(l.sourceId()).isEqualTo(CONFIG_PROPERTY_ID);
            assertThat(l.targetId()).isEqualTo(CMS_RESOURCES_TABLE);
            assertThat(l.type()).isEqualTo("reads");
            assertThat(l.producer()).isEqualTo("sqlconfig");
        });
        assertThat(snapshot.artifact(CMS_RESOURCES_TABLE)).isPresent();
    }

    @Test
    void the288HopIsDefaultVisibleWhileThe287HopIsGatedByIncludeLexical() throws Exception {
        writeAndIndex();
        RetrievalService service = service();

        // impact() walks BACKWARD (reverse reachability: who reaches/depends on the origin). From the
        // property, only the GATED 287 hop (java.method -> property) is backward-reachable, so it must
        // stay absent under default flags and appear only with includeLexical=true (287 precedent).
        ImpactResult defaultFromProperty = service.impact(
                new ImpactQuery(CONFIG_PROPERTY_ID, RetrievalControls.defaults(), null));
        assertThat(defaultFromProperty.impacted()).extracting(ImpactHop::artifactId)
                .doesNotContain(JAVA_METHOD_ID);
        ImpactResult lexicalFromProperty = service.impact(new ImpactQuery(CONFIG_PROPERTY_ID,
                RetrievalControls.defaults().withIncludeLexical(true), null));
        assertThat(lexicalFromProperty.impacted()).extracting(ImpactHop::artifactId)
                .contains(JAVA_METHOD_ID);

        // REVERSE from the table, default flags: config.property (288, default-visible) is reached, but
        // java.method (287, lexical-gated) is NOT — the full chain is incomplete under default flags.
        ImpactResult defaultFromTable = service.impact(
                new ImpactQuery(CMS_RESOURCES_TABLE, RetrievalControls.defaults(), null));
        assertThat(defaultFromTable.impacted()).extracting(ImpactHop::artifactId)
                .contains(CONFIG_PROPERTY_ID)
                .doesNotContain(JAVA_METHOD_ID);

        // REVERSE from the table, includeLexical=true: the full java.method -> config.property ->
        // db.table path now renders (287 hop unblocked; 288 hop was never gated).
        ImpactResult lexicalFromTable = service.impact(new ImpactQuery(CMS_RESOURCES_TABLE,
                RetrievalControls.defaults().withIncludeLexical(true), null));
        assertThat(lexicalFromTable.impacted()).extracting(ImpactHop::artifactId)
                .contains(CONFIG_PROPERTY_ID, JAVA_METHOD_ID);
    }

    @Test
    void traceBoundaryFlowResolvesTheTableUnderDefaultFlagsInsteadOfTableNoMatch() throws Exception {
        writeAndIndex();
        RetrievalService service = service();

        TableTraceResult trace = service.traceFromTable("CMS_RESOURCES", RetrievalControls.defaults(), null);

        assertThat(trace.envelope().diagnostics()).extracting(Diagnostic::code)
                .doesNotContain("table.no_match", "table.ambiguous");
    }

    @Test
    void the287LexicalJoinLinkIsAlsoPresentInTheGeneratedGraph() throws Exception {
        writeAndIndex();
        GraphSnapshot snapshot = snapshot();

        List<Link> resolvesConfigKey = new ArrayList<>();
        snapshot.linksUnboundedScan().forEach(l -> {
            if (LexicalLinkTypes.RESOLVES_CONFIG_KEY.equals(l.type())) {
                resolvesConfigKey.add(l);
            }
        });
        assertThat(resolvesConfigKey).singleElement().satisfies(l -> {
            assertThat(l.sourceId()).isEqualTo(JAVA_METHOD_ID);
            assertThat(l.targetId()).isEqualTo(CONFIG_PROPERTY_ID);
        });
    }

    /**
     * The primary fixture above exercises the READ direction end-to-end; this dedicated fixture proves
     * the WRITE direction is EQUALLY default-visible (FR-003/FR-006 write-link parity — a distinct
     * verb-routing code path from the read case, not merely a relabeled copy).
     */
    @Test
    void theWritesHopIsAlsoDefaultVisibleForAnInsertShapedProperty() throws Exception {
        write("src/main/resources/opencms-audit.properties",
                "db.audit.log=INSERT INTO CMS_LOG (id) VALUES (1)\n");
        List<RetrievalPlugin> plugins = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get).toList();
        new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins).index(projectRoot);

        String cmsLogTable = "db.table:catalog=@missing;schema=@missing;table=u:CMS_LOG";
        RetrievalService service = service();
        ImpactResult defaultFromTable = service.impact(
                new ImpactQuery(cmsLogTable, RetrievalControls.defaults(), null));

        assertThat(defaultFromTable.impacted()).extracting(ImpactHop::linkType).contains("writes");
        assertThat(defaultFromTable.impacted()).extracting(ImpactHop::artifactId)
                .contains("config.property:db.audit.log");
    }
}
