package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.assertj.core.groups.Tuple;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/**
 * Feature 459 (ROADMAP #342, US1–US3) through {@link MyBatisLineage}: literal binds and repeatable foreach forms
 * yield parsed roles, a bound root never resolves a configured key, and a budget-truncated statement gives every
 * arm and every database case a shape while still saying it is truncated.
 */
class MyBatisBoundedShapesTest {
    private static final String NS = "demo.Bounded";
    private static final String FILLERS = IntStream.range(0, 7)
            .mapToObj(i -> "<if test=\"f%d != null\"> AND o.c%d = 1</if>".formatted(i, i)).reduce("", String::concat);

    @TempDir Path root;

    @Test
    void aLiteralBindNamesItsTableWithTheBindAsEvidence() throws Exception {
        var run = analyze("""
                <select id="bindLiteral">
                  <bind name="t" value="'orders'"/>
                  SELECT id FROM ${t}
                </select>
                <select id="bindParam"><bind name="t" value="tableName"/>SELECT id FROM ${t}</select>
                """, Map.of());

        assertThat(roles(run, "bindLiteral")).containsExactly(tuple("reads", table("ORDERS"), "COMMON"));
        assertCoverage(run, "bindLiteral", "COMPLETE");
        assertThat(link(run, "bindLiteral", "ORDERS").evidence()).singleElement().satisfies(e -> {
            assertThat(e.sourcePath()).isEqualTo("src/main/resources/Bounded.xml");
            assertThat(e.lineStart()).isEqualTo(line("<bind name=\"t\" value=\"'orders'\"/>"));
        });
        assertThat(roles(run, "bindParam")).isEmpty();
        assertCoverage(run, "bindParam", "INCOMPLETE", "unknown_substitution");
    }

    @Test
    void aBoundRootNeverResolvesAConfiguredDottedKey() throws Exception {
        var run = analyze("""
                <select id="bindRoot"><bind name="t" value="'x'"/>SELECT id FROM ${t.name}</select>
                <select id="unbound">SELECT id FROM ${t.name}</select>
                """, Map.of("identifierValues", Map.of("t.name", List.of("cfg_table"))));

        assertThat(roles(run, "bindRoot")).isEmpty();
        assertCoverage(run, "bindRoot", "INCOMPLETE", "unknown_substitution");
        assertThat(roles(run, "unbound")).containsExactly(tuple("reads", table("CFG_TABLE"), "COMMON"));
        assertCoverage(run, "unbound", "COMPLETE");
    }

    @Test
    void aWhereWrappedListIsCompleteAndCommon() throws Exception {
        var run = analyze("""
                <select id="whereEach">SELECT id FROM where_orders <where><foreach collection="ids" item="i" separator=" OR ">id = #{i}</foreach></where></select>
                """, Map.of());

        assertThat(roles(run, "whereEach")).containsExactly(tuple("reads", table("WHERE_ORDERS"), "COMMON"));
        assertCoverage(run, "whereEach", "COMPLETE");
        assertThat(support(link(run, "whereEach", "WHERE_ORDERS")))
                .extracting(s -> s.get("provenance"), s -> collectionState(s))
                .containsExactly(tuple("JSQLPARSER", "empty"), tuple("JSQLPARSER", "nonempty"));
    }

    @Test
    void aUnionOfSelectsPublishesItsTableAndKeepsTheEmptyShapeExplicit() throws Exception {
        var run = analyze("""
                <select id="unionEach"><foreach collection="ks" item="k" separator=" UNION ALL ">SELECT id FROM audit WHERE k = #{k}</foreach></select>
                """, Map.of());

        assertThat(roles(run, "unionEach")).containsExactly(tuple("reads", table("AUDIT"), "UNKNOWN"));
        // The empty shape renders no SQL at all.
        assertCoverage(run, "unionEach", "INCOMPLETE", "unsupported_sql");
        assertThat(support(link(run, "unionEach", "AUDIT"))).singleElement()
                .satisfies(s -> assertThat(collectionState(s)).isEqualTo("nonempty"));
    }

