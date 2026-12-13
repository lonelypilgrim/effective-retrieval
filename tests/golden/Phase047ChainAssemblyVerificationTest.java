package golden;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 047 — Request-chain assembly verification (Phase C Task 10).
 *
 * <p>Integration tests proving that the existing graph engine traverses
 * the end-to-end chain {@code ftl.template / security.rule → struts.action
 * → spring.bean → mybatis.statement → db.table} (forward AND reverse)
 * against a synthetic fixture containing one of each artifact kind +
 * one of each link type emitted by Phase B/C plugins.
 *
 * <p>This test is the "killer legacy retrieval baseline demo" integration verification:
 * Phase C's individual unit tests cover each extractor in isolation;
 * 047 is the only test that exercises the full chain through the SAME
 * RetrievalService methods (traverse, tracePath) that MCP agents call.
 *
 * <p>Per plan Task 10: 5 acceptance tests + zero production LOC; test-only
 * feature with §IV exemption (precedent: Phase B 047 plan). Backs the
 * Phase C completion checklist demo "trace the workspace page end-to-end".
 */
class Phase047ChainAssemblyVerificationTest {

    @TempDir
    Path projectRoot;

    @Test
    void forwardChainStrutsToTableTraversesAllFourLinkTypes() {
        // Demo: struts.action → spring.bean → mybatis.statement → db.table
        // via bean.backs_action → injects → reads.
        RetrievalService service = wiredFixture();

        RetrievalService.TraverseResult result = service.traverse(
                new RetrievalService.TraverseQuery("struts.action:workspace",
                        "db.table:CUSTOMER", 5, 3, Set.of(),
                        RetrievalService.TraverseDirection.FORWARD));

        assertThat(result.paths()).hasSize(1);
        RetrievalService.TraversePath p = result.paths().get(0);
        assertThat(p.artifactIds()).containsExactly(
                "struts.action:workspace",
                "spring.bean:workspaceAction",
                "mybatis.statement:findCustomer",
                "db.table:CUSTOMER");
        assertThat(p.linkTypes()).containsExactly("bean.backs_action", "injects", "reads");
        assertThat(p.hopCount()).isEqualTo(3);
    }

    @Test
    void securityRuleProtectsActionViaReverseLink() {
        // Demo: "what protects /admin/workspace?" via security.protects (049).
        RetrievalService service = wiredFixture();

        RetrievalService.TraverseResult result = service.traverse(
                new RetrievalService.TraverseQuery("security.rule:admin",
                        "struts.action:workspace", 1, 1, Set.of("security.protects"),
                        RetrievalService.TraverseDirection.FORWARD));

        assertThat(result.paths()).hasSize(1);
        assertThat(result.paths().get(0).artifactIds())
                .containsExactly("security.rule:admin", "struts.action:workspace");
        assertThat(result.paths().get(0).linkTypes()).containsExactly("security.protects");
    }

    @Test
    void templateReferencedByActionViaReverseLink() {
        // Demo: "which actions render workspace.ftl?" via template.referenced_by (049).
        RetrievalService service = wiredFixture();

        RetrievalService.TraverseResult result = service.traverse(
                new RetrievalService.TraverseQuery("ftl.template:webapp/WEB-INF/ftl/workspace.ftl",
                        "struts.action:workspace", 1, 1, Set.of("template.referenced_by"),
                        RetrievalService.TraverseDirection.FORWARD));

        assertThat(result.paths()).hasSize(1);
        assertThat(result.paths().get(0).linkTypes()).containsExactly("template.referenced_by");
    }

    @Test
    void tableReadByStatementViaReverseLink() {
        // Demo: "what reads CUSTOMER?" via table.read_by (049 D12 split).
        RetrievalService service = wiredFixture();

        RetrievalService.TraverseResult result = service.traverse(
                new RetrievalService.TraverseQuery("db.table:CUSTOMER", null,
                        1, 5, Set.of("table.read_by"),
                        RetrievalService.TraverseDirection.FORWARD));

        assertThat(result.paths()).isNotEmpty();
        assertThat(result.paths()).extracting(p -> p.artifactIds().get(p.artifactIds().size() - 1))
                .contains("mybatis.statement:findCustomer");
        assertThat(result.paths()).extracting(RetrievalService.TraversePath::linkTypes)
                .allMatch(types -> types.contains("table.read_by"));
    }

