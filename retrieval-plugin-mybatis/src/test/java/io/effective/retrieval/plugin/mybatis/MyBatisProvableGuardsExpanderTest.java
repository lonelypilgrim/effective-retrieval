package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.plugin.mybatis.MyBatisShapeExpander.Cases;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.ibatis.scripting.xmltags.XMLLanguageDriver;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 458 (FR-001..FR-005): with a database case, the expander yields exactly the shapes MyBatis 3.5.19 renders
 * over a set of parameter values that reaches every combination (null, Booleans, Numbers, Strings, Characters and a
 * list where the test reads them differently), where 0.2.5 also yielded the impossible ones.
 */
class MyBatisProvableGuardsExpanderTest {
    private static final MyBatisAnalysis.Origin ORIGIN =
            new MyBatisAnalysis.Origin("demo/Mapper.java", 3, 3, EvidencePrecision.PARTIAL_LINE);
    private static final Cases MYSQL = new Cases(true, Set.of("mysql"));
    private static final List<Map<String, Object>> NO_PARAMETERS = List.of(Map.of());

    @Test
    void aKnownCaseDecidesEveryDatabaseComparison() {
        String script = "<script>SELECT id FROM <if test=\"_databaseId == 'oracle'\">ora_t</if>"
                + "<if test=\"_databaseId == 'mysql'\">my_t</if></script>";

        var pruned = expand(script, "mysql", MYSQL);

        assertThat(shapes(pruned)).containsExactlyElementsOf(mybatis(script, "mysql", NO_PARAMETERS))
                .containsExactly("SELECT id FROM my_t");
        assertThat(pruned.variants().getFirst().conditions())
                .extracting(c -> c.get("outcome"), c -> c.get("decidedBy"))
                .containsExactly(org.assertj.core.groups.Tuple.tuple(false, "databaseId"),
                        org.assertj.core.groups.Tuple.tuple(true, "databaseId"));
        assertThat(expand(script, "mysql", null).variants()).as("0.2.5 legacy mode").hasSize(4);
    }

    @Test
    void commutedNegatedAndNullComparisonsAreDecidedInAKnownCase() {
        String script = "<script>SELECT id FROM t <if test=\"'oracle' == _databaseId\">JOIN a</if>"
                + "<if test=\"'mysql' != _databaseId\">JOIN b</if><if test=\"null != _databaseId\">JOIN c</if>"
                + "<if test=\"_databaseId eq null\">JOIN d</if><if test='_databaseId neq \"mysql\"'>JOIN e</if></script>";

        assertThat(shapes(expand(script, "mysql", MYSQL))).containsExactlyElementsOf(
                mybatis(script, "mysql", NO_PARAMETERS)).containsExactly("SELECT id FROM t JOIN c");
    }

    @Test
    void theDefaultCaseRulesOutRosterSelectorsButNotNull() {
        String script = "<script>SELECT id FROM <choose><when test=\"_databaseId == 'oracle'\">ora_phantom</when>"
                + "<otherwise>dflt_t</otherwise></choose><if test=\"_databaseId == null\"> x</if>"
                + "<if test=\"_databaseId != null\"> y</if></script>";

        var pruned = expand(script, "", new Cases(false, Set.of("oracle")));

        Set<String> runtime = new LinkedHashSet<>(mybatis(script, null, NO_PARAMETERS));
        runtime.addAll(mybatis(script, "h2", NO_PARAMETERS));
        assertThat(shapes(pruned)).containsExactlyInAnyOrderElementsOf(runtime)
                .containsExactlyInAnyOrder("SELECT id FROM dflt_t x", "SELECT id FROM dflt_t y");
        assertThat(pruned.variants().getFirst().conditions()).filteredOn(c -> c.containsKey("decidedBy"))
                .extracting(c -> c.get("decidedBy")).containsExactly("databaseId", "predicate");
    }

    @Test
    void anUnlistedSelectorStaysUndecidedInTheDefaultCase() {
        String script = "<script>SELECT id FROM base <if test=\"_databaseId == 'h2'\">JOIN h2_t</if></script>";

        assertThat(expand(script, "", new Cases(false, Set.of("oracle"))).variants()).hasSize(2);
        assertThat(shapes(expand(script, "h2", new Cases(true, Set.of("h2")))))
                .containsExactlyElementsOf(mybatis(script, "h2", NO_PARAMETERS));
    }

