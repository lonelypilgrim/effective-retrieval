package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.ibatis.scripting.xmltags.XMLLanguageDriver;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/**
 * Feature 459 (ROADMAP #342): the expander renders literal binds (FR-001, FR-002), treats every bound name in a
 * {@code ${}} key as a shadow (FR-002), renders simple repeatable {@code <foreach>} forms as one iteration
 * (FR-004), and in seeding mode gives every fan-out arm a shape (FR-005). MyBatis 3.5.19 is the oracle wherever
 * it can render the script.
 */
class MyBatisBoundedShapesExpanderTest {
    private static final MyBatisAnalysis.Origin ORIGIN =
            new MyBatisAnalysis.Origin("demo/Mapper.java", 12, 16, EvidencePrecision.PARTIAL_LINE);
    private static final String FILLERS = fillers(7);

    @TempDir Path root;

    @Test
    void aQuotedLiteralBindRendersThroughItsExactSubstitution() {
        for (var literal : List.of(
                tuple("'orders'", "orders"), tuple("\"orders\"", "orders"), tuple("'o'", "o"),
                tuple(" 'orders' ", "orders"), tuple("'app.orders'", "app.orders"))) {
            String value = (String) literal.toList().get(0);
            String table = (String) literal.toList().get(1);
            String quote = value.contains("\"") ? "'" : "\"";
            String script = "<script><bind name=\"t\" value=" + quote + value + quote + "/>SELECT id FROM ${t}</script>";
            var result = expand(script, Map.of("t", List.of("configured")), false);
            assertThat(result.reasons()).as(value).isEmpty();
            assertThat(result.variants()).as(value).singleElement().satisfies(v -> {
                assertThat(normalized(v.sql())).isEqualTo("SELECT id FROM " + table);
                assertThat(v.unresolved()).isFalse();
                assertThat(v.conditions()).isEmpty();
            });
            assertThat(render(script, Map.of())).as(value).isEqualTo("SELECT id FROM " + table);
        }
    }

    @Test
    void aValueThatIsNotAValidLiteralIdentifierStaysAHole() {
        for (String value : List.of("'a' + 'b'", "tableName", "''", "'or\\ders'", "'orders o'", "'x;drop'", "'orders")) {
            String quote = value.contains("\"") ? "'" : "\"";
            var result = expand("<script><bind name=\"t\" value=" + quote + value + quote
                    + "/>SELECT id FROM ${t}</script>", Map.of("t", List.of("configured")), false);
            assertThat(result.reasons()).as(value).containsExactly("unknown_substitution");
            assertThat(result.variants()).as(value).singleElement().satisfies(v -> {
                assertThat(v.sql()).contains(MyBatisAnalysis.HOLE).doesNotContain("configured");
                assertThat(v.conditions()).extracting(c -> c.get("detail")).containsExactly("unresolved_value");
            });
        }
    }

    @Test
    void aDottedBindNameNeverRendersItsLiteral() {
        var result = expand("<script><bind name=\"t.name\" value=\"'orders'\"/>SELECT id FROM ${t.name}</script>",
                Map.of("t.name", List.of("configured")), false);

        assertThat(result.reasons()).containsExactly("unknown_substitution");
        assertThat(result.variants()).singleElement().satisfies(v ->
                assertThat(v.sql()).contains(MyBatisAnalysis.HOLE).doesNotContain("orders", "configured"));
    }