    @Test
    void aRowListAndAnOrListAreParsedWhileTheirEmptyShapesStayExplicit() throws Exception {
        var run = analyze("""
                <insert id="batch">INSERT INTO orders (a, b) VALUES <foreach collection="rows" item="r" separator=",">(#{r.a}, #{r.b})</foreach></insert>
                <select id="orEach">SELECT id FROM orders WHERE <foreach collection="ids" item="i" separator=" OR ">id = #{i}</foreach></select>
                """, Map.of());

        assertThat(roles(run, "batch")).containsExactly(tuple("writes", table("ORDERS"), "UNKNOWN"));
        assertThat(roles(run, "orEach")).containsExactly(tuple("reads", table("ORDERS"), "UNKNOWN"));
        for (String statement : List.of("batch", "orEach")) {
            assertCoverage(run, statement, "INCOMPLETE", "parse_error");
            assertThat(support(link(run, statement, "ORDERS"))).as(statement)
                    .filteredOn(s -> "nonempty".equals(collectionState(s)))
                    .singleElement().satisfies(s -> assertThat(s.get("provenance")).isEqualTo("JSQLPARSER"));
        }
    }

    @Test
    void theInListOf026IsUnchanged() throws Exception {
        var run = analyze("""
                <select id="inEach">SELECT id FROM orders WHERE id IN <foreach collection="ids" item="i" open="(" close=")" separator=",">#{i}</foreach></select>
                """, Map.of());

        assertThat(roles(run, "inEach")).containsExactly(tuple("reads", table("ORDERS"), "UNKNOWN"));
        assertCoverage(run, "inEach", "INCOMPLETE", "parse_error");
        assertThat(support(link(run, "inEach", "ORDERS")))
                .extracting(s -> s.get("provenance"), s -> collectionState(s))
                .containsExactly(tuple("REGEX_FALLBACK", "empty"), tuple("JSQLPARSER", "nonempty"));
        assertThat(statement(run, "inEach").fields().get(MyBatisAnalysis.FIELD).toString()).doesNotContain("exploration");
    }

    @Test
    void anEarlyArmNoLongerMonopolizesATruncatedStatement() throws Exception {
        var run = analyze("""
                <select id="early">SELECT o.id FROM early_orders o WHERE 1 = 1 <choose><when test="a != null"> AND o.a = 1</when><otherwise> AND o.c IN (SELECT c FROM late_c)</otherwise></choose>%s</select>
                """.formatted(FILLERS), Map.of());

        assertThat(roles(run, "early")).containsExactly(tuple("reads", table("EARLY_ORDERS"), "UNKNOWN"),
                tuple("reads", table("LATE_C"), "CONDITIONAL"));
        assertSeeded(run, "early");
        assertThat(run.diagnostics()).filteredOn(d -> d.affectedArtifactIds().contains(id("early")))
                .extracting(Diagnostic::code, d -> d.details().get("reason"))
                .containsExactly(tuple("mybatis.dynamic_sql_unresolved", "variant_limit"));
    }

    @Test
    void anEarlyDatabaseCaseNoLongerMonopolizesTheStatement() throws Exception {
        var run = analyze("""
                <select id="cases" databaseId="oracle">SELECT o.id FROM ora_t o WHERE 1 = 1%s</select>
                <select id="cases">SELECT o.id FROM dflt_t o WHERE 1 = 1%s</select>
                """.formatted(FILLERS, FILLERS), Map.of());

        assertThat(roles(run, "cases")).containsExactly(tuple("reads", table("DFLT_T"), "CONDITIONAL"),
                tuple("reads", table("ORA_T"), "CONDITIONAL"));
        assertSeeded(run, "cases");
    }

