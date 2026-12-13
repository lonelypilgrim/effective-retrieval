package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.EvidencePrecision;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.ParameterMapping;
import org.apache.ibatis.scripting.xmltags.XMLLanguageDriver;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/** Concrete MyBatis bound SQL is the oracle for the supported symbolic shape families. */
class MyBatisDynamic420RendererTest {
    private static final MyBatisAnalysis.Origin ORIGIN =
            new MyBatisAnalysis.Origin("src/main/java/example/Orders.java", 10, 27, EvidencePrecision.PARTIAL_LINE);

    @Test
    void chooseWithoutOtherwiseIncludesTheNoArmShapeAndItsFalseWitnesses() {
        String script = """
                <script>
                SELECT id FROM current_orders
                <choose>
                  <when test="high">UNION ALL SELECT id FROM high_priority</when>
                  <when test="normal">UNION ALL SELECT id FROM normal_priority</when>
                </choose>
                </script>
                """;
        var high = bound(script, Map.of("high", true, "normal", true));
        var normal = bound(script, Map.of("high", false, "normal", true));
        var neither = bound(script, Map.of("high", false, "normal", false));
        var expansion = complete(script);
        assertShapes(expansion, high, normal, neither);
        assertThat(sql(high)).isEqualTo("SELECT id FROM current_orders UNION ALL SELECT id FROM high_priority");
        assertThat(sql(neither)).isEqualTo("SELECT id FROM current_orders");
        assertThat(expansion.variants()).extracting(v -> outcomes(v, "when"))
                .containsExactly(List.of(true), List.of(false, true), List.of(false, false));
    }

    @Test
    void nestedChooseDoesNotRecordAnInnerGuardWhenItsParentWasRejected() {
        String script = """
                <script>
                SELECT id FROM inbox
                <if test="includeArchive">
                  <choose>
                    <when test="locked">UNION ALL SELECT id FROM locked_archive</when>
                    <otherwise>UNION ALL SELECT id FROM open_archive</otherwise>
                  </choose>
                </if>
                </script>
                """;
        var expansion = complete(script);
        assertShapes(expansion,
                bound(script, Map.of("includeArchive", true, "locked", true)),
                bound(script, Map.of("includeArchive", true, "locked", false)),
                bound(script, Map.of("includeArchive", false, "locked", true)));
        assertThat(expansion.variants().getFirst().conditions()).extracting(c -> c.get("kind"), c -> c.get("outcome"))
                .containsExactly(tuple("if", true), tuple("when", true));
        assertThat(expansion.variants().get(1).conditions()).extracting(c -> c.get("kind"), c -> c.get("outcome"))
                .containsExactly(tuple("if", true), tuple("when", false), tuple("otherwise", true));
        assertThat(expansion.variants().getLast().conditions()).extracting(c -> c.get("kind"), c -> c.get("outcome"))
                .containsExactly(tuple("if", false));
    }

    @Test
    void independentOptionalSubqueriesCanCoexistOrBeAbsent() {
        String script = """
                <script>
                SELECT id FROM invoices
                <where>
                  <if test="restrictCustomers">AND customer_id IN (SELECT id FROM customers)</if>
                  <if test="restrictStores">AND store_id IN (SELECT id FROM stores)</if>
                </where>
                </script>
                """;
        var expansion = complete(script);
        assertShapes(expansion,
                bound(script, Map.of("restrictCustomers", true, "restrictStores", true)),
                bound(script, Map.of("restrictCustomers", true, "restrictStores", false)),
                bound(script, Map.of("restrictCustomers", false, "restrictStores", true)),
                bound(script, Map.of("restrictCustomers", false, "restrictStores", false)));
        assertThat(expansion.variants()).extracting(v -> outcomes(v, "if"))
                .containsExactly(List.of(true, true), List.of(true, false), List.of(false, true), List.of(false, false));
        assertThat(normalized(expansion.variants().get(2).sql())).contains("WHERE store_id").doesNotContain("customers");
        assertThat(expansion.variants().getLast().sql().strip()).isEqualTo("SELECT id FROM invoices");
    }