    @Test
    void aBoundNameShadowsEveryKeyThatMentionsIt() {
        for (String key : List.of("t.name", "t[0]", "f(t)", "t ?: u")) {
            var result = expand("<script><bind name=\"t\" value=\"'x'\"/>SELECT id FROM ${" + key + "}</script>",
                    Map.of(key, List.of("configured")), false);
            assertThat(result.reasons()).as(key).containsExactly("unknown_substitution");
            assertThat(result.variants()).as(key).singleElement()
                    .satisfies(v -> assertThat(v.sql()).contains(MyBatisAnalysis.HOLE).doesNotContain("configured"));
        }
        var spaced = expand("<script><bind name=\"t\" value=\"'x_t'\"/>SELECT id FROM ${ t }</script>", Map.of(), false);
        assertThat(spaced.reasons()).isEmpty();
        assertThat(spaced.variants()).extracting(v -> normalized(v.sql())).containsExactly("SELECT id FROM x_t");
        var unrelated = expand("<script><bind name=\"u\" value=\"'x'\"/>SELECT id FROM ${t.name}</script>",
                Map.of("t.name", List.of("configured")), false);
        assertThat(unrelated.reasons()).isEmpty();
        assertThat(unrelated.variants()).extracting(v -> normalized(v.sql())).containsExactly("SELECT id FROM configured");
    }

    @Test
    void aLaterBindReplacesTheEarlierOneAndCarriesItsOwnOrigin() throws Exception {
        var inputs = xml("""
                <mapper namespace="demo.Binds">
                  <select id="q">
                    <bind name="t" value="'first_t'"/>
                    <bind name="t" value="'orders'"/>
                    SELECT id FROM ${t}
                  </select>
                  <select id="unknown"><bind name="t" value="'orders'"/><bind name="t" value="tableName"/>SELECT id FROM ${t}</select>
                </mapper>
                """);
        var q = declaration(inputs, "q");
        var result = MyBatisShapeExpander.expand(q, "", inputs.fragments(), Map.of());

        assertThat(result.reasons()).isEmpty();
        var second = q.sql().children().stream().filter(n -> n.tag().equals("bind")).toList().get(1).origin();
        assertThat(second.startLine()).isEqualTo(4);
        assertThat(result.variants()).singleElement().satisfies(v -> {
            assertThat(normalized(v.sql())).isEqualTo("SELECT id FROM orders");
            int at = v.sql().indexOf("orders");
            assertThat(v.originFor(at, at + "orders".length(), q.origin())).isEqualTo(second);
        });
        var unknown = MyBatisShapeExpander.expand(declaration(inputs, "unknown"), "", inputs.fragments(), Map.of());
        assertThat(unknown.reasons()).containsExactly("unknown_substitution");
    }

    @Test
    void aBindInsideAGuardHoldsOnlyInTheShapesThatTakeIt() {
        String script = "<script><if test=\"x\"><bind name=\"t\" value=\"'a_t'\"/></if>SELECT id FROM ${t}</script>";
        var result = expand(script, Map.of("t", List.of("cfg_t")), false);

        assertThat(result.reasons()).isEmpty();
        assertThat(result.variants()).extracting(v -> normalized(v.sql()))
                .containsExactly("SELECT id FROM a_t", "SELECT id FROM cfg_t");
        assertThat(render(script, Map.of("x", true))).isEqualTo("SELECT id FROM a_t");
    }

    @Test
    void aForeachItemNameMakesAnEarlierLiteralUnknownAfterTheLoop() {
        var result = expand("""
                <script><bind name="t" value="'a_t'"/>SELECT id FROM x WHERE id IN
                <foreach collection="ids" item="t" open="(" close=")" separator=",">#{t}</foreach>
                UNION SELECT id FROM ${t}</script>
                """, Map.of("t", List.of("cfg_t")), false);

        assertThat(result.reasons()).containsExactly("unknown_substitution");
        assertThat(result.variants()).hasSize(2).allSatisfy(v ->
                assertThat(v.sql()).contains(MyBatisAnalysis.HOLE).doesNotContain("a_t", "cfg_t"));
    }