    @Test
    void aSeededStatementIsAnalyzedUnprunedAndSeedsItsKeyQuery() throws Exception {
        var run = analyze("""
                <insert id="ins"><selectKey keyProperty="id" resultType="int" order="BEFORE">SELECT nextval FROM seq_t</selectKey>INSERT INTO ins_t (id) SELECT o.id FROM src o WHERE 1 = 1 <if test="_databaseId == 'h2'"> AND o.id IN (SELECT id FROM h2_t)</if><choose><when test="a != null"> AND o.a = 1</when><otherwise> AND o.c IN (SELECT c FROM late_k)</otherwise></choose>%s</insert>
                """.formatted(FILLERS), Map.of());

        assertThat(roles(run, "ins")).extracting(t -> t.toList().get(1)).containsExactlyInAnyOrder(
                table("SEQ_T"), table("INS_T"), table("SRC"), table("H2_T"), table("LATE_K"));
        assertSeeded(run, "ins");
        assertThat(run.directionalLinks()).filteredOn(l -> l.sourceId().equals(id("ins")))
                .flatExtracting(MyBatisBoundedShapesTest::support)
                .flatExtracting(MyBatisBoundedShapesTest::conditions)
                .noneSatisfy(c -> assertThat(c).containsKey("decidedBy"));
    }

    @Test
    void aChooseWiderThanTheBudgetKeepsItsFirstArmsInOrder() throws Exception {
        String arms = IntStream.range(0, 33).mapToObj(i -> "<when test=\"v%d\">SELECT id FROM branch_%02d</when>"
                .formatted(i, i)).reduce("", String::concat);
        var run = analyze("<select id=\"wide\"><choose>" + arms + "</choose></select>", Map.of());

        assertThat(roles(run, "wide")).extracting(t -> t.toList().get(1)).containsExactlyElementsOf(
                IntStream.range(0, 32).mapToObj(i -> table("BRANCH_%02d".formatted(i))).toList());
        assertSeeded(run, "wide");
    }

    @Test
    void aSeededStatementKeepsTheTablesTheDepthFirstRunFound() throws Exception {
        // Seeding takes each alternative once, so it renders s2 with t1 only; the depth-first run had s2.t2.
        var run = analyze("""
                <select id="combos">SELECT o.id FROM o WHERE 1 = 1%s AND o.k IN (SELECT k FROM ${s}.${t})</select>
                """.formatted(FILLERS), Map.of("identifierValues", Map.of("s", List.of("s1", "s2"), "t", List.of("t1", "t2"))));

        assertThat(roles(run, "combos")).containsExactly(tuple("reads", table("O"), "UNKNOWN"),
                tuple("reads", qualified("S1", "T1"), "CONDITIONAL"), tuple("reads", qualified("S1", "T2"), "CONDITIONAL"),
                tuple("reads", qualified("S2", "T1"), "CONDITIONAL"), tuple("reads", qualified("S2", "T2"), "CONDITIONAL"));
        assertSeeded(run, "combos");
        // A table both runs found keeps the seeded support: three all-matched shapes (s1.t1, s1.t2, s2.t1), where
        // the depth-first run had four.
        assertThat(support(link(run, "combos", "O"))).filteredOn(support -> conditions(support).stream()
                .filter(c -> "if".equals(c.get("kind"))).allMatch(c -> Boolean.TRUE.equals(c.get("outcome")))).hasSize(3);
        // Support carried from the depth-first run is marked and numbered past every seeded variant: the seeded run
        // has 10 shapes (0-9), and S2.T2 was every fourth depth-first variant from 3 (support keeps 8).
        var links = run.directionalLinks().stream().filter(l -> l.sourceId().equals(id("combos"))).toList();
        var seeded = links.stream().filter(l -> !l.targetId().equals(qualified("S2", "T2")))
                .flatMap(l -> support(l).stream()).toList();
        assertThat(seeded).noneSatisfy(item -> assertThat(item).containsKey("exploration"));
        assertThat(seeded.stream().mapToInt(item -> (Integer) item.get("variant")).max().orElseThrow()).isEqualTo(9);
        Link carried = links.stream().filter(l -> l.targetId().equals(qualified("S2", "T2"))).findFirst().orElseThrow();
        assertThat(support(carried)).allSatisfy(item -> assertThat(item).containsEntry("exploration", "DEPTH_FIRST"))
                .extracting(item -> item.get("variant")).containsExactly(13, 17, 21, 25, 29, 33, 37, 41);
    }

