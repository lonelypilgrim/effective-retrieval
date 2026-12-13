package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.assertj.core.groups.Tuple;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/**
 * Feature 458 (ROADMAP #340, US1–US3): the spike's phantoms and impossible shapes are gone on every MyBatis SQL
 * surface, and statements without a provable guard keep their 0.2.5 output.
 */
class MyBatisProvableGuardsTest {
    private static final String NS = "demo.Guards";

    @TempDir Path root;

    @Test
    void aDatabaseSpecificStatementReadsOnlyItsOwnBranch() throws Exception {
        var run = analyze("""
                <select id="selMysql" databaseId="mysql">SELECT id FROM <if test="_databaseId == 'oracle'">ora_t</if><if test="_databaseId == 'mysql'">my_t</if></select>
                """, Map.of());

        assertThat(roles(run, "selMysql")).containsExactly(read("MY_T", "CONDITIONAL"));
        assertComplete(run, "selMysql");
        assertThat(tables(run)).containsExactly(table("MY_T"));
        assertThat(conditions(link(run, "selMysql", "MY_T"))).filteredOn(c -> "if".equals(c.get("kind")))
                .extracting(c -> c.get("outcome"), c -> c.get("decidedBy"))
                .containsExactly(tuple(false, "databaseId"), tuple(true, "databaseId"));
    }

    @Test
    void theDefaultDeclarationNeverRunsAnotherDeclarationsSelectorBranch() throws Exception {
        var run = analyze("""
                <select id="roster" databaseId="oracle">SELECT id FROM ora_only</select>
                <select id="roster">SELECT id FROM <choose><when test="_databaseId == 'oracle'">ora_phantom</when><otherwise>dflt_t</otherwise></choose></select>
                """, Map.of());

        assertThat(roles(run, "roster")).containsExactlyInAnyOrder(read("ORA_ONLY", "CONDITIONAL"),
                read("DFLT_T", "CONDITIONAL"));
        assertComplete(run, "roster");
    }

    @Test
    void aGuardOnlySelectorBecomesItsOwnCase() throws Exception {
        var run = analyze("""
                <select id="h2">SELECT b.id FROM base b <if test="_databaseId == 'h2'">JOIN h2_t h ON h.id = b.id</if></select>
                """, Map.of());

        assertThat(roles(run, "h2")).containsExactlyInAnyOrder(read("BASE", "COMMON"), read("H2_T", "CONDITIONAL"));
        assertComplete(run, "h2");
        assertThat(conditions(link(run, "h2", "H2_T"))).filteredOn(c -> "database".equals(c.get("kind")))
                .singleElement().satisfies(c -> assertThat(c).containsEntry("matched", true)
                        .containsEntry("selector", "h2"));
        assertThat(support(link(run, "h2", "BASE"))).extracting(s -> conditions(s).stream()
                        .filter(c -> "database".equals(c.get("kind"))).findFirst().orElseThrow().get("excludedSelectors"))
                .contains(List.of("h2"));
    }

    @Test
    void aConfiguredDatabaseDecidesNullComparisonsAndTheDefaultCaseDoesNot() throws Exception {
        String body = """
                <select id="nulls">SELECT id FROM <if test="_databaseId != null">t_nn</if><if test="_databaseId == null">t_null</if></select>
                """;

        var configured = analyze(body, Map.of("databaseId", "mysql"));
        assertThat(roles(configured, "nulls")).containsExactly(read("T_NN", "COMMON"));
        assertComplete(configured, "nulls");

        var unconfigured = analyze(body, Map.of());
        assertThat(roles(unconfigured, "nulls")).containsExactlyInAnyOrder(read("T_NN", "CONDITIONAL"),
                read("T_NULL", "CONDITIONAL"));
        assertComplete(unconfigured, "nulls");
    }

    @Test
    void complementaryAndRepeatedPredicatesLeaveOnlyRunnableShapes() throws Exception {
        var run = analyze("""
                <select id="complement">SELECT id FROM <if test="useNew == true">new_orders</if><if test="useNew != true">old_orders</if></select>
                <select id="complementNull">SELECT id FROM <if test="tenant != null">tenant_orders</if><if test="tenant == null">all_orders</if></select>
                <select id="repeat">SELECT o.id FROM orders o <if test="archived">JOIN archive x ON x.id = o.id</if> WHERE 1 = 1 <if test="archived">AND x.flag = 1</if></select>
                <select id="repeatTable">SELECT b.id FROM base b <if test="archived">, archive_a</if> <if test="archived">, archive_b</if></select>
                """, Map.of());

        assertThat(roles(run, "complement")).containsExactlyInAnyOrder(read("NEW_ORDERS", "CONDITIONAL"),
                read("OLD_ORDERS", "CONDITIONAL"));
        assertThat(roles(run, "complementNull")).containsExactlyInAnyOrder(read("TENANT_ORDERS", "CONDITIONAL"),
                read("ALL_ORDERS", "CONDITIONAL"));
        assertThat(roles(run, "repeat")).containsExactlyInAnyOrder(read("ORDERS", "COMMON"),
                read("ARCHIVE", "CONDITIONAL"));
        assertThat(roles(run, "repeatTable")).containsExactlyInAnyOrder(read("BASE", "COMMON"),
                read("ARCHIVE_A", "CONDITIONAL"), read("ARCHIVE_B", "CONDITIONAL"));
        for (String id : List.of("complement", "complementNull", "repeat", "repeatTable")) {
            assertComplete(run, id);
        }
        assertThat(support(link(run, "complement", "NEW_ORDERS"))).hasSize(1);
        assertThat(support(link(run, "repeat", "ORDERS"))).hasSize(2);
        assertThat(support(link(run, "repeatTable", "ARCHIVE_A"))).as("never rendered without archive_b").hasSize(1);
        assertThat(run.diagnostics()).isEmpty();
    }