    @Test
    void everyRepeatableSeparatorRendersTheEmptyAndOneIterationShapes() {
        for (String separator : List.of(",", " OR ", " AND ", "or", "  Union   ALL  ", " UNION ")) {
            String script = "<script>SELECT id FROM o WHERE <foreach collection=\"ids\" item=\"i\" separator=\""
                    + separator + "\">id = #{i}</foreach></script>";
            var result = expand(script, Map.of(), false);
            assertThat(result.reasons()).as(separator).isEmpty();
            assertThat(result.variants()).as(separator)
                    .extracting(v -> normalized(v.sql()), v -> v.conditions().getFirst().get("collectionState"))
                    .containsExactly(tuple("SELECT id FROM o WHERE", "empty"),
                            tuple("SELECT id FROM o WHERE id = ?", "nonempty"));
            assertThat(render(script, Map.of("ids", List.of()))).isEqualTo("SELECT id FROM o WHERE");
            assertThat(render(script, Map.of("ids", List.of(1)))).isEqualTo("SELECT id FROM o WHERE id = ?");
        }
    }

    @Test
    void aMultiParameterRowAndAnOpenCloseRenderVerbatim() {
        String values = "<script>INSERT INTO t (a, b, c) VALUES <foreach collection=\"rows\" item=\"row\" separator=\",\">"
                + "(#{row.id}, #{row.name}, #{row.status})</foreach></script>";
        var rows = expand(values, Map.of(), false);
        assertThat(rows.reasons()).isEmpty();
        assertThat(rows.variants()).extracting(v -> normalized(v.sql()))
                .containsExactly("INSERT INTO t(a,b,c)VALUES", "INSERT INTO t(a,b,c)VALUES(?,?,?)");
        assertThat(render(values, Map.of("rows", List.of(Map.of("id", 1, "name", "n", "status", "s")))))
                .isEqualTo("INSERT INTO t(a,b,c)VALUES(?,?,?)");

        String wrapped = "<script>SELECT id FROM o WHERE k = 1 <foreach collection=\"ids\" item=\"i\" open=\"AND (\" "
                + "close=\")\" separator=\" OR \">id = #{i}</foreach></script>";
        var open = expand(wrapped, Map.of(), false);
        assertThat(open.variants()).extracting(v -> normalized(v.sql()))
                .containsExactly("SELECT id FROM o WHERE k = 1", "SELECT id FROM o WHERE k = 1 AND(id = ?)");
        assertThat(render(wrapped, Map.of("ids", List.of(1)))).isEqualTo("SELECT id FROM o WHERE k = 1 AND(id = ?)");
    }

    @Test
    void theInListShapeOf026RendersByteForByte() {
        var result = expand("<script>SELECT id FROM o WHERE id IN <foreach collection=\"ids\" item=\"i\" open=\"(\" "
                + "close=\")\" separator=\",\"> #{i} </foreach></script>", Map.of(), false);

        assertThat(result.reasons()).isEmpty();
        assertThat(result.variants()).extracting(MyBatisAnalysis.Variant::sql)
                .containsExactly("SELECT id FROM o WHERE id IN ", "SELECT id FROM o WHERE id IN  ( ? )");
    }

    @Test
    void anUnrepeatableForeachStaysTheHoleOf026() {
        for (var form : List.of(
                tuple("<foreach collection=\"ids\" item=\"i\">#{i}</foreach>", "foreach_shape"),
                tuple("<foreach collection=\"ids\" item=\"i\" separator=\" FROM \">a</foreach>", "foreach_shape"),
                tuple("<foreach collection=\"ids\" item=\"i\" separator=\",\">${i}</foreach>", "foreach_shape"),
                tuple("<foreach collection=\"ids\" item=\"i\" separator=\",\">\\#{i}</foreach>", "foreach_shape"),
                tuple("<foreach collection=\"ids\" item=\"i\" separator=\",\">#{i</foreach>", "foreach_shape"),
                tuple("<foreach collection=\"ids\" item=\"i\" open=\"(#{a},\" close=\")\" separator=\",\">#{i}</foreach>",
                        "foreach_shape"),
                tuple("<foreach collection=\"ids\" item=\"i\" open=\"(\" close=\"#{a})\" separator=\",\">#{i}</foreach>",
                        "foreach_shape"),
                tuple("<foreach collection=\"ids\" item=\"i\" separator=\",\">  </foreach>", "foreach_shape"),
                tuple("<foreach collection=\"\" item=\"i\" separator=\",\">#{i}</foreach>", "foreach_shape"),
                tuple("<foreach collection=\"ids\" item=\"i\" separator=\",\"><if test=\"x\">#{i}</if></foreach>",
                        "foreach_body"))) {
            String foreach = (String) form.toList().get(0);
            var result = expand("<script>SELECT id FROM o WHERE id IN " + foreach + "</script>", Map.of(), false);
            assertThat(result.reasons()).as(foreach).containsExactly("unsupported_sql");
            assertThat(result.variants()).as(foreach).singleElement().satisfies(v -> {
                assertThat(v.sql()).contains(MyBatisAnalysis.HOLE);
                assertThat(v.conditions()).extracting(c -> c.get("detail")).containsExactly(form.toList().get(1));
            });
        }
    }