    @Test
    void trimStripsOnlyTheConfiguredAffixesAroundAConditionalDerivedRelation() {
        String script = """
                <script>
                SELECT audit.id FROM audit
                <trim prefix="JOIN (" suffix=") derived ON derived.id = audit.id"
                      prefixOverrides="UNION ALL " suffixOverrides=",">
                  <if test="hasHistory">UNION ALL SELECT id FROM history,</if>
                </trim>
                </script>
                """;
        var present = bound(script, Map.of("hasHistory", true));
        var absent = bound(script, Map.of("hasHistory", false));
        var expansion = complete(script);
        assertShapes(expansion, present, absent);
        assertThat(sql(present)).isEqualTo("SELECT audit.id FROM audit JOIN(SELECT id FROM history)derived ON derived.id = audit.id");
        assertThat(sql(absent)).isEqualTo("SELECT audit.id FROM audit");
        assertThat(expansion.variants()).extracting(v -> outcomes(v, "if"))
                .containsExactly(List.of(true), List.of(false));
        assertThat(expansion.variants().getFirst().segments())
                .allSatisfy(segment -> assertThat(segment.origin().path()).isEqualTo(ORIGIN.path()));
    }

    @Test
    void setRemovesTheTrailingDelimiterFromEachDistinctAssignmentCombination() {
        String script = """
                <script>
                UPDATE orders
                <set>
                  revision = revision + 1,
                  <if test="setOwner">owner_id = (SELECT id FROM owners WHERE external_id = #{owner}),</if>
                  <if test="setRegion">region_id = (SELECT id FROM regions WHERE code = #{region}),</if>
                </set>
                WHERE id = #{id}
                </script>
                """;
        var both = bound(script, Map.of("setOwner", true, "setRegion", true, "owner", 3, "region", "EU", "id", 5));
        var owner = bound(script, Map.of("setOwner", true, "setRegion", false, "owner", 3, "id", 5));
        var region = bound(script, Map.of("setOwner", false, "setRegion", true, "region", "EU", "id", 5));
        var revision = bound(script, Map.of("setOwner", false, "setRegion", false, "id", 5));
        var expansion = complete(script);
        assertShapes(expansion, both, owner, region, revision);
        assertThat(both.getParameterMappings()).extracting(ParameterMapping::getProperty)
                .containsExactly("owner", "region", "id");
        assertThat(region.getParameterMappings()).extracting(ParameterMapping::getProperty)
                .containsExactly("region", "id");
        assertThat(sql(revision)).isEqualTo("UPDATE orders SET revision = revision + 1 WHERE id = ?");
        assertThat(expansion.variants()).allSatisfy(v ->
                assertThat(normalized(v.sql())).doesNotContain(",WHERE", "SET ,"));
    }

    @Test
    void foreachRepresentsAnEmptyOrNonemptyCollectionAndLetsMyBatisBindEachValue() {
        String script = """
                <script>
                SELECT id FROM notifications WHERE tenant = #{tenant}
                <if test="ids != null and !ids.isEmpty()">
                  AND id IN <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
                </if>
                </script>
                """;
        var singleton = bound(script, Map.of("tenant", 7, "ids", List.of(11)));
        var multiple = bound(script, Map.of("tenant", 7, "ids", List.of(11, 17, 23)));
        var empty = bound(script, Map.of("tenant", 7, "ids", List.of()));
        var expansion = complete(script);
        String baseline = "SELECT id FROM notifications WHERE tenant = ?";
        assertThat(sql(singleton)).isEqualTo(baseline + " AND id IN(?)");
        assertThat(sql(multiple)).isEqualTo(baseline + " AND id IN(?,?,?)");
        assertThat(sql(empty)).isEqualTo(baseline);
        assertThat(multiple.getParameterMappings()).extracting(ParameterMapping::getProperty)
                .containsExactly("tenant", "__frch_id_0", "__frch_id_1", "__frch_id_2");
        assertThat(multiple.getAdditionalParameter("__frch_id_1")).isEqualTo(17);
        assertThat(expansion.variants()).extracting(v -> normalized(v.sql()))
                .containsExactly(baseline + " AND id IN", baseline + " AND id IN(?)", baseline);
        assertThat(expansion.variants()).extracting(v -> outcomes(v, "if"))
                .containsExactly(List.of(true), List.of(true), List.of(false));
        assertThat(expansion.variants().get(0).conditions()).last()
                .satisfies(c -> assertThat(c).containsEntry("collectionState", "empty"));
        assertThat(expansion.variants().get(1).conditions()).last()
                .satisfies(c -> assertThat(c).containsEntry("collectionState", "nonempty"));
        assertThat(expansion.variants().get(2).conditions()).noneMatch(c -> c.get("kind").equals("foreach"));
    }