    @Test
    void endToEndChainHitsAtLeastThreeLinkTypes() {
        // Phase C headline demo: trace the workspace page end-to-end. The full
        // chain spans bean.backs_action + injects + reads = 3 distinct link types.
        RetrievalService service = wiredFixture();

        RetrievalService.TraverseResult result = service.traverse(
                new RetrievalService.TraverseQuery("struts.action:workspace", "db.table:CUSTOMER",
                        5, 1, Set.of(), RetrievalService.TraverseDirection.FORWARD));

        assertThat(result.paths()).hasSize(1);
        long distinctLinkTypes = result.paths().get(0).linkTypes().stream().distinct().count();
        assertThat(distinctLinkTypes).isGreaterThanOrEqualTo(3);
    }

    /**
     * Synthetic fixture: 7 artifacts (one per Phase B/C kind) + 7 links
     * representing the large-enterprise-shaped chain.
     */
    private RetrievalService wiredFixture() {
        Artifact action = artifact("struts.action:workspace", "struts.action", "workspace",
                "src/main/resources/struts.xml");
        Artifact bean = artifact("spring.bean:workspaceAction", "spring.bean", "workspaceAction",
                "src/main/resources/applicationContext.xml");
        Artifact statement = artifact("mybatis.statement:findCustomer", "mybatis.statement",
                "findCustomer", "src/main/resources/mappers/CustomerMapper.xml");
        Artifact table = artifact("db.table:CUSTOMER", "db.table", "CUSTOMER",
                "src/main/resources/db/schema.sql");
        Artifact template = artifact("ftl.template:webapp/WEB-INF/ftl/workspace.ftl",
                "ftl.template", "workspace.ftl", "webapp/WEB-INF/ftl/workspace.ftl");
        Artifact rule = artifact("security.rule:admin", "security.rule", "admin",
                "src/main/resources/applicationContext-security.xml");
        Artifact js = artifact("js.file:src/main/static/js/workspace.js", "js.file", "workspace.js",
                "src/main/static/js/workspace.js");

        List<Artifact> artifacts = List.of(action, bean, statement, table, template, rule, js);

        // Forward links (044 + 040 plugins).
        Link usesBean = link(action.id(), bean.id(), "bean.backs_action", Confidence.INFERRED);
        Link injects = link(bean.id(), statement.id(), "injects", Confidence.EXACT);
        Link reads = link(statement.id(), table.id(), "reads", Confidence.INFERRED);
        Link rendersTemplate = link(action.id(), template.id(), "renders_template", Confidence.INFERRED);
        // 049 reverse links.
        Link protects = link(rule.id(), action.id(), "security.protects", Confidence.INFERRED);
        Link templateRefBy = link(template.id(), action.id(), "template.referenced_by", Confidence.INFERRED);
        Link tableReadBy = link(table.id(), statement.id(), "table.read_by", Confidence.INFERRED);
        // 045 D13 follow-up link.
        Link loadsJs = link(template.id(), js.id(), "template.loads_js", Confidence.INFERRED);

        List<Link> links = List.of(usesBean, injects, reads, rendersTemplate,
                protects, templateRefBy, tableReadBy, loadsJs);

        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, "047-gen");
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build("047-gen", "047-gen", artifacts, links));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot), new IndexingManifest("047-gen",
                artifacts.size(), Map.of(), List.of(), List.of(), "2026-05-25T00:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore, manifestStore,
                projectRoot);
    }

    private static Artifact artifact(String id, String kind, String name, String sourceLocation) {
        Evidence ev = new Evidence(producerFor(kind), sourceLocation, 1, 1, "", "fixture",
                Confidence.EXACT);
        return new Artifact(id, kind, "module", name, name, "Summary " + name, name,
                sourceLocation, Map.of(), producerFor(kind), "047-gen", List.of(ev));
    }

    private static String producerFor(String kind) {
        return switch (kind) {
            case "struts.action" -> "struts-xml";
            case "spring.bean" -> "spring-beans";
            case "mybatis.statement" -> "mybatis";
            case "db.table" -> "sql-schema";
            case "ftl.template" -> "freemarker";
            case "security.rule" -> "spring-security";
            case "js.file" -> "javascript";
            default -> "test";
        };
    }

    private static Link link(String source, String target, String type, Confidence confidence) {
        Evidence ev = new Evidence("test", "fixture/link.xml", 1, 1, "", "fixture link",
                confidence);
        return new Link(source + ":" + type + ":" + target, source, target, type,
                confidence, "test link " + type, Map.of(), "test", "047-gen", List.of(ev));
    }
}