    @Test
    void includePropertiesResolveInTheForeachBodyAndSeparator() throws Exception {
        var inputs = xml("""
                <mapper namespace="demo.Binds">
                  <sql id="list"><foreach collection="ids" item="i" separator="${sep}">${col} = #{i}</foreach></sql>
                  <select id="q">SELECT id FROM o WHERE <include refid="list"><property name="sep" value=" OR "/><property name="col" value="code"/></include></select>
                </mapper>
                """);
        var result = MyBatisShapeExpander.expand(declaration(inputs, "q"), "", inputs.fragments(), Map.of());

        assertThat(result.reasons()).isEmpty();
        assertThat(result.variants()).extracting(v -> normalized(v.sql()))
                .containsExactly("SELECT id FROM o WHERE", "SELECT id FROM o WHERE code = ?");
    }

    @Test
    void seedingGivesALateChooseArmAShapeThatDepthFirstNeverReaches() {
        String script = "<script>SELECT o.id FROM e o WHERE 1 = 1 <choose><when test=\"a != null\"> AND o.a = 1</when>"
                + "<otherwise> AND o.c = 2</otherwise></choose>" + FILLERS + "</script>";

        var depthFirst = expand(script, Map.of(), false);
        assertThat(depthFirst.reasons()).containsExactly("variant_limit");
        assertThat(depthFirst.variants()).hasSize(32).noneSatisfy(v -> assertThat(v.sql()).contains("o.c = 2"));

        var seeded = expand(script, Map.of(), true);
        assertThat(seeded.reasons()).isEmpty();
        assertThat(seeded.variants()).hasSize(9);
        assertThat(seeded.variants()).filteredOn(v -> v.sql().contains("o.c = 2")).singleElement()
                .satisfies(v -> assertThat(v.conditions()).extracting(c -> c.get("kind"), c -> c.get("outcome"))
                        .startsWith(tuple("when", false), tuple("otherwise", true)));
        assertThat(seeded.variants()).filteredOn(v -> v.sql().contains("o.a = 1")).hasSize(8);
    }

    @Test
    void seedingTakesAChooseFallThroughWithoutOtherwise() {
        var seeded = expand("<script>SELECT id FROM e WHERE 1 = 1 <choose><when test=\"a\"> AND a = 1</when>"
                + "<when test=\"b\"> AND b = 1</when></choose>" + FILLERS + "</script>", Map.of(), true);

        assertThat(seeded.variants()).hasSize(10);
        assertThat(seeded.variants()).filteredOn(v -> v.sql().contains("b = 1")).hasSize(1);
        assertThat(seeded.variants()).filteredOn(v -> !v.sql().contains("a = 1") && !v.sql().contains("b = 1"))
                .singleElement().satisfies(v -> assertThat(v.conditions()).extracting(c -> c.get("kind"), c -> c.get("outcome"))
                        .startsWith(tuple("when", false), tuple("when", false)));
    }

