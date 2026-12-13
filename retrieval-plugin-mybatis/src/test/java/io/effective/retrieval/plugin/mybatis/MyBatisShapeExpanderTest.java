package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.scripting.xmltags.XMLLanguageDriver;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class MyBatisShapeExpanderTest {
    private static final MyBatisAnalysis.Origin JAVA_ORIGIN =
            new MyBatisAnalysis.Origin("demo/Mapper.java", 12, 16, EvidencePrecision.PARTIAL_LINE);

    @Test
    void agreesWithReferenceRendererOnOrderedChooseAndWhere() {
        String script = """
                <script>SELECT * FROM base_table
                <where>
                  <choose>
                    <when test="id != null">AND id = #{id}</when>
                    <when test="author != null">OR author = #{author}</when>
                  </choose>
                </where>
                </script>
                """;
        var result = expand(script);
        assertThat(result.reasons()).isEmpty();
        assertThat(result.variants()).extracting(v -> normalized(v.sql())).containsExactly(
                render(script, Map.of("id", 1, "author", 2)),
                render(script, Map.of("author", 2)),
                render(script, Map.of()));
        assertThat(result.variants().get(1).conditions()).hasSize(2);
        assertThat(result.variants().get(1).conditions()).extracting(c -> c.get("outcome"))
                .containsExactly(false, true);
        assertThat(result.variants().get(2).conditions()).extracting(c -> c.get("outcome"))
                .containsExactly(false, false);
    }

    @Test
    void xmlAndScriptHaveTheSameTrimSetAndListShapes(@TempDir Path project) throws Exception {
        String body = """
                UPDATE orders
                <set><if test="qty != null"> qty=#{qty}, </if></set>
                <trim prefix="WHERE" prefixOverrides="AND |OR " suffixOverrides=",">
                  AND id IN <foreach item="item" collection="ids" open="(" close=")" separator=",">
                    #{item}
                  </foreach>,
                </trim>
                """;
        String script = "<script>" + body + "</script>";
        Path resources = Files.createDirectories(project.resolve("src/main/resources"));
        Files.writeString(resources.resolve("Mapper.xml"),
                "<mapper namespace=\"demo.Mapper\"><update id=\"one\">" + body + "</update></mapper>");
        var inputs = MyBatisXmlInputs.read(project, new ExtractionContext(null, null));
        var xml = MyBatisShapeExpander.expand(inputs.declarations().getFirst(), "", inputs.fragments(), Map.of());
        var java = expand(script);
        assertThat(xml.variants()).extracting(v -> normalized(v.sql()))
                .containsExactlyElementsOf(java.variants().stream().map(v -> normalized(v.sql())).toList());
        assertThat(java.reasons()).isEmpty();
        assertThat(java.variants()).extracting(v -> normalized(v.sql())).containsExactlyInAnyOrder(
                render(script, Map.of("qty", 1, "ids", List.of(4))),
                render(script, Map.of("qty", 1, "ids", List.of())),
                render(script, Map.of("ids", List.of(4))),
                render(script, Map.of("ids", List.of())));
        assertThat(render(script, Map.of("qty", 1, "ids", List.of(4, 5))))
                .isEqualTo("UPDATE orders SET qty=? WHERE id IN(?,?)");
        assertThat(xml.variants()).allSatisfy(v -> assertThat(v.segments()).allSatisfy(segment -> {
            assertThat(segment.start()).isLessThan(segment.end());
            assertThat(segment.end()).isLessThanOrEqualTo(v.sql().length());
            assertThat(segment.origin().path()).endsWith("Mapper.xml");
        }));
    }

    @Test
    void includesUseDatabaseCaseAndLexicallyScopedProperties(@TempDir Path project) throws Exception {
        Path resources = Files.createDirectories(project.resolve("src/main/resources"));
        Files.writeString(resources.resolve("A.xml"), """
                <mapper namespace="demo.A">
                  <select id="q">
                    SELECT * FROM <include refid="demo.B.target"><property name="schema" value="audit"/></include>
                    JOIN <include refid="demo.B.target"><property name="schema" value="sales"/></include> j ON 1=1
                  </select>
                  <sql id="leaf">${schema}.orders</sql>
                </mapper>
                """);
        Files.writeString(resources.resolve("B.xml"), """
                <mapper namespace="demo.B">
                  <sql id="target"><include refid="leaf"/></sql>
                  <sql id="target" databaseId="vendor">${schema}.vendor_orders</sql>
                </mapper>
                """);
        var inputs = MyBatisXmlInputs.read(project, new ExtractionContext(null, null));
        var declaration = inputs.declarations().getFirst();
        var defaults = MyBatisShapeExpander.expand(declaration, "", inputs.fragments(), Map.of());
        var vendor = MyBatisShapeExpander.expand(declaration, "vendor", inputs.fragments(), Map.of());
        assertThat(defaults.reasons()).isEmpty();
        assertThat(vendor.reasons()).isEmpty();
        assertThat(defaults.variants()).extracting(v -> normalized(v.sql()))
                .containsExactly("SELECT * FROM audit.orders JOIN sales.orders j ON 1=1");
        assertThat(vendor.variants()).extracting(v -> normalized(v.sql()))
                .containsExactly("SELECT * FROM audit.vendor_orders JOIN sales.vendor_orders j ON 1=1");
        assertThat(declaration.sourceSql()).doesNotContain("vendor_orders", "audit.orders");
        assertThat(vendor.variants().getFirst().segments()).extracting(s -> s.origin().path())
                .contains("src/main/resources/B.xml");
    }

    @Test
    void missingAndCyclicIncludesCarryTheirOwnLocations(@TempDir Path project) throws Exception {
        Path resources = Files.createDirectories(project.resolve("src/main/resources"));
        Files.writeString(resources.resolve("Mapper.xml"), """
                <mapper namespace="demo.Mapper">
                  <select id="q">SELECT * FROM base_table
                    <include refid="missing"/>
                    <include refid="cycle"/>
                  </select>
                  <sql id="cycle"><include refid="cycle"/></sql>
                </mapper>
                """);
        var inputs = MyBatisXmlInputs.read(project, new ExtractionContext(null, null));
        var result = MyBatisShapeExpander.expand(inputs.declarations().getFirst(), "", inputs.fragments(), Map.of());
        assertThat(result.reasons()).containsExactly("include_unresolved");
        assertThat(result.variants()).singleElement().satisfies(v -> {
            assertThat(v.unresolved()).isTrue();
            assertThat(v.sql()).contains("FROM base_table", MyBatisAnalysis.HOLE);
            assertThat(v.conditions()).filteredOn(c -> c.get("kind").equals("unresolved"))
                    .extracting(c -> c.get("detail")).containsExactly("missing", "cycle");
            assertThat(v.conditions()).filteredOn(c -> c.get("kind").equals("unresolved"))
                    .extracting(c -> c.get("lineStart")).containsExactly(3, 6);
        });
    }

    @Test
    void repeatsFiniteBindingChoiceAndDoesNotExposeValuesInConditions() {
        String script = """
                <script>SELECT * FROM ${table} a JOIN ${table} b ON a.id=b.id</script>
                """;
        var result = expand(script, Map.of("table", List.of("audit.records", "sales.archive")));
        assertThat(result.reasons()).isEmpty();
        assertThat(result.variants()).extracting(v -> normalized(v.sql())).containsExactly(
                "SELECT * FROM audit.records a JOIN audit.records b ON a.id=b.id",
                "SELECT * FROM sales.archive a JOIN sales.archive b ON a.id=b.id");
        assertThat(result.variants()).allSatisfy(v -> {
            assertThat(v.conditions()).singleElement().satisfies(c -> {
                assertThat(c).containsEntry("key", "table");
                assertThat(c.toString()).doesNotContain("audit.records", "sales.archive");
            });
        });
        assertThat(result.variants()).extracting(v -> v.conditions().getFirst().get("choice"))
                .containsExactly(0, 1);
    }

    @Test
    void unknownAndUnsafeSubstitutionsRetainLiteralSqlAndNeverReachConditions() {
        var result = expand("""
                <script>SELECT * FROM literal_table JOIN ${table} t ON 1=1</script>
                """, Map.of("table", List.of("unsafe;SELECT * FROM leaked")));
        assertThat(result.reasons()).containsExactly("unknown_substitution");
        assertThat(result.variants()).singleElement().satisfies(v -> {
            assertThat(v.sql()).contains("FROM literal_table", MyBatisAnalysis.HOLE)
                    .doesNotContain("leaked", "unsafe");
            assertThat(v.unresolved()).isTrue();
            assertThat(v.conditions().toString()).doesNotContain("leaked", "unsafe;SELECT");
        });
    }

    @Test
    void distinguishesSafeBindUsesFromUnsupportedRawBindsAndForeach() {
        var safe = expand("""
                <script><bind name="p" value="_parameter.method()"/>
                SELECT * FROM orders WHERE id = #{p}</script>
                """);
        assertThat(safe.reasons()).isEmpty();
        assertThat(safe.variants()).extracting(v -> normalized(v.sql()))
                .containsExactly("SELECT * FROM orders WHERE id = ?");
        var unsafe = expand("""
                <script><bind name="t" value="_parameter.table"/>
                SELECT * FROM ${t}
                <foreach item="i" collection="parts" separator=" UNION ALL "> SELECT * FROM ${i}</foreach>
                </script>
                """, Map.of("t", List.of("profile_table")));
        assertThat(unsafe.reasons()).containsExactly("unknown_substitution", "unsupported_sql");
        assertThat(unsafe.variants()).singleElement().satisfies(v -> {
            assertThat(v.unresolved()).isTrue();
            assertThat(v.sql()).contains(MyBatisAnalysis.HOLE).doesNotContain("profile_table");
        });
    }

    @Test
    void boundsTerminalShapesBeforeDeduplication() {
        String script = "<script>SELECT 1" + "<if test=\"x\"> </if>".repeat(7) + "</script>";
        var result = expand(script);
        assertThat(result.reasons()).containsExactly("variant_limit");
        assertThat(result.variants()).hasSize(32).allSatisfy(v -> {
            assertThat(normalized(v.sql())).isEqualTo("SELECT 1");
            assertThat(v.conditions()).hasSize(7);
        });
    }

    @Test
    void processesIncludePropertiesBeforeParameterBindings(@TempDir Path project) throws Exception {
        var inputs = xml(project, "Mapper.xml", """
                <mapper namespace="demo.Mapper">
                  <select id="q">SELECT * FROM orders <include refid="predicate">
                    <property name="condition" value="WHERE id = #{id}"/>
                  </include></select>
                  <sql id="predicate">${condition}</sql>
                </mapper>
                """);
        var declaration = inputs.declarations().getFirst();
        var result = MyBatisShapeExpander.expand(declaration, "", inputs.fragments(), Map.of());
        assertThat(result.reasons()).isEmpty();
        assertThat(result.variants()).extracting(v -> normalized(v.sql()))
                .containsExactly("SELECT * FROM orders WHERE id = ?");
        assertThat(declaration.sourceSql()).doesNotContain("WHERE id");
        assertThat(result.variants().getFirst().conditions()).singleElement().satisfies(condition -> {
            assertThat(condition).containsEntry("kind", "include")
                    .containsEntry("includeKey", "demo.Mapper.predicate")
                    .containsEntry("fragmentPath", "src/main/resources/Mapper.xml")
                    .containsEntry("fragmentLineStart", 5)
                    .containsEntry("fragmentLineEnd", 5)
                    .containsEntry("lineStart", 2);
            assertThat(condition.toString()).doesNotContain("WHERE id");
        });
    }

    @Test
    void whereAndSetIgnoreTrimAttributesTheyDoNotSupport() {
        String script = """
                <script>UPDATE orders
                <set prefix="FAKE" suffix="BAD"> qty = #{q}, </set>
                <where prefix="NOT_WHERE" suffix="MORE" suffixOverrides="last">
                    AND id = #{id}
                </where></script>
                """;
        var result = expand(script);
        assertThat(result.reasons()).isEmpty();
        assertThat(result.variants()).extracting(v -> normalized(v.sql()))
                .containsExactly(render(script, Map.of()));
        assertThat(normalized(result.variants().getFirst().sql()))
                .isEqualTo("UPDATE orders SET qty = ? WHERE id = ?");
        assertThat(result.variants().getFirst().conditions()).isEmpty();
    }

    @Test
    void knownFalseAndOrderedOtherwiseDoNotRenderRejectedBodies() {
        String script = """
                <script>SELECT * FROM orders
                  <if test="false">JOIN ${unknown} ON 1=1</if>
                  <choose>
                    <when test="false">JOIN ${unknown} ON 1=1</when>
                    <otherwise>JOIN audit_log ON 1=1</otherwise>
                  </choose>
                </script>
                """;
        var result = expand(script);
        assertThat(result.reasons()).isEmpty();
        assertThat(result.variants()).singleElement().satisfies(variant -> {
            assertThat(normalized(variant.sql())).isEqualTo(render(script, Map.of()));
            assertThat(variant.sql()).contains("JOIN audit_log").doesNotContain(MyBatisAnalysis.HOLE);
            assertThat(variant.conditions()).extracting(condition -> condition.get("kind"))
                    .containsExactly("if", "when", "otherwise");
            assertThat(variant.conditions()).extracting(condition -> condition.get("outcome"))
                    .containsExactly(false, false, true);
            assertThat(variant.unresolved()).isFalse();
        });
    }

    @Test
    void maintainsBindingChoicesAcrossSeparateTextNodesWithoutLosingTokenAdjacency() {
        String script = """
                <script>SELECT * FROM ${schema}.orders
                  <if test="join">JOIN ${schema}.audit_log ON 1=1</if>
                </script>
                """;
        var result = expand(script, Map.of("schema", List.of("north", "south")));
        assertThat(result.reasons()).isEmpty();
        assertThat(result.variants()).extracting(v -> normalized(v.sql())).containsExactly(
                "SELECT * FROM north.orders JOIN north.audit_log ON 1=1",
                "SELECT * FROM north.orders",
                "SELECT * FROM south.orders JOIN south.audit_log ON 1=1",
                "SELECT * FROM south.orders");
        assertThat(result.variants()).allSatisfy(v -> {
            assertThat(v.conditions()).hasSize(2);
            assertThat(v.conditions().getFirst().get("key")).isEqualTo("schema");
            assertThat(v.conditions().get(1).get("kind")).isEqualTo("if");
            assertThat(v.conditions().toString()).doesNotContain("north", "south");
            assertThat(v.unresolved()).isFalse();
        });
    }

    @Test
    void propagatesUnknownRawFragmentsWhileKeepingNormalBoundParameters() {
        String script = """
                <script>SELECT * FROM orders WHERE id = #{id, jdbcType=INTEGER}
                  AND ${filter} AND tenant_id = #{tenant}
                </script>
                """;
        var result = expand(script);
        assertThat(result.reasons()).containsExactly("unknown_substitution");
        assertThat(result.variants()).singleElement().satisfies(v -> {
            assertThat(normalized(v.sql())).isEqualTo("SELECT * FROM orders WHERE id = ? AND "
                    + MyBatisAnalysis.HOLE + " AND tenant_id = ?");
            assertThat(v.unresolved()).isTrue();
            assertThat(v.conditions()).singleElement().satisfies(c -> {
                assertThat(c).containsEntry("detail", "unresolved_value");
                assertThat(c).containsEntry("path", JAVA_ORIGIN.path());
                assertThat(c).containsEntry("lineStart", JAVA_ORIGIN.startLine());
            });
        });
    }

    @Test
    void missingVendorFragmentDoesNotActivateAnUnrelatedNamedVariant(@TempDir Path project) throws Exception {
        var inputs = xml(project, "Mapper.xml", """
                <mapper namespace="demo.Mapper">
                  <select id="q">SELECT * FROM <include refid="table"/></select>
                  <sql id="table" databaseId="a">vendor_a_table</sql>
                </mapper>
                """);
        var declaration = inputs.declarations().getFirst();
        var a = MyBatisShapeExpander.expand(declaration, "a", inputs.fragments(), Map.of());
        var b = MyBatisShapeExpander.expand(declaration, "b", inputs.fragments(), Map.of());
        assertThat(a.reasons()).isEmpty();
        assertThat(a.variants()).extracting(v -> normalized(v.sql())).containsExactly("SELECT * FROM vendor_a_table");
        assertThat(b.reasons()).containsExactly("include_unresolved");
        assertThat(b.variants()).singleElement().satisfies(v -> {
            assertThat(normalized(v.sql())).isEqualTo("SELECT * FROM " + MyBatisAnalysis.HOLE);
            assertThat(v.unresolved()).isTrue();
            assertThat(v.conditions().getFirst()).containsEntry("detail", "missing");
        });
    }

    @Test
    void ambiguousSelectedFragmentCannotFallThroughToDefault(@TempDir Path project) throws Exception {
        xml(project, "Main.xml", """
                <mapper namespace="demo.Main">
                  <select id="q">SELECT * FROM <include refid="demo.Fragments.table"/></select>
                </mapper>
                """);
        xml(project, "Fragments1.xml", """
                <mapper namespace="demo.Fragments">
                  <sql id="table">default_table</sql>
                  <sql id="table" databaseId="a">first_a_table</sql>
                </mapper>
                """);
        var inputs = xml(project, "Fragments2.xml", """
                <mapper namespace="demo.Fragments">
                  <sql id="table" databaseId="a">second_a_table</sql>
                </mapper>
                """);
        var a = MyBatisShapeExpander.expand(inputs.declarations().getFirst(), "a", inputs.fragments(), Map.of());
        var b = MyBatisShapeExpander.expand(inputs.declarations().getFirst(), "b", inputs.fragments(), Map.of());
        assertThat(a.reasons()).containsExactly("include_unresolved");
        assertThat(a.variants().getFirst().conditions().getFirst())
                .containsEntry("detail", "ambiguous")
                .containsEntry("includeKey", "demo.Fragments.table")
                .containsEntry("candidatePaths",
                        List.of("src/main/resources/Fragments1.xml", "src/main/resources/Fragments2.xml"))
                .doesNotContainKey("candidatePathsTruncated");
        assertThat(a.variants().getFirst().sql()).doesNotContain("default_table", "first_a_table", "second_a_table");
        assertThat(b.reasons()).isEmpty();
        assertThat(b.variants()).extracting(v -> normalized(v.sql())).containsExactly("SELECT * FROM default_table");
    }

    @Test
    void duplicateIncludePropertiesFailAtTheCallSite(@TempDir Path project) throws Exception {
        var inputs = xml(project, "Mapper.xml", """
                <mapper namespace="demo.Mapper">
                  <select id="q">SELECT * FROM <include refid="table">
                    <property name="schema" value="one"/>
                    <property name="schema" value="two"/>
                  </include></select>
                  <sql id="table">${schema}.orders</sql>
                </mapper>
                """);
        var result = MyBatisShapeExpander.expand(inputs.declarations().getFirst(), "", inputs.fragments(), Map.of());
        assertThat(result.reasons()).containsExactly("include_unresolved");
        assertThat(result.variants()).singleElement().satisfies(variant -> {
            assertThat(variant.sql()).doesNotContain("one.orders", "two.orders");
            assertThat(variant.unresolved()).isTrue();
            assertThat(variant.conditions()).singleElement().satisfies(condition -> {
                assertThat(condition).containsEntry("detail", "unsafe_property");
                assertThat(condition).containsEntry("lineStart", 2);
                assertThat(condition).containsEntry("path", "src/main/resources/Mapper.xml");
            });
        });
    }

    @Test
    void unsupportedMapperNodeDoesNotRenderItsDescendants(@TempDir Path project) throws Exception {
        var inputs = xml(project, "Mapper.xml", """
                <mapper namespace="demo.Mapper">
                  <select id="q">SELECT * FROM base_table <custom>JOIN invented ON 1=1</custom></select>
                </mapper>
                """);
        var result = MyBatisShapeExpander.expand(inputs.declarations().getFirst(), "", inputs.fragments(), Map.of());
        assertThat(result.reasons()).containsExactly("unsupported_sql");
        assertThat(result.variants()).singleElement().satisfies(v -> {
            assertThat(v.unresolved()).isTrue();
            assertThat(v.sql()).contains("FROM base_table", MyBatisAnalysis.HOLE).doesNotContain("invented");
            assertThat(v.conditions().getFirst()).containsEntry("detail", "dynamic_element");
        });
    }

    @Test
    void keepsCompletedSiblingWhenUtf8BudgetRejectsLaterVariant() {
        String body = "é".repeat(270_000);
        var result = expand("<script>SELECT 1 <if test=\"first\">FROM first_table</if>"
                + "<choose><when test=\"second\"> </when><otherwise>" + body + "</otherwise></choose></script>");
        assertThat(result.reasons()).containsExactly("variant_limit");
        assertThat(result.variants()).singleElement().satisfies(v -> {
            assertThat(normalized(v.sql())).isEqualTo("SELECT 1 FROM first_table");
            assertThat(v.conditions()).extracting(c -> c.get("outcome")).containsExactly(true, true);
            assertThat(v.unresolved()).isFalse();
        });
    }

    @Test
    void separatesCdataNodesLikeMyBatisWithoutSplittingEntityDecodedText() {
        String script = "<script>SELECT 'x&amp;y' FROM base_table<![CDATA[table_alias]]></script>";
        var result = expand(script);
        assertThat(result.reasons()).isEmpty();
        assertThat(result.variants()).singleElement().satisfies(variant -> {
            assertThat(normalized(variant.sql())).isEqualTo(render(script, Map.of()));
            assertThat(variant.sql()).contains("'x&y'", "base_table table_alias")
                    .doesNotContain("base_tabletable_alias");
            assertThat(variant.conditions()).isEmpty();
        });
    }

    @Test
    void sharesDeterministicShapeBudgetAcrossDatabaseCases() {
        var node = MyBatisXmlInputs.script("<script>SELECT 1" + "<if test=\"x\"> </if>".repeat(4) + "</script>",
                JAVA_ORIGIN);
        var declaration = new MyBatisAnalysis.Declaration("demo.Mapper", "q", "select", "", "demo.Mapper",
                JAVA_ORIGIN, node, "", null, Map.of());
        var budget = new MyBatisShapeExpander.Budget();
        var first = MyBatisShapeExpander.expand(declaration, "", Map.of(), Map.of(), budget);
        var second = MyBatisShapeExpander.expand(declaration, "a", Map.of(), Map.of(), budget);
        var third = MyBatisShapeExpander.expand(declaration, "b", Map.of(), Map.of(), budget);
        assertThat(first.reasons()).isEmpty();
        assertThat(second.reasons()).isEmpty();
        assertThat(first.variants()).hasSize(16);
        assertThat(second.variants()).hasSize(16);
        assertThat(third.variants()).isEmpty();
        assertThat(third.reasons()).containsExactly("variant_limit");
    }

    @Test
    void reachableFragmentDatabasesExcludeUnrelatedSelectors(@TempDir Path project) throws Exception {
        var inputs = xml(project, "Mapper.xml", """
                <mapper namespace="demo.Mapper">
                  <select id="q">SELECT * FROM <include refid="family">
                    <property name="target" value="leaf"/>
                  </include><if test=" false "><include refid="unrelated"/></if></select>
                  <sql id="family"><include refid="${target}"/></sql>
                  <sql id="leaf">ordinary</sql>
                  <sql id="leaf" databaseId="named">vendor_table</sql>
                  <sql id="unrelated" databaseId="foreign">foreign_table</sql>
                </mapper>
                """);
        var fragments = MyBatisShapeExpander.indexFragments(inputs.fragments());
        var result = MyBatisShapeExpander.possibleFragmentDatabases(inputs.declarations(), fragments);
        assertThat(result.complete()).isTrue();
        assertThat(result.selectors()).containsExactly("named");
        var named = MyBatisShapeExpander.expand(inputs.declarations().getFirst(), "named", fragments, Map.of());
        assertThat(named.reasons()).isEmpty();
        assertThat(named.variants()).extracting(v -> normalized(v.sql())).containsExactly("SELECT * FROM vendor_table");
    }

    @Test
    void trimRetainsAdjacencyWhenItsChildrenHaveNoWhitespace() {
        String script = "<script><trim>SELECT * FROM base<if test=\"archive\">_archive</if></trim></script>";
        var result = expand(script);
        assertThat(result.reasons()).isEmpty();
        assertThat(result.variants()).extracting(v -> normalized(v.sql())).containsExactly(
                render(script, Map.of("archive", true)),
                render(script, Map.of("archive", false)));
        assertThat(result.variants()).extracting(v -> normalized(v.sql()))
                .containsExactly("SELECT * FROM base_archive", "SELECT * FROM base");
    }

    @Test
    void plainJavaPiecesKeepAdjacencyAndPermitTokensToCrossPieceBoundaries() {
        var second = new MyBatisAnalysis.Origin("demo/Mapper.java", 13, 13, EvidencePrecision.EXACT_LINE);
        var third = new MyBatisAnalysis.Origin("demo/Mapper.java", 14, 14, EvidencePrecision.EXACT_LINE);
        var nodes = List.of(
                new MyBatisAnalysis.Node("#text", "SELECT * FROM batch", Map.of(), List.of(), JAVA_ORIGIN),
                new MyBatisAnalysis.Node("#text", "3 WHERE id = #{", Map.of(), List.of(), second),
                new MyBatisAnalysis.Node("#text", "id} AND deleted = 0", Map.of(), List.of(), third));
        var group = new MyBatisAnalysis.Node("annotation_text",
                "SELECT * FROM batch3 WHERE id = #{id} AND deleted = 0", Map.of(), nodes, JAVA_ORIGIN);
        var declaration = new MyBatisAnalysis.Declaration("demo.Mapper", "q", "select", "", "demo.Mapper",
                JAVA_ORIGIN, group, group.text(), null, Map.of());
        var result = MyBatisShapeExpander.expand(declaration, "", List.of(), Map.of());
        assertThat(result.reasons()).isEmpty();
        assertThat(result.variants()).singleElement().satisfies(v -> {
            assertThat(v.sql()).isEqualTo("SELECT * FROM batch3 WHERE id = ? AND deleted = 0");
            assertThat(v.unresolved()).isFalse();
            assertThat(v.segments()).extracting(MyBatisAnalysis.Segment::origin).contains(second, third);
            int deleted = v.sql().indexOf("deleted");
            assertThat(v.originFor(deleted, deleted + "deleted".length(), JAVA_ORIGIN)).isEqualTo(third);
        });
    }

    private static MyBatisAnalysis.Inputs xml(Path project, String name, String text) throws Exception {
        Path resources = Files.createDirectories(project.resolve("src/main/resources"));
        Files.writeString(resources.resolve(name), text);
        return MyBatisXmlInputs.read(project, new ExtractionContext(null, null));
    }

    private MyBatisAnalysis.Expansion expand(String script) {
        return expand(script, Map.of());
    }

    private MyBatisAnalysis.Expansion expand(String script, Map<String, List<String>> values) {
        var root = MyBatisXmlInputs.script(script, JAVA_ORIGIN);
        assertThat(root).isNotNull();
        var declaration = new MyBatisAnalysis.Declaration("demo.Mapper", "q", "select", "", "demo.Mapper",
                JAVA_ORIGIN, root, script, null, Map.of());
        return MyBatisShapeExpander.expand(declaration, "", List.of(), values);
    }

    private static String render(String script, Map<String, ?> values) {
        var source = new XMLLanguageDriver().createSqlSource(new Configuration(), script, Map.class);
        return normalized(source.getBoundSql(values).getSql());
    }

    private static String normalized(String sql) {
        return sql.strip().replaceAll("\\s+", " ").replaceAll("\\s*([(),])\\s*", "$1");
    }
}
