package io.effective.retrieval.tests.contract;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.MigrationRiskFields;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.tests.chain.ChainFixtureLoader;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EdgeDirectionContractTest {
    private static final Set<String> COVERED_LINK_TYPES = Set.of(
            "bean.backs_action",
            "injects",
            "configured_as",
            "class.implements_statement",
            "reads",
            "writes",
            MigrationRiskFields.HAS_RISK);

    @TempDir
    static Path projectRoot;

    private static GraphFactVerifier verifier;
    private static GraphSnapshot snapshot;
    private static ChainFixtureLoader.ChainConstants ids;
    private static String graphGenerationId;

    @BeforeAll
    static void indexChainFixtureOnce() {
        ChainFixtureLoader.Loaded loaded = ChainFixtureLoader.loadInto(projectRoot);
        ids = loaded.constants();
        snapshot = new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot));
        verifier = GraphFactVerifier.of(snapshot);
        graphGenerationId = snapshot.graphGenerationId();
    }

    @Test
    void emitsCanonicalForwardDirectionsForCoveredLinkTypes() {
        verifier.assertLink("struts action backs to Spring handler bean",
                GraphFactVerifier.link(ids.strutsActionWorkspace(), ids.beanWorkspaceAction(), "bean.backs_action")
                        .producer("struts-xml")
                        .generationId("graph-1")
                        .confidence(Confidence.EXACT)
                        // Feature 504: the <action> start tag spans lines 7-9; the link cites its '<' line.
                        .evidence("src/main/resources/struts-config.xml", 7, 7));
        verifier.assertLink("handler bean injects document service bean",
                GraphFactVerifier.link(ids.beanWorkspaceAction(), ids.beanDocumentService(), "injects")
                        .producer("spring.xml")
                        .generationId(graphGenerationId)
                        .confidence(Confidence.EXACT)
                        .evidence("src/main/resources/applicationContext-services.xml", 8, 8));
        verifier.assertLink("handler bean configures Java action class",
                GraphFactVerifier.link(ids.beanWorkspaceAction(), ids.javaClassWorkspaceAction(), "configured_as")
                        .producer("spring-beans")
                        .generationId(graphGenerationId)
                        .confidence(Confidence.EXACT)
                        .evidence("src/main/resources/applicationContext-services.xml", 7, 9));
        verifier.assertLink("DAO class implements getDocuments mapper statement",
                GraphFactVerifier.link(ids.javaClassDocumentDao(), ids.stmtGetDocuments(),
                                "class.implements_statement")
                        .producer("mybatis")
                        .generationId("graph-1")
                        .confidence(Confidence.EXACT)
                        .evidence("src/main/resources/mappers/DocumentMapper.xml", 5, 5));
        verifier.assertLink("select statement reads DOCUMENT table",
                GraphFactVerifier.link(ids.stmtGetDocuments(), ids.tableDocument(), "reads")
                        .producer("mybatis")
                        .generationId("graph-1")
                        .confidence(Confidence.INFERRED)
                        .evidence("src/main/resources/mappers/DocumentMapper.xml", 5, 7));
        verifier.assertLink("update statement writes DOCUMENT table",
                GraphFactVerifier.link(ids.stmtMarkRead(), ids.tableDocument(), "writes")
                        .producer("mybatis")
                        .generationId("graph-1")
                        .confidence(Confidence.INFERRED)
                        .evidence("src/main/resources/mappers/DocumentMapper.xml", 8, 10));
        verifier.assertLink("Struts action has migration risk",
                GraphFactVerifier.link(ids.strutsActionWorkspace(), strutsRiskId(), MigrationRiskFields.HAS_RISK)
                        .producer("struts-xml")
                        .generationId("graph-1")
                        .confidence(Confidence.EXACT)
                        // Feature 504: the <action> start tag spans lines 7-9; the link cites its '<' line.
                        .evidence("src/main/resources/struts-config.xml", 7, 7));
    }

    @Test
    void forbidsReverseDuplicatesForCoveredForwardLinks() {
        verifier.assertNoLink("bean.backs_action is action to bean, not bean to action",
                ids.beanWorkspaceAction(), ids.strutsActionWorkspace(), "bean.backs_action");
        verifier.assertNoLink("injects is dependent bean to dependency bean, not reverse",
                ids.beanDocumentService(), ids.beanWorkspaceAction(), "injects");
        verifier.assertNoLink("configured_as is bean to class, not class to bean",
                ids.javaClassWorkspaceAction(), ids.beanWorkspaceAction(), "configured_as");
        verifier.assertNoLink("reads is statement to table; table reverse uses table.read_by if materialized",
                ids.tableDocument(), ids.stmtGetDocuments(), "reads");
        verifier.assertNoLink("writes is statement to table; table reverse uses table.written_by if materialized",
                ids.tableDocument(), ids.stmtMarkRead(), "writes");
        verifier.assertNoLink("has_risk is source artifact to migration.risk, not reverse",
                strutsRiskId(), ids.strutsActionWorkspace(), MigrationRiskFields.HAS_RISK);
    }

    @Test
    void coveredSemanticTuplesAreNotDuplicatedOrMergedSilently() {
        Map<SemanticTuple, List<Link>> byTuple = new HashMap<>();
        for (Link link : snapshot.linksUnboundedScan()) {
            if (COVERED_LINK_TYPES.contains(link.type())) {
                byTuple.computeIfAbsent(SemanticTuple.from(link), ignored -> new ArrayList<>()).add(link);
            }
        }

        Map<SemanticTuple, List<String>> duplicates = new HashMap<>();
        Map<String, List<String>> mergedEvidence = new HashMap<>();
        for (Map.Entry<SemanticTuple, List<Link>> entry : byTuple.entrySet()) {
            if (entry.getValue().size() > 1) {
                duplicates.put(entry.getKey(), entry.getValue().stream().map(Link::id).toList());
            }
            Link link = entry.getValue().getFirst();
            if (link.evidence().size() > 1) {
                mergedEvidence.put(link.id(), link.evidence().stream()
                        .map(evidence -> evidence.sourcePath() + ":" + evidence.lineStart() + "-" + evidence.lineEnd())
                        .toList());
            }
        }

        assertThat(duplicates).as("covered semantic link tuples must be unique").isEmpty();
        assertThat(mergedEvidence).as("covered links have no documented merged-evidence duplicate policy").isEmpty();
    }

    private record SemanticTuple(
            String sourceId,
            String targetId,
            String type,
            Confidence confidence,
            String producer
    ) {
        private static SemanticTuple from(Link link) {
            return new SemanticTuple(
                    link.sourceId(),
                    link.targetId(),
                    link.type(),
                    link.confidence(),
                    link.producer());
        }
    }

    private static String strutsRiskId() {
        return ArtifactIds.migrationRisk(MigrationRiskFields.CATEGORY_LEGACY_FRAMEWORK,
                ids.strutsActionWorkspace(), "struts.action.legacy-framework");
    }
}