    @Test
    void aDecidedFalseArmIsNotViableSoTheNextArmIsTheFirst() {
        String script = "<script>SELECT id FROM e WHERE 1 = 1 <choose><when test=\"_databaseId == 'oracle'\"> AND ora = 1"
                + "</when><otherwise> AND dflt = 1</otherwise></choose>" + FILLERS + "</script>";
        var declaration = declaration(script);
        var seeded = MyBatisShapeExpander.expand(declaration, "", Map.of(), Map.of(), new MyBatisShapeExpander.Budget(),
                new MyBatisShapeExpander.Cases(false, Set.of("oracle")), true);

        assertThat(seeded.reasons()).isEmpty();
        assertThat(seeded.variants()).hasSize(8).allSatisfy(v -> {
            assertThat(v.sql()).contains("dflt = 1").doesNotContain("ora = 1");
            assertThat(v.conditions().getFirst()).containsEntry("kind", "when").containsEntry("outcome", false)
                    .containsEntry("decidedBy", "databaseId");
        });
    }

    @Test
    void seedingTakesEveryConfiguredIdentifierAndBothForeachStates() {
        var identifiers = expand("<script>SELECT id FROM ${t} WHERE 1 = 1" + FILLERS + "</script>",
                Map.of("t", List.of("a_t", "b_t", "c_t")), true);
        assertThat(identifiers.variants()).hasSize(10);
        for (String table : List.of("b_t", "c_t")) {
            assertThat(identifiers.variants()).filteredOn(v -> v.sql().contains(table)).hasSize(1);
        }

        var foreach = expand("<script>SELECT id FROM o WHERE 1 = 1 <foreach collection=\"ids\" item=\"i\" "
                + "open=\"AND id IN (\" close=\")\" separator=\",\">#{i}</foreach>" + FILLERS + "</script>", Map.of(), true);
        assertThat(foreach.variants()).hasSize(9);
        assertThat(foreach.variants()).filteredOn(v -> v.sql().contains("id IN")).singleElement()
                .satisfies(v -> assertThat(v.conditions().getFirst()).containsEntry("collectionState", "nonempty"));
    }

    @Test
    void anArmAnEarlierShapeTookIsSkippedUnlessItIsTheOnlyViableOne() {
        // A literally false guard has one viable arm, so every shape takes it.
        var onlyViable = expand("<script>SELECT 1<if test=\"a != null\"> AND a = 1</if><if test=\"false\"> AND x = 1</if>"
                + "</script>", Map.of(), true);
        assertThat(onlyViable.variants()).extracting(v -> normalized(v.sql()))
                .containsExactly("SELECT 1 AND a = 1", "SELECT 1");

        var foreach = expand("<script>SELECT id FROM o WHERE 1 = 1<if test=\"a != null\"> AND a = 1</if> <foreach "
                + "collection=\"ids\" item=\"i\" open=\"AND id IN (\" close=\")\" separator=\",\">#{i}</foreach></script>",
                Map.of(), true);
        assertThat(foreach.variants()).extracting(v -> normalized(v.sql())).containsExactly(
                "SELECT id FROM o WHERE 1 = 1 AND a = 1", "SELECT id FROM o WHERE 1 = 1 AND a = 1 AND id IN(?)",
                "SELECT id FROM o WHERE 1 = 1");

        var choice = expand("<script>SELECT id<if test=\"a != null\">, a</if> FROM ${t}</script>",
                Map.of("t", List.of("x_t", "y_t")), true);
        assertThat(choice.variants()).extracting(v -> normalized(v.sql()))
                .containsExactly("SELECT id,a FROM x_t", "SELECT id,a FROM y_t", "SELECT id FROM x_t");
    }