    @Test
    void conditionalBindStaysAValuePlaceholderForDifferentActualValues() {
        String script = """
                <script>
                SELECT id FROM catalog
                <if test="prefix != null">
                  <bind name="pattern" value="prefix + '%'"/>
                  WHERE name LIKE #{pattern,jdbcType=VARCHAR}
                </if>
                </script>
                """;
        var alpha = bound(script, Map.of("prefix", "private-alpha"));
        var beta = bound(script, Map.of("prefix", "private-beta"));
        var absent = bound(script, Map.of());
        var expansion = complete(script);
        assertShapes(expansion, alpha, absent);
        assertThat(sql(beta)).isEqualTo(sql(alpha));
        assertThat(alpha.getAdditionalParameter("pattern")).isEqualTo("private-alpha%");
        assertThat(beta.getAdditionalParameter("pattern")).isEqualTo("private-beta%");
        assertThat(absent.hasAdditionalParameter("pattern")).isFalse();
        assertThat(alpha.getParameterMappings()).singleElement().satisfies(parameter -> {
            assertThat(parameter.getProperty()).isEqualTo("pattern");
            assertThat(parameter.getJdbcType().name()).isEqualTo("VARCHAR");
        });
        assertThat(expansion.toString()).doesNotContain("private-alpha", "private-beta");
    }

    @Test
    void rawLiteralBindRendersOnlyInTheExecutingBranchDespiteAnAllowedProfileValue() {
        String script = """
                <script>
                SELECT id FROM
                <choose>
                  <when test="override">
                    <bind name="physical" value="'runtime_table'"/>
                    ${physical}
                  </when>
                  <otherwise>${physical}</otherwise>
                </choose>
                </script>
                """;
        var actual = bound(script, Map.of("override", true, "physical", "safe_table"));
        var ordinary = bound(script, Map.of("override", false, "physical", "safe_table"));
        var expansion = expand(script, Map.of("physical", List.of("safe_table")));
        assertThat(sql(actual)).isEqualTo("SELECT id FROM runtime_table");
        // Feature 459 (FR-001): the bound literal is what MyBatis renders, so the branch is no longer a hole.
        assertThat(expansion.reasons()).isEmpty();
        assertThat(expansion.variants()).extracting(v -> normalized(v.sql()), MyBatisAnalysis.Variant::unresolved)
                .containsExactly(tuple(sql(actual), false), tuple(sql(ordinary), false));
        assertThat(expansion.variants().getFirst().conditions()).extracting(c -> c.get("kind"))
                .containsExactly("when");
        assertThat(expansion.variants().getLast().conditions()).extracting(c -> c.get("kind"))
                .containsExactly("when", "otherwise", "binding");
        assertThat(expansion.variants().getLast().sql()).doesNotContain("runtime_table");
    }

    @Test
    void identifierChoicesAreCorrelatedByKeyAndIndependentAcrossKeys() {
        String script = """
                <script>
                SELECT first.id FROM ${source} first
                JOIN ${source} second ON second.id = first.parent_id
                JOIN ${lookup} ref ON ref.id = first.reference_id
                </script>
                """;
        var values = Map.of("source", List.of("west.orders", "east.orders"),
                "lookup", List.of("west.codes", "east.codes"));
        var expansion = expand(script, values);
        assertThat(expansion.reasons()).isEmpty();
        assertShapes(expansion,
                bound(script, Map.of("source", "west.orders", "lookup", "west.codes")),
                bound(script, Map.of("source", "west.orders", "lookup", "east.codes")),
                bound(script, Map.of("source", "east.orders", "lookup", "west.codes")),
                bound(script, Map.of("source", "east.orders", "lookup", "east.codes")));
        assertThat(expansion.variants()).extracting(v -> choices(v, "source"), v -> choices(v, "lookup"))
                .containsExactly(tuple(List.of(0), List.of(0)), tuple(List.of(0), List.of(1)),
                        tuple(List.of(1), List.of(0)), tuple(List.of(1), List.of(1)));
        assertThat(expansion.variants()).allSatisfy(v -> assertThat(v.conditions()).hasSize(2));
        assertThat(expansion.variants()).flatExtracting(MyBatisAnalysis.Variant::conditions)
                .allSatisfy(condition -> assertThat(condition.toString()).doesNotContain("west.", "east."));
    }