    @Test
    void aFragmentGuardSeesItsStatementsCase() throws Exception {
        var run = analyze("""
                <sql id="dbBranch"><if test="_databaseId == 'oracle'">JOIN frag_phantom p ON p.id = b.id</if></sql>
                <select id="withFragment" databaseId="mysql">SELECT b.id FROM frag_base b <include refid="dbBranch"/></select>
                """, Map.of());

        assertThat(roles(run, "withFragment")).containsExactly(read("FRAG_BASE", "CONDITIONAL"));
        assertComplete(run, "withFragment");
    }

    @Test
    void aTruthinessTestAndItsNegationKeepTheir025Shapes() throws Exception {
        // Diff gate (Opus, Critical): useNew = "N" renders both arms, so neither arm rules the other out.
        var run = analyze("""
                <select id="both">SELECT b.id FROM base b <if test="useNew">JOIN new_orders n ON true</if><if test="!useNew">JOIN old_orders o ON true</if></select>
                """, Map.of());

        var legacy = run.legacyLinks().apply(ArtifactIds.myBatisStatement(NS, "both"));
        assertThat(run.directionalLinks()).containsExactlyInAnyOrderElementsOf(legacy).hasSize(3);
        assertThat(support(link(run, "both", "NEW_ORDERS"))).hasSize(2);
    }

    @Test
    void aGuardCaseThatWouldExhaustTheBudgetKeepsThe025Analysis() throws Exception {
        // Diff gate (Opus, Critical): the db2 case re-expands the default declaration and leaves no room for mysql.
        var run = analyze("""
                <select id="q">SELECT * FROM def_t <if test="a"> ,a1</if><if test="b"> ,b1</if><if test="c"> ,c1</if><if test="d"> ,d1</if></select>
                <select id="q" databaseId="mysql">SELECT * FROM my_t <if test="_databaseId == 'db2'"> JOIN x ON 1=1</if></select>
                """, Map.of());

        assertComplete(run, "q");
        assertThat(roles(run, "q")).extracting(t -> t.toList().get(1)).contains(table("MY_T"), table("X"));
        var legacy = run.legacyLinks().apply(ArtifactIds.myBatisStatement(NS, "q"));
        assertThat(run.directionalLinks()).containsExactlyInAnyOrderElementsOf(legacy);
    }

    @Test
    void aStatementWithoutAProvableGuardIsUnchanged() throws Exception {
        var run = analyze("""
                <select id="plain">SELECT o.id FROM orders o <if test="a != null">JOIN x ON true</if><if test="b != null">JOIN y ON true</if></select>
                """, Map.of());

        var legacy = run.legacyLinks().apply(ArtifactIds.myBatisStatement(NS, "plain"));
        assertThat(run.directionalLinks()).containsExactlyInAnyOrderElementsOf(legacy).hasSize(3);
    }

    @Test
    void aSelectorNamedOnlyByAKeyQueryGuardBecomesAKeyCase() throws Exception {
        var run = analyze("""
                <insert id="add"><selectKey keyProperty="id" order="BEFORE" resultType="long">SELECT k.id FROM key_a k <if test="_databaseId == 'h2'">, key_h2 h</if></selectKey>INSERT INTO audit (id) VALUES (#{id})</insert>
                """, Map.of());

        assertThat(roles(run, "add")).containsExactlyInAnyOrder(tuple("writes", table("AUDIT"), "COMMON"),
                read("KEY_A", "COMMON"), read("KEY_H2", "CONDITIONAL"));
        assertComplete(run, "add");
        assertThat(conditions(link(run, "add", "KEY_H2"))).filteredOn(c -> "database".equals(c.get("kind")))
                .singleElement().satisfies(c -> assertThat(c).containsEntry("matched", true)
                        .containsEntry("selector", "h2"));
        assertThat(conditions(link(run, "add", "KEY_A"))).filteredOn(c -> "database".equals(c.get("kind")))
                .extracting(c -> c.get("excludedSelectors")).contains(List.of("h2"));
    }