    @Test
    void twoSubstitutionsInOneTextAreSeparateFanOuts() {
        var seeded = expand("<script>SELECT id FROM ${t} JOIN ${u}</script>",
                Map.of("t", List.of("a_t", "b_t"), "u", List.of("c_u", "d_u")), true);
        assertThat(seeded.variants()).extracting(v -> normalized(v.sql()))
                .containsExactly("SELECT id FROM a_t JOIN c_u", "SELECT id FROM a_t JOIN d_u", "SELECT id FROM b_t JOIN c_u");
    }

    @Test
    void anArmTakenAsTheOnlyViableOneIsStillRecordedAsTaken() {
        // p == 1 decides the later p != 1 false, until the otherwise arm rebinds p and leaves it undecided.
        String script = "<script>SELECT 1<if test=\"p == 1\"> AND a = 1</if><choose><when test=\"q != null\"> AND q = 1"
                + "</when><otherwise><bind name=\"p\" value=\"r\"/></otherwise></choose><if test=\"p != 1\"> AND b = 1</if>"
                + "</script>";
        var seeded = MyBatisShapeExpander.expand(declaration(script), "", Map.of(), Map.of(),
                new MyBatisShapeExpander.Budget(), new MyBatisShapeExpander.Cases(false, Set.of()), true);
        assertThat(seeded.variants()).extracting(v -> normalized(v.sql())).containsExactly(
                "SELECT 1 AND a = 1 AND q = 1", "SELECT 1 AND a = 1 AND b = 1", "SELECT 1 AND q = 1 AND b = 1");
    }

    @Test
    void aBindNamedValueStaysUnknownBecauseMyBatisRebindsItToASimpleParameter() {
        String script = "<script><bind name=\"value\" value=\"'orders'\"/>SELECT id FROM ${value}</script>";
        var source = new XMLLanguageDriver().createSqlSource(new Configuration(), script, String.class);
        assertThat(normalized(source.getBoundSql("archive").getSql())).isEqualTo("SELECT id FROM archive");
        assertThat(normalized(source.getBoundSql(null).getSql())).isEqualTo("SELECT id FROM");

        var result = expand(script, Map.of(), false);
        assertThat(result.reasons()).containsExactly("unknown_substitution");
        assertThat(result.variants()).singleElement()
                .satisfies(v -> assertThat(v.sql()).contains(MyBatisAnalysis.HOLE).doesNotContain("orders"));
    }

    @Test
    void eachIncludeOfAFragmentSeedsItsOwnArms() throws Exception {
        var inputs = xml("""
                <mapper namespace="demo.Binds">
                  <select id="twice">SELECT id FROM <include refid="src"><property name="tbl" value="a_t"/></include> JOIN <include refid="src"><property name="tbl" value="b_t"/></include></select>
                  <sql id="src"><choose><when test="x != null">w_t</when><otherwise>${tbl}</otherwise></choose></sql>
                </mapper>
                """);
        var seeded = MyBatisShapeExpander.expand(declaration(inputs, "twice"), "",
                MyBatisShapeExpander.indexFragments(inputs.fragments()), Map.of(), new MyBatisShapeExpander.Budget(),
                null, true);
        assertThat(seeded.reasons()).isEmpty();
        assertThat(seeded.variants()).extracting(v -> normalized(v.sql())).containsExactly(
                "SELECT id FROM w_t JOIN w_t", "SELECT id FROM w_t JOIN b_t", "SELECT id FROM a_t JOIN w_t");
    }

    @Test
    void theSeedCountIsOnePlusEveryExtraAlternativeUntilTheBudget() {
        for (int guards = 1; guards <= 13; guards += 4) {
            var seeded = expand("<script>SELECT 1" + fillers(guards) + "</script>", Map.of(), true);
            assertThat(seeded.reasons()).as("%s guards", guards).isEmpty();
            assertThat(seeded.variants()).as("%s guards", guards).hasSize(guards + 1);
        }
        var over = expand("<script>SELECT 1" + fillers(40) + "</script>", Map.of(), true);
        assertThat(over.reasons()).containsExactly("variant_limit");
        assertThat(over.variants()).hasSizeLessThanOrEqualTo(32);
    }