    @Test
    void knownGuardLiteralsDiscardAnUnreachableBranchBeforeExpandingItsRawIdentifier() {
        String script = """
                <script>
                SELECT id FROM live_orders
                <if test="false">UNION ALL SELECT id FROM ${untrusted}</if>
                <if test="true">UNION ALL SELECT id FROM shipped_orders</if>
                </script>
                """;
        var actual = bound(script, Map.of("untrusted", "hidden_archive"));
        var expansion = complete(script);
        assertShapes(expansion, actual);
        assertThat(sql(actual)).isEqualTo("SELECT id FROM live_orders UNION ALL SELECT id FROM shipped_orders");
        assertThat(expansion.variants()).singleElement().satisfies(v -> {
            assertThat(outcomes(v, "if")).containsExactly(false, true);
            assertThat(v.conditions()).extracting(c -> c.get("branch")).doesNotHaveDuplicates();
            assertThat(v.sql()).doesNotContain(MyBatisAnalysis.HOLE, "hidden_archive");
        });
    }

    @Test
    void escapedRawTextCanBeEvaluatedAfterMyBatisRemovesTheEscape() {
        String script = """
                <script>
                SELECT id FROM readings WHERE code = #{row.code,jdbcType=VARCHAR}
                  AND marker = '\\${literal}'
                </script>
                """;
        String runtime = "x' || (SELECT MAX(code) FROM audit.extra) || 'y";
        var actual = bound(script, Map.of("row", Map.of("code", "A"), "literal", runtime));
        assertThat(sql(actual)).isEqualTo(
                "SELECT id FROM readings WHERE code = ? AND marker = 'x' ||(SELECT MAX(code)FROM audit.extra)|| 'y'");
        assertThat(actual.getParameterMappings()).singleElement()
                .extracting(ParameterMapping::getProperty).isEqualTo("row.code");

        var expansion = expand(script, Map.of("literal", List.of("bounded_name")));
        assertThat(expansion.reasons()).containsExactly("unknown_substitution");
        assertThat(expansion.variants()).singleElement().satisfies(v -> {
            assertThat(v.unresolved()).isTrue();
            assertThat(normalized(v.sql())).isEqualTo("SELECT id FROM readings WHERE code = ? AND marker = '"
                    + MyBatisAnalysis.HOLE + "'");
            assertThat(v.conditions()).singleElement().satisfies(condition ->
                    assertThat(condition).containsEntry("kind", "unresolved").containsEntry("reason", "unknown_substitution"));
            assertThat(v.toString()).doesNotContain("audit.extra", "bounded_name");
        });
    }

    private static MyBatisAnalysis.Expansion complete(String script) {
        var result = expand(script, Map.of());
        assertThat(result.reasons()).isEmpty();
        assertThat(result.variants()).allSatisfy(v -> {
            assertThat(v.noMapping()).isFalse();
            assertThat(v.unresolved()).isFalse();
        });
        return result;
    }

    private static MyBatisAnalysis.Expansion expand(String script, Map<String, List<String>> values) {
        var node = MyBatisXmlInputs.script(script, ORIGIN);
        assertThat(node).isNotNull();
        var declaration = new MyBatisAnalysis.Declaration("example.Orders", "find", "select", "",
                "example.Orders", ORIGIN, node, script, null, Map.of());
        return MyBatisShapeExpander.expand(declaration, "", List.of(), values);
    }

    private static BoundSql bound(String script, Map<String, ?> parameters) {
        var source = new XMLLanguageDriver().createSqlSource(new Configuration(), script, Map.class);
        return source.getBoundSql(parameters);
    }

    private static List<Object> outcomes(MyBatisAnalysis.Variant variant, String kind) {
        return variant.conditions().stream().filter(condition -> kind.equals(condition.get("kind")))
                .map(condition -> condition.get("outcome")).toList();
    }

    private static List<Object> choices(MyBatisAnalysis.Variant variant, String key) {
        return variant.conditions().stream().filter(condition -> key.equals(condition.get("key")))
                .map(condition -> condition.get("choice")).toList();
    }

    private static void assertShapes(MyBatisAnalysis.Expansion expansion, BoundSql... reference) {
        assertThat(expansion.variants()).extracting(v -> normalized(v.sql()))
                .containsExactly(java.util.Arrays.stream(reference).map(MyBatisDynamic420RendererTest::sql)
                        .toArray(String[]::new));
    }

    private static String sql(BoundSql sql) {
        return normalized(sql.getSql());
    }

    private static String normalized(String sql) {
        return sql.strip().replaceAll("\\s+", " ").replaceAll("\\s*([(),])\\s*", "$1");
    }
}