    @Test
    void anIncompleteFragmentRosterWithinTheBudgetIsNotSeeded() throws Exception {
        String large = IntStream.range(0, 300).mapToObj(i -> "<if test=\"g%d\">a</if>".formatted(i))
                .reduce("", String::concat);
        var run = analyze("""
                <select id="roster">SELECT id FROM <include refid="big"/></select>
                <sql id="big" databaseId="${db}">x_t</sql>
                <sql id="big">%s</sql>
                """.formatted(large), Map.of());

        assertThat(MyBatisSql420Fixture.analysis(statement(run, "roster"))).doesNotContainKey("exploration")
                .extractingByKey("reasonCodes").asList().contains("variant_limit");
    }

    @Test
    void aStatementWithinTheBudgetIsNotSeeded() throws Exception {
        var run = analyze("""
                <select id="small">SELECT o.id FROM small_t o WHERE 1 = 1 <choose><when test="a != null"> AND o.a = 1</when><otherwise> AND o.c IN (SELECT c FROM other_t)</otherwise></choose></select>
                """, Map.of());

        assertCoverage(run, "small", "COMPLETE");
        assertThat(MyBatisSql420Fixture.analysis(statement(run, "small"))).doesNotContainKey("exploration");
        assertThat(roles(run, "small")).containsExactly(tuple("reads", table("SMALL_T"), "COMMON"),
                tuple("reads", table("OTHER_T"), "CONDITIONAL"));
    }

    private MyBatisLineage.Run analyze(String body, Map<String, Object> settings) throws Exception {
        MyBatisMapperFixture.at(root).mapper("Bounded.xml", NS, body);
        var profile = new ProjectProfile("test", root, List.of(), List.of(), Map.of("mybatis", settings), List.of(),
                Map.of(), "test");
        return MyBatisLineage.analyze(root, new ExtractionContext(profile, null));
    }

    private int line(String text) throws Exception {
        List<String> lines = Files.readAllLines(root.resolve("src/main/resources/Bounded.xml"));
        return IntStream.range(0, lines.size()).filter(i -> lines.get(i).contains(text)).findFirst().orElseThrow() + 1;
    }

    private static String id(String statement) {
        return ArtifactIds.myBatisStatement(NS, statement);
    }

    private static Artifact statement(MyBatisLineage.Run run, String statement) {
        return run.artifacts().stream().filter(a -> a.id().equals(id(statement))).findFirst().orElseThrow();
    }

    private static List<Tuple> roles(MyBatisLineage.Run run, String statement) {
        return run.directionalLinks().stream().filter(l -> l.sourceId().equals(id(statement)))
                .map(l -> tuple(l.type(), l.targetId(), MyBatisSql420Fixture.dependency(l).get("applicability")))
                .toList();
    }

    private static Link link(MyBatisLineage.Run run, String statement, String table) {
        return run.directionalLinks().stream()
                .filter(l -> l.sourceId().equals(id(statement)) && l.targetId().equals(table(table)))
                .findFirst().orElseThrow();
    }

    private static void assertCoverage(MyBatisLineage.Run run, String statement, String coverage, String... reasons) {
        assertThat(MyBatisSql420Fixture.analysis(statement(run, statement))).as(statement)
                .containsEntry("coverage", coverage).containsEntry("reasonCodes", List.of(reasons));
    }

    private static void assertSeeded(MyBatisLineage.Run run, String statement) {
        assertThat(MyBatisSql420Fixture.analysis(statement(run, statement))).as(statement)
                .containsEntry("coverage", "INCOMPLETE").containsEntry("reasonCodes", List.of("variant_limit"))
                .containsEntry("exploration", "ARM_SEEDS");
    }

    private static List<Map<String, Object>> support(Link link) {
        return MyBatisSql420Fixture.support(link);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> conditions(Map<String, Object> support) {
        return (List<Map<String, Object>>) support.get("conditions");
    }

    private static Object collectionState(Map<String, Object> support) {
        return conditions(support).stream().filter(c -> "foreach".equals(c.get("kind"))).findFirst()
                .map(c -> c.get("collectionState")).orElse(null);
    }

    private static String qualified(String schema, String name) {
        return "db.table:catalog=@missing;schema=u:" + schema + ";table=u:" + name;
    }

    private static String table(String name) {
        return MyBatisJava420Fixture.table(name);
    }
}
