package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.plugin.entrypointxml.EntrypointXmlRetrievalPlugin;
import io.effective.retrieval.plugin.freemarker.FreeMarkerRetrievalPlugin;
import io.effective.retrieval.plugin.java.JavaSourceRetrievalPlugin;
import io.effective.retrieval.plugin.jpa.JpaHibernateRetrievalPlugin;
import io.effective.retrieval.plugin.mybatis.MyBatisRetrievalPlugin;
import io.effective.retrieval.plugin.ofbiz.OfbizRetrievalPlugin;
import io.effective.retrieval.plugin.ofbiz.testdef.OfbizTestdefRetrievalPlugin;
import io.effective.retrieval.plugin.security.SpringSecurityRetrievalPlugin;
import io.effective.retrieval.plugin.spring.SpringBeansRetrievalPlugin;
import io.effective.retrieval.plugin.struts.StrutsXmlRetrievalPlugin;
import io.effective.retrieval.plugin.webxml.WebXmlRetrievalPlugin;
import io.effective.retrieval.plugin.xmlfallback.XmlFallbackRetrievalPlugin;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 504 (T017, TQ-006): index the synthetic {@link XmlStartTagLinesFixture} with every
 * XML producer it exercises, and pin every stored evidence record that cites an XML file.
 *
 * <p>Each key is an artifact or link id exactly as the merge base {@code db7f2a7f6} stored it
 * (FR-006: no id changes; see {@code specs/504-xml-start-tag-lines/evidence/fixture-probe-merge-base.txt}).
 * Each value is {@code producer path [lineStart,lineEnd] precision} after the fix, by the spec's
 * producer classes:
 * <ul>
 *   <li>element range: opening {@code <} line .. closing-tag line, precision unchanged;</li>
 *   <li>start tag only: {@code [<, tag end]}, {@code EXACT_RANGE} when they differ;</li>
 *   <li>derived single line ({@code migration.risk} and its {@code has_risk} link): the
 *       corrected start;</li>
 *   <li>links that copy their source's evidence: the source's corrected evidence; links that take
 *       only their source's first line (web-xml): that corrected line, {@code EXACT_LINE}.</li>
 * </ul>
 * One-line start tags (ping, /public/**, countOrders, orderRepository) are the byte-identical
 * controls. The T024 fold widened the fixture to all ten XML producers and the link consumers that
 * read a source's line (renders_template / template.referenced_by from a Struts 1 forward,
 * bean.backs_action, security.protects, the testdef link), added the standard MyBatis DOCTYPE, and
 * put two FR-010 documents through the pipeline; their records equal the merge base's. Every id
 * and every unchanged value was measured on {@code db7f2a7f6} with this fixture.
 */
class XmlStartTagLinesFixtureIndexTest {

    private static final String REG = XmlStartTagLinesFixture.REGISTRY;
    private static final String STR = XmlStartTagLinesFixture.STRUTS;
    private static final String SEC = XmlStartTagLinesFixture.SECURITY;
    private static final String WEB = XmlStartTagLinesFixture.WEB_XML;
    private static final String MAP = XmlStartTagLinesFixture.MAPPER;
    private static final String BNS = XmlStartTagLinesFixture.BEANS;
    private static final String SET = XmlStartTagLinesFixture.SETTINGS;
    private static final String STR1 = XmlStartTagLinesFixture.STRUTS1;
    private static final String IMAP = XmlStartTagLinesFixture.DOCTYPE_MAPPER;
    private static final String HBM = XmlStartTagLinesFixture.HBM;
    private static final String EM = XmlStartTagLinesFixture.ENTITYMODEL;
    private static final String EMG = XmlStartTagLinesFixture.ENTITYMODEL_GHOST;
    private static final String TD = XmlStartTagLinesFixture.TESTDEF;
    private static final String TDG = XmlStartTagLinesFixture.TESTDEF_GHOST;
    private static final String FTL = XmlStartTagLinesFixture.TEMPLATE;
    private static final String T = "db.table:catalog=@missing;schema=@missing;table=u:";

    @TempDir
    Path root;

    static List<RetrievalPlugin> plugins() {
        return List.of(new JavaSourceRetrievalPlugin(), new EntrypointXmlRetrievalPlugin(),
                new StrutsXmlRetrievalPlugin(), new SpringSecurityRetrievalPlugin(), new WebXmlRetrievalPlugin(),
                new MyBatisRetrievalPlugin(), new SpringBeansRetrievalPlugin(), new XmlFallbackRetrievalPlugin(),
                new OfbizRetrievalPlugin(), new OfbizTestdefRetrievalPlugin(), new JpaHibernateRetrievalPlugin(),
                new FreeMarkerRetrievalPlugin());
    }

    @Test
    void everyXmlEvidenceRecordCitesTheStartTagsOpeningLine() throws Exception {
        XmlStartTagLinesFixture.writeAll(root);

        Map<String, String> stored = xmlEvidence(index(root, plugins()));

        Map<String, String> expected = new LinkedHashMap<>();
        // entrypoint-xml
        expected.put("A entrypoint.profile:" + REG + "#ping",
                "entrypoint-xml " + REG + " [44,44] EXACT_RANGE");
        expected.put("A entrypoint.profile:" + REG + "#submitOrder",
                "entrypoint-xml " + REG + " [40,43] EXACT_RANGE");
        expected.put("L entrypoint.profile:" + REG + "#ping:entrypoint.profile.handled_by:java.method:com.acme.PingService#ping()",
                "entrypoint-xml " + REG + " [44,44] EXACT_RANGE");
        expected.put("L entrypoint.profile:" + REG + "#submitOrder:entrypoint.profile.handled_by:java.method:com.acme.OrderService#submit()",
                "entrypoint-xml " + REG + " [40,43] EXACT_RANGE");
        // struts-xml
        expected.put("A migration.risk:LEGACY_FRAMEWORK:56c2e5161482f8fb",
                "struts-xml " + STR1 + " [3,3] EXACT_LINE");
        expected.put("A migration.risk:LEGACY_FRAMEWORK:88d4bedc62e924af",
                "struts-xml " + STR + " [3,3] EXACT_LINE");
        expected.put("A migration.risk:LEGACY_FRAMEWORK:a5f191a7385986c8",
                "struts-xml " + STR + " [9,9] EXACT_LINE");
        expected.put("A struts.action:" + STR1 + ":5",
                "struts-xml " + STR1 + " [3,5] EXACT_RANGE");
        expected.put("A struts.action:" + STR + ":5",
                "struts-xml " + STR + " [3,5] EXACT_RANGE");
        expected.put("A struts.action:" + STR + ":9",
                "struts-xml " + STR + " [9,9] EXACT_LINE");
        expected.put("L ftl.template:" + FTL + ":template.referenced_by:struts.action:" + STR1 + ":5",
                "freemarker " + STR1 + " [6,6] EXACT_LINE");
        expected.put("L struts.action:" + STR1 + ":5:has_risk:migration.risk:LEGACY_FRAMEWORK:56c2e5161482f8fb",
                "struts-xml " + STR1 + " [3,3] EXACT_LINE");
        expected.put("L struts.action:" + STR1 + ":5:renders_template:ftl.template:" + FTL,
                "struts-xml " + STR1 + " [6,6] EXACT_LINE");
        expected.put("L struts.action:" + STR + ":5:bean.backs_action:spring.bean:orderAction",
                "struts-xml " + STR + " [3,3] EXACT_LINE");
        expected.put("L struts.action:" + STR + ":5:has_risk:migration.risk:LEGACY_FRAMEWORK:88d4bedc62e924af",
                "struts-xml " + STR + " [3,3] EXACT_LINE");
        expected.put("L struts.action:" + STR + ":9:has_risk:migration.risk:LEGACY_FRAMEWORK:a5f191a7385986c8",
                "struts-xml " + STR + " [9,9] EXACT_LINE");
        // spring-security
        expected.put("A migration.risk:SECURITY_RULE:63dca96e9ea1ca8d",
                "spring-security " + SEC + " [7,7] EXACT_LINE");
        expected.put("A migration.risk:SECURITY_RULE:f0c0937333d9e650",
                "spring-security " + SEC + " [8,8] EXACT_LINE");
        expected.put("A migration.risk:SECURITY_RULE:f828eeea59553a5a",
                "spring-security " + SEC + " [4,4] EXACT_LINE");
        expected.put("A security.rule:" + SEC + ":0:6",
                "spring-security " + SEC + " [4,6] EXACT_RANGE");
        expected.put("A security.rule:" + SEC + ":0:7",
                "spring-security " + SEC + " [7,7] EXACT_LINE");
        expected.put("A security.rule:" + SEC + ":0:9",
                "spring-security " + SEC + " [8,9] EXACT_RANGE");
        expected.put("L security.rule:" + SEC + ":0:6:has_risk:migration.risk:SECURITY_RULE:f828eeea59553a5a",
                "spring-security " + SEC + " [4,4] EXACT_LINE");
        expected.put("L security.rule:" + SEC + ":0:7:has_risk:migration.risk:SECURITY_RULE:63dca96e9ea1ca8d",
                "spring-security " + SEC + " [7,7] EXACT_LINE");
        expected.put("L security.rule:" + SEC + ":0:9:has_risk:migration.risk:SECURITY_RULE:f0c0937333d9e650",
                "spring-security " + SEC + " [8,8] EXACT_LINE");
        expected.put("L security.rule:" + SEC + ":0:9:security.protects:struts.action:" + STR + ":5",
                "spring-security " + SEC + " [8,8] EXACT_LINE");
        // web-xml
        expected.put("A web.mapping:" + WEB + "#servlet:orders:/orders/*:11",
                "web-xml " + WEB + " [10,11] EXACT_RANGE");
        expected.put("A web.servlet:" + WEB + "#orders",
                "web-xml " + WEB + " [3,4] EXACT_RANGE");
        expected.put("L web.mapping:" + WEB + "#servlet:orders:/orders/*:11:web.routes_to:web.servlet:" + WEB + "#orders",
                "web-xml " + WEB + " [10,10] EXACT_LINE");
        expected.put("L web.servlet:" + WEB + "#orders:web.handled_by:java.class:com.acme.OrderServlet",
                "web-xml " + WEB + " [3,3] EXACT_LINE");
        // mybatis
        expected.put("A " + T + "ACME_ORDERS",
                "mybatis " + MAP + " [6,8] PARTIAL_LINE");
        expected.put("A mybatis.mapper:com.acme.InvoiceMapper",
                "mybatis " + IMAP + " [5,6] EXACT_RANGE");
        expected.put("A mybatis.mapper:com.acme.OrderMapper",
                "mybatis " + MAP + " [2,3] EXACT_RANGE");
        expected.put("A mybatis.statement:com.acme.InvoiceMapper.findInvoice",
                "mybatis " + IMAP + " [7,11] PARTIAL_LINE");
        expected.put("A mybatis.statement:com.acme.OrderMapper.countOrders",
                "mybatis " + MAP + " [9,9] PARTIAL_LINE");
        expected.put("A mybatis.statement:com.acme.OrderMapper.findOrder",
                "mybatis " + MAP + " [4,8] PARTIAL_LINE");
        expected.put("L java.interface:com.acme.InvoiceMapper:class.implements_statement:mybatis.statement:com.acme.InvoiceMapper.findInvoice",
                "mybatis " + IMAP + " [7,7] PARTIAL_LINE");
        expected.put("L java.interface:com.acme.OrderMapper:class.implements_statement:mybatis.statement:com.acme.OrderMapper.countOrders",
                "mybatis " + MAP + " [9,9] PARTIAL_LINE");
        expected.put("L java.interface:com.acme.OrderMapper:class.implements_statement:mybatis.statement:com.acme.OrderMapper.findOrder",
                "mybatis " + MAP + " [4,4] PARTIAL_LINE");
        expected.put("L mybatis.statement:com.acme.InvoiceMapper.findInvoice:reads:" + T + "ACME_INVOICES",
                "mybatis " + IMAP + " [9,11] PARTIAL_LINE");
        expected.put("L mybatis.statement:com.acme.OrderMapper.countOrders:reads:" + T + "ACME_ORDERS",
                "mybatis " + MAP + " [9,9] PARTIAL_LINE");
        expected.put("L mybatis.statement:com.acme.OrderMapper.findOrder:reads:" + T + "ACME_ORDERS",
                "mybatis " + MAP + " [6,8] PARTIAL_LINE");
        // spring-beans
        expected.put("A spring.bean:orderAction",
                "spring-beans " + BNS + " [10,10] EXACT_RANGE");
        expected.put("A spring.bean:orderRepository",
                "spring-beans " + BNS + " [9,9] EXACT_RANGE");
        expected.put("A spring.bean:orderService",
                "spring-beans " + BNS + " [2,8] EXACT_RANGE");
        expected.put("L injects:spring.bean:orderService:spring.bean:orderRepository:property:L7",
                "spring.xml " + BNS + " [5,7] EXACT_RANGE");
        expected.put("L spring.bean:orderAction:configured_as:java.class:com.acme.OrderAction",
                "spring-beans " + BNS + " [10,10] EXACT_RANGE");
        expected.put("L spring.bean:orderRepository:configured_as:java.class:com.acme.OrderRepository",
                "spring-beans " + BNS + " [9,9] EXACT_RANGE");
        expected.put("L spring.bean:orderService:configured_as:java.class:com.acme.OrderService",
                "spring-beans " + BNS + " [2,8] EXACT_RANGE");
        // xml-fallback
        expected.put("A xml.element:" + SET + "#/settings/entry[1]",
                "xml-fallback " + SET + " [2,4] EXACT_RANGE");
        // ofbiz-entity
        expected.put("A " + T + "ACME_CLOCK_B",
                "ofbiz-entity " + EMG + " [5,5] PARTIAL_LINE");
        expected.put("A " + T + "GHOST",
                "ofbiz-entity " + EMG + " [1,1] PARTIAL_LINE");
        expected.put("A " + T + "ORDER_HEADER",
                "ofbiz-entity " + EM + " [3,3] PARTIAL_LINE");
        expected.put("A " + T + "SALARY_STEP_NEW",
                "ofbiz-entity " + EM + " [4,4] PARTIAL_LINE");
        // ofbiz-testdef
        expected.put("A test.junit.method:com.acme.ClockTests#ofbizTestdefSuite",
                "ofbiz-testdef " + TDG + " [5,5] EXACT_LINE");
        expected.put("A test.junit.method:com.acme.GhostTests#ofbizTestdefSuite",
                "ofbiz-testdef " + TDG + " [1,1] EXACT_LINE");
        expected.put("A test.junit.method:com.acme.OrderTests#ofbizTestdefSuite",
                "ofbiz-testdef " + TD + " [4,5] EXACT_RANGE");
        expected.put("A test.suite.junit:com.acme.ClockTests@" + TDG + ":5",
                "ofbiz-testdef " + TDG + " [5,5] EXACT_LINE");
        expected.put("A test.suite.junit:com.acme.GhostTests@" + TDG + ":1",
                "ofbiz-testdef " + TDG + " [1,1] EXACT_LINE");
        expected.put("A test.suite.junit:com.acme.OrderTests@" + TD + ":5",
                "ofbiz-testdef " + TD + " [4,5] EXACT_RANGE");
        // jpa-hibernate
        expected.put("A " + T + "ACME_INVOICES",
                "jpa-hibernate " + HBM + " [2,6] EXACT_RANGE | mybatis " + IMAP + " [9,11] PARTIAL_LINE");
        expected.put("A jpa.entity:com.acme.Invoice",
                "jpa-hibernate " + HBM + " [2,6] EXACT_RANGE");
        expected.put("L jpa.entity:com.acme.Invoice:maps_to:" + T + "ACME_INVOICES",
                "jpa-hibernate " + HBM + " [2,6] EXACT_RANGE");

        assertThat(stored).containsExactlyInAnyOrderEntriesOf(expected);
    }

    static GraphSnapshot index(Path project, List<RetrievalPlugin> plugins) {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        try {
            GraphSnapshotStore graphs = new GraphSnapshotStore();
            new IndexingCoordinator(search, graphs, new IndexingManifestStore(), plugins).index(project);
            return graphs.load(IndexingCoordinator.graphSnapshotPath(project));
        } finally {
            search.close();
        }
    }

    /** Every artifact ("A id") and link ("L id") evidence record that cites an XML file. */
    static Map<String, String> xmlEvidence(GraphSnapshot graph) {
        Map<String, String> records = new LinkedHashMap<>();
        for (var artifact : graph.artifacts()) {
            put(records, "A " + artifact.id(), artifact.evidence());
        }
        for (var link : graph.linksUnboundedScan()) {
            put(records, "L " + link.id(), link.evidence());
        }
        return records;
    }

    private static void put(Map<String, String> records, String key, List<Evidence> evidence) {
        List<String> xml = evidence.stream()
                .filter(e -> e.sourcePath() != null && e.sourcePath().endsWith(".xml"))
                .map(e -> e.producer() + " " + e.sourcePath() + " [" + e.lineStart() + "," + e.lineEnd() + "] "
                        + e.precision())
                .toList();
        if (!xml.isEmpty()) {
            records.put(key, String.join(" | ", xml));
        }
    }
}