    @Test
    void annotationScriptsProviderScriptsAndKeyQueriesArePrunedAlike(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        String script = "<script>SELECT id FROM <if test=\\\"useNew == true\\\">new_orders</if>"
                + "<if test=\\\"useNew != true\\\">old_orders</if></script>";
        fixture.java("mapper.Orders", """
                package mapper;
                import library.Providers;
                import org.apache.ibatis.annotations.*;
                public interface Orders {
                    @Select("%1$s")
                    int annotated(@Param("useNew") boolean useNew);
                    @SelectProvider(type = Providers.class, method = "provided")
                    int provided(@Param("useNew") boolean useNew);
                    @Insert("<script>INSERT INTO audit (id) <if test=\\"useNew == true\\">VALUES (1)</if><if test=\\"useNew != true\\">VALUES (2)</if></script>")
                    @SelectKey(statement = "<script>SELECT k.id FROM key_a k<if test=\\"useNew\\">, key_b b</if></script>",
                        keyProperty = "id", before = true, resultType = long.class)
                    int keyed(@Param("useNew") boolean useNew);
                }
                """.formatted(script));
        fixture.java("library.Providers", """
                package library;
                public class Providers {
                    public static String provided() {
                        return "%s";
                    }
                }
                """.formatted(script));
        fixture.compile().accepted();

        var run = fixture.index();
        for (String method : List.of("annotated", "provided")) {
            String id = MyBatisJava420Fixture.statement("mapper.Orders", method);
            assertThat(run.linksFrom(id)).extracting(Link::type, Link::targetId).as(method)
                    .containsExactlyInAnyOrder(tuple("reads", table("NEW_ORDERS")), tuple("reads", table("OLD_ORDERS")));
            assertThat(MyBatisSql420Fixture.analysis(run.artifact(id))).as(method).containsEntry("coverage", "COMPLETE");
        }
        String keyed = MyBatisJava420Fixture.statement("mapper.Orders", "keyed");
        assertThat(run.linksFrom(keyed)).extracting(Link::type, Link::targetId).containsExactlyInAnyOrder(
                tuple("writes", table("AUDIT")), tuple("reads", table("KEY_A")), tuple("reads", table("KEY_B")));
        assertThat(MyBatisSql420Fixture.analysis(run.artifact(keyed))).containsEntry("coverage", "COMPLETE");
        assertThat(conditions(run.linksFrom(keyed).stream().filter(l -> l.targetId().equals(table("KEY_B")))
                .findFirst().orElseThrow())).as("the key query never sees the main statement's useNew outcome")
                .filteredOn(c -> "if".equals(c.get("kind"))).singleElement()
                .satisfies(c -> assertThat(c).doesNotContainKey("decidedBy"));
        assertThat(conditions(run.linksFrom(keyed).stream().filter(l -> l.targetId().equals(table("AUDIT")))
                .findFirst().orElseThrow())).filteredOn(c -> "predicate".equals(c.get("decidedBy"))).isNotEmpty();
    }

    private MyBatisLineage.Run analyze(String body, Map<String, Object> settings) throws Exception {
        MyBatisMapperFixture.at(root).mapper("Guards.xml", NS, body);
        var profile = new ProjectProfile("test", root, List.of(), List.of(), Map.of("mybatis", settings), List.of(),
                Map.of(), "test");
        return MyBatisLineage.analyze(root, new ExtractionContext(profile, null));
    }

    private static List<Tuple> roles(MyBatisLineage.Run run, String statement) {
        String id = ArtifactIds.myBatisStatement(NS, statement);
        return run.directionalLinks().stream().filter(l -> l.sourceId().equals(id))
                .map(l -> tuple(l.type(), l.targetId(), MyBatisSql420Fixture.dependency(l).get("applicability")))
                .toList();
    }

    private static Tuple read(String table, String applicability) {
        return tuple("reads", table(table), applicability);
    }

    private static Link link(MyBatisLineage.Run run, String statement, String table) {
        String id = ArtifactIds.myBatisStatement(NS, statement);
        return run.directionalLinks().stream().filter(l -> l.sourceId().equals(id) && l.targetId().equals(table(table)))
                .findFirst().orElseThrow();
    }

    private static List<String> tables(MyBatisLineage.Run run) {
        return run.artifacts().stream().map(Artifact::id).filter(id -> id.startsWith("db.table:")).toList();
    }

    private static void assertComplete(MyBatisLineage.Run run, String statement) {
        String id = ArtifactIds.myBatisStatement(NS, statement);
        Artifact artifact = run.artifacts().stream().filter(a -> a.id().equals(id)).findFirst().orElseThrow();
        assertThat(MyBatisSql420Fixture.analysis(artifact)).as(statement).containsEntry("coverage", "COMPLETE")
                .containsEntry("reasonCodes", List.of());
    }

    private static List<Map<String, Object>> support(Link link) {
        return MyBatisSql420Fixture.support(link);
    }

    private static List<Map<String, Object>> conditions(Link link) {
        return support(link).stream().flatMap(s -> conditions(s).stream()).toList();
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> conditions(Map<String, Object> support) {
        return (List<Map<String, Object>>) support.get("conditions");
    }

    private static String table(String name) {
        return MyBatisJava420Fixture.table(name);
    }
}