    @Test
    void aSeededShapeIsAShapeTheUnseededExpansionAlsoRenders() {
        for (String script : List.of(
                "<script>SELECT id FROM ${t} <where><if test=\"a\">AND a = 1</if><choose><when test=\"b\">AND b = 1</when>"
                        + "<otherwise>AND c = 1</otherwise></choose><foreach collection=\"ids\" item=\"i\" open=\"AND id IN (\" "
                        + "close=\")\" separator=\",\">#{i}</foreach></where></script>",
                "<script>SELECT id FROM o <if test=\"a\"><if test=\"b\">JOIN b ON 1 = 1</if></if><if test=\"c\"> JOIN c ON 1 = 1"
                        + "</if><bind name=\"t\" value=\"'z'\"/> WHERE ${t}.k = 1</script>")) {
            var identifiers = Map.of("t", List.of("a_t", "b_t"));
            var full = expand(script, identifiers, false);
            var seeded = expand(script, identifiers, true);
            assertThat(full.reasons()).isEmpty();
            assertThat(seeded.variants()).hasSizeLessThan(full.variants().size());
            assertThat(full.variants()).extracting(v -> tuple(v.sql(), v.conditions()))
                    .containsAll(seeded.variants().stream().map(v -> tuple(v.sql(), v.conditions())).toList());
        }
    }

    @Test
    void withoutSeedingTheExpansionIsTheDefaultOverload() {
        String script = "<script>SELECT o.id FROM e o WHERE 1 = 1 <choose><when test=\"a != null\"> AND o.a = 1</when>"
                + "<otherwise> AND o.c = 2</otherwise></choose>" + fillers(3) + "</script>";
        var declaration = declaration(script);
        var plain = MyBatisShapeExpander.expand(declaration, "", Map.of(), Map.of());
        var unseeded = MyBatisShapeExpander.expand(declaration, "", Map.of(), Map.of(), new MyBatisShapeExpander.Budget(),
                null, false);

        assertThat(unseeded.reasons()).isEqualTo(plain.reasons());
        assertThat(unseeded.variants()).isEqualTo(plain.variants());
    }

    private static String fillers(int count) {
        var fillers = new StringBuilder();
        for (int i = 0; i < count; i++) {
            fillers.append("<if test=\"f").append(i).append(" != null\"> AND c").append(i).append(" = 1</if>");
        }
        return fillers.toString();
    }

    private MyBatisAnalysis.Inputs xml(String mapper) throws Exception {
        Path resources = Files.createDirectories(root.resolve("src/main/resources"));
        Files.writeString(resources.resolve("Binds.xml"), mapper);
        return MyBatisXmlInputs.read(root, new ExtractionContext(null, null));
    }

    private static MyBatisAnalysis.Declaration declaration(MyBatisAnalysis.Inputs inputs, String id) {
        return inputs.declarations().stream().filter(d -> d.name().equals(id)).findFirst().orElseThrow();
    }

    private static MyBatisAnalysis.Declaration declaration(String script) {
        var node = MyBatisXmlInputs.script(script, ORIGIN);
        assertThat(node).isNotNull();
        return new MyBatisAnalysis.Declaration("demo.Mapper", "q", "select", "", "demo.Mapper", ORIGIN, node, script,
                null, Map.of());
    }

    private static MyBatisAnalysis.Expansion expand(String script, Map<String, List<String>> identifiers, boolean seed) {
        return MyBatisShapeExpander.expand(declaration(script), "", Map.of(), identifiers,
                new MyBatisShapeExpander.Budget(), null, seed);
    }

    private static String render(String script, Map<String, ?> values) {
        var source = new XMLLanguageDriver().createSqlSource(new Configuration(), script, Map.class);
        return normalized(source.getBoundSql(values).getSql());
    }

    private static String normalized(String sql) {
        return sql.strip().replaceAll("\\s+", " ").replaceAll("\\s*([(),])\\s*", "$1");
    }
}