    @Test
    void repeatedAndComplementaryPredicatesTakeOneOutcomePerShape() {
        assertOracle("<script>SELECT id FROM <if test=\"useNew == true\">new_orders</if>"
                + "<if test=\"useNew != true\">old_orders</if></script>", "useNew", true, false, null);
        assertOracle("<script>SELECT id FROM <if test=\"flag neq false\">a</if><if test=\"false == flag\">b</if>"
                + "</script>", "flag", true, false, null);
        assertOracle("<script>SELECT id FROM <if test=\"tenant != null\">tenant_orders</if>"
                + "<if test=\"tenant == null\">all_orders</if></script>", "tenant", "t1", null);
        assertOracle("<script>SELECT id FROM <if test='p != \"A\"'>x</if><if test='p == \"A\"'>z</if></script>",
                "p", "A", "C");
        assertOracle("<script>SELECT id FROM <if test=\"count neq 10\">x</if><if test=\"10 == count\">z</if>"
                + "</script>", "count", 10, 11);
        assertOracle("<script>SELECT o.id FROM orders o <if test=\"archived\">JOIN archive x ON x.id = o.id</if>"
                + " WHERE 1 = 1 <if test=\"archived\">AND x.flag = 1</if></script>", "archived", VALUES);
        assertOracle("<script>SELECT id FROM t <if test=\"!archived\">JOIN a</if><if test=\"not archived\"> JOIN b</if>"
                + "</script>", "archived", VALUES);
        assertOracle("<script>SELECT id FROM <if test=\"v == 'oracle'\">a</if><if test='v == \"oracle\"'> b</if>"
                + "</script>", "v", "oracle", "x");
        assertOracle("<script>SELECT id FROM t <choose><when test=\"flag\">a</when><when test=\"flag != null\">b</when>"
                + "<when test=\"flag\">c</when></choose><if test=\"flag\"> d</if></script>", "flag", VALUES);
    }

    @Test
    void aTruthinessTestAndItsNegationAreNotComplements() {
        // Diff gate (Opus, Critical): p = "N", "" or "false" renders both arms in MyBatis 3.5.19.
        String script = "<script>SELECT id FROM t <if test=\"useNew\">JOIN a</if><if test=\"!useNew\"> JOIN b</if>"
                + "</script>";
        assertThat(mybatis(script, null, bindings("useNew", "N", "", "false", '\0')))
                .containsExactly("SELECT id FROM t JOIN a JOIN b");
        assertSound(script, "useNew", VALUES);
        assertThat(expand(script, "", new Cases(false, Set.of())).variants()).hasSize(4);
    }

    @Test
    void aForeachRestoresTheParameterValueOfANameBoundBeforeIt() {
        String script = "<script>SELECT id FROM t <bind name=\"x\" value=\"'aa'\"/><if test=\"x == 'aa'\">JOIN a</if>"
                + "<foreach collection=\"list\" item=\"x\" open=\"(\" close=\")\" separator=\",\">#{x}</foreach>"
                + "<if test=\"x == 'aa'\"> JOIN b</if></script>";
        Map<String, Object> parameters = new HashMap<>();
        parameters.put("x", "b");
        parameters.put("list", List.of(1));
        assertThat(mybatis(script, null, List.of(parameters))).containsExactly("SELECT id FROM t JOIN a(?)");
        assertThat(shapes(expand(script, "", new Cases(false, Set.of())))).contains("SELECT id FROM t JOIN a(?)");
    }

    @Test
    void aDecidedPredicateRecordsWhyAndTheFirstGuardDoesNot() {
        var pruned = expand("<script>SELECT id FROM <if test=\"useNew == true\">a</if>"
                + "<if test=\"useNew != true\">b</if></script>", "", new Cases(false, Set.of()));

        assertThat(pruned.variants()).allSatisfy(variant -> assertThat(variant.conditions())
                .extracting(c -> c.get("decidedBy")).containsExactly(null, "predicate"));
    }

    @Test
    void aBindingBetweenTwoTestsKeepsTheSecondUndecided() {
        String rebound = "<script>SELECT id FROM <if test=\"useNew\">a</if><bind name=\"useNew\" value=\"x\"/>"
                + "<if test=\"useNew\"> b</if></script>";
        String unrelated = "<script>SELECT id FROM <if test=\"useNew\">a</if><bind name=\"other\" value=\"x\"/>"
                + "<if test=\"useNew\"> b</if></script>";
        String rebindsDatabase = "<script>SELECT id FROM t<bind name=\"_databaseId\" value=\"x\"/>"
                + "<if test=\"_databaseId == 'mysql'\"> JOIN m</if></script>";

        assertThat(expand(rebound, "", new Cases(false, Set.of())).variants()).hasSize(4);
        assertThat(expand(unrelated, "", new Cases(false, Set.of())).variants()).hasSize(2);
        assertThat(expand(rebindsDatabase, "mysql", MYSQL).variants()).hasSize(2);
    }

    @Test
    void aForeachThatRebindsAGuardRootKeepsTheLaterTestUndecided() {
        String clash = "<script>SELECT id FROM t <if test=\"x\">JOIN a</if><foreach collection=\"list\" item=\"x\""
                + " open=\"(\" close=\")\" separator=\",\">#{x}</foreach><if test=\"x\"> JOIN b</if></script>";

        assertThat(expand(clash, "", new Cases(false, Set.of())).variants()).hasSize(8);
        assertThat(expand(clash.replace("item=\"x\"", "item=\"y\"").replace("#{x}", "#{y}"), "",
                new Cases(false, Set.of())).variants()).hasSize(4);
        assertThat(expand(clash.replace("item=\"x\"", "item=\"y\" index=\"x\"").replace("#{x}", "#{y}"), "",
                new Cases(false, Set.of())).variants()).as("the index is rebound too").hasSize(8);
    }

    @Test
    void aChooseWhoseArmsAreAllRuledOutRendersNothingForIt() {
        String script = "<script>SELECT id FROM t <choose><when test=\"_databaseId == 'oracle'\">JOIN o</when>"
                + "<when test=\"_databaseId == 'db2'\">JOIN d</when></choose> WHERE id = 1</script>";

        assertThat(shapes(expand(script, "mysql", MYSQL))).containsExactlyElementsOf(
                mybatis(script, "mysql", NO_PARAMETERS)).containsExactly("SELECT id FROM t WHERE id = 1");
    }

    @Test
    void testsOutsideTheSimpleSubsetKeepBothOutcomes() {
        String script = "<script>SELECT id FROM t <if test=\"list != null and list.size() > 0\">JOIN a</if>"
                + "<if test=\"list != null and list.size() > 0\"> JOIN b</if><if test=\"v == 'Y'\"> JOIN c</if>"
                + "<if test=\"v == 'Y'\"> JOIN d</if></script>";

        assertThat(expand(script, "", new Cases(false, Set.of())).variants()).hasSize(16);
    }

    /** Value classes MyBatis and OGNL read differently: null, Booleans, Numbers, Strings, a Character, a list. */
    private static final Object[] VALUES = {null, true, false, 0, 1, "", "N", "true", "false", 'c', '\0', List.of()};

    /** Exactly the shapes MyBatis renders over {@code values}; the values must reach every combination. */
    private void assertOracle(String script, String parameter, Object... values) {
        assertThat(shapes(expand(script, "", new Cases(false, Set.of())))).as(script)
                .containsExactlyInAnyOrderElementsOf(new LinkedHashSet<>(mybatis(script, null, bindings(parameter, values))));
    }

    /** Every shape MyBatis renders over {@code values} is among the expander's (no pruned shape is runnable). */
    private void assertSound(String script, String parameter, Object... values) {
        assertThat(shapes(expand(script, "", new Cases(false, Set.of())))).as(script)
                .containsAll(mybatis(script, null, bindings(parameter, values)));
    }

    private static List<Map<String, Object>> bindings(String parameter, Object... values) {
        List<Map<String, Object>> parameters = new java.util.ArrayList<>();
        for (Object value : values) {
            Map<String, Object> binding = new HashMap<>();
            binding.put(parameter, value);
            parameters.add(binding);
        }
        return parameters;
    }

    private static MyBatisAnalysis.Expansion expand(String script, String database, Cases cases) {
        var root = MyBatisXmlInputs.script(script, ORIGIN);
        assertThat(root).isNotNull();
        var declaration = new MyBatisAnalysis.Declaration("demo.Mapper", "q", "select", "", "demo.Mapper",
                ORIGIN, root, script, null, Map.of());
        return MyBatisShapeExpander.expand(declaration, database, Map.of(), Map.of(),
                new MyBatisShapeExpander.Budget(), cases);
    }

    private static List<String> shapes(MyBatisAnalysis.Expansion expansion) {
        assertThat(expansion.reasons()).isEmpty();
        return expansion.variants().stream().map(v -> normalized(v.sql())).distinct().toList();
    }

    private static List<String> mybatis(String script, String databaseId, List<Map<String, Object>> parameters) {
        var configuration = new Configuration();
        configuration.setDatabaseId(databaseId);
        var source = new XMLLanguageDriver().createSqlSource(configuration, script, Map.class);
        return parameters.stream().map(values -> normalized(source.getBoundSql(values).getSql())).distinct().toList();
    }

    private static String normalized(String sql) {
        return sql.strip().replaceAll("\\s+", " ").replaceAll("\\s*([(),])\\s*", "$1");
    }
}
