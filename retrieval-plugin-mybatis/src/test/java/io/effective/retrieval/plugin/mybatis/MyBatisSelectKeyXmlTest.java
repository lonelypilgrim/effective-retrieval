package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.builder.BuilderException;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.executor.keygen.SelectKeyGenerator;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static io.effective.retrieval.plugin.mybatis.MyBatisSql420Fixture.analysis;
import static io.effective.retrieval.plugin.mybatis.MyBatisSql420Fixture.assertComplete;
import static io.effective.retrieval.plugin.mybatis.MyBatisSql420Fixture.dependency;
import static io.effective.retrieval.plugin.mybatis.MyBatisSql420Fixture.support;
import static io.effective.retrieval.plugin.mybatis.MyBatisSql420Fixture.table;
import static io.effective.retrieval.plugin.mybatis.MyBatisSql420Fixture.tableId;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

class MyBatisSelectKeyXmlTest {
    private static final String NS = "demo.Mapper";
    private static final String PATH = "src/main/resources/Mapper.xml";
    private static final String PARTS_PATH = "src/main/resources/Parts.xml";
    private static final String DTD = """
            <!DOCTYPE mapper PUBLIC "-//mybatis.org//DTD Mapper 3.0//EN" "http://mybatis.org/dtd/mybatis-3-mapper.dtd">
            """;

    @TempDir Path project;

    @Test
    void projectsDirectInsertAndUpdateKeysWithoutChangingParentSqlOrIds() throws Exception {
        Path mapper = mapper("""
                <insert id="save">
                  <selectKey keyProperty="id" resultType="long" order="BEFORE">
                    SELECT id FROM app.key_pool
                  </selectKey>
                  INSERT INTO app.orders(id) VALUES (#{id})
                </insert>
                <update id="refresh">
                  UPDATE app.orders SET id = #{id}
                  <selectKey keyProperty="id" resultType="long">
                    SELECT id FROM app.refresh_pool
                  </selectKey>
                </update>
                <select id="list">SELECT id FROM app.orders</select>
                """);
        var reference = reference(null, mapper);
        assertThat(sql(mapped(reference, "save"), Map.of())).isEqualTo("INSERT INTO app.orders(id) VALUES (?)");
        assertThat(sql(mapped(reference, "refresh"), Map.of())).isEqualTo("UPDATE app.orders SET id = ?");
        assertThat(sql(mapped(reference, "list"), Map.of())).isEqualTo("SELECT id FROM app.orders");
        assertReferenceKey(reference, "save", "SELECT id FROM app.key_pool", null, true);
        assertReferenceKey(reference, "refresh", "SELECT id FROM app.refresh_pool", null, false);

        var run = run(null);
        assertThat(run.directionalLinks()).extracting(Link::sourceId, Link::type, Link::targetId)
                .containsExactlyInAnyOrder(
                        tuple(id("save"), "writes", table("APP", "ORDERS")),
                        tuple(id("save"), "reads", table("APP", "KEY_POOL")),
                        tuple(id("refresh"), "writes", table("APP", "ORDERS")),
                        tuple(id("refresh"), "reads", table("APP", "REFRESH_POOL")),
                        tuple(id("list"), "reads", table("APP", "ORDERS")));
        assertThat(run.artifacts()).filteredOn(a -> a.kind().equals("mybatis.statement"))
                .extracting(Artifact::id).containsExactlyInAnyOrder(id("save"), id("refresh"), id("list"));
        assertThat(run.artifacts()).filteredOn(a -> a.kind().equals("db.table")).extracting(Artifact::id)
                .containsExactlyInAnyOrder(table("APP", "ORDERS"), table("APP", "KEY_POOL"), table("APP", "REFRESH_POOL"));
        assertThat(statement(run, "save").fields()).containsEntry("sqlType", "INSERT");
        assertThat(statement(run, "refresh").fields()).containsEntry("sqlType", "UPDATE");
        assertThat(String.valueOf(statement(run, "save").fields().get("sql"))).doesNotContain("app.key_pool");
        assertThat(String.valueOf(statement(run, "refresh").fields().get("sql"))).doesNotContain("app.refresh_pool");
        for (String method : List.of("save", "refresh", "list")) {
            assertComplete(statement(run, method));
        }
        assertKeySupport(link(run, "save", "KEY_POOL"), "BEFORE", PATH, 5);
        assertKeySupport(link(run, "refresh", "REFRESH_POOL"), "AFTER", PATH, 12);
        assertThat(support(link(run, "list", "ORDERS"))).singleElement()
                .satisfies(item -> assertThat(item).doesNotContainKey("keyOrder"));
        assertThat(run.diagnostics()).isEmpty();
    }

    @Test
    void selectsKeyInsideWinningParentWithDefaultFallbackAndCaseSensitiveSelectors() throws Exception {
        Path mapper = mapper("""
                <insert id="save">
                  <selectKey keyProperty="id" resultType="long">SELECT id FROM app.default_key</selectKey>
                  <selectKey keyProperty="id" resultType="long" databaseId="pg" order="BEFORE">
                    SELECT id FROM app.alt_key
                  </selectKey>
                  INSERT INTO app.orders(id) VALUES (#{id})
                </insert>
                <insert id="save" databaseId="pg">
                  <selectKey keyProperty="id" resultType="long" databaseId="pg" order="BEFORE" statementType="STATEMENT">
                    SELECT id FROM app.vendor_key
                  </selectKey>
                  INSERT INTO app.vendor_orders(id) VALUES (#{id})
                </insert>
                <update id="withoutDefault">
                  <selectKey keyProperty="id" resultType="long" databaseId="pg">SELECT id FROM app.vendor_only</selectKey>
                  UPDATE app.orders SET id = #{id}
                </update>
                """);
        var pgReference = reference("pg", mapper);
        assertThat(mapped(pgReference, "save").getDatabaseId()).isEqualTo("pg");
        assertThat(sql(mapped(pgReference, "save"), Map.of())).isEqualTo("INSERT INTO app.vendor_orders(id) VALUES (?)");
        assertReferenceKey(pgReference, "save", "SELECT id FROM app.vendor_key", "pg", true);
        assertThat(pgReference.getMappedStatement(NS + ".save" + SelectKeyGenerator.SELECT_KEY_SUFFIX)
                .getStatementType().name()).isEqualTo("STATEMENT");
        assertReferenceKey(pgReference, "withoutDefault", "SELECT id FROM app.vendor_only", "pg", false);

        var upperReference = reference("PG", mapper);
        assertThat(mapped(upperReference, "save").getDatabaseId()).isNull();
        assertReferenceKey(upperReference, "save", "SELECT id FROM app.default_key", null, false);
        assertThat(upperReference.hasStatement(NS + ".withoutDefault" + SelectKeyGenerator.SELECT_KEY_SUFFIX)).isFalse();
        assertThat(mapped(upperReference, "withoutDefault").getKeyGenerator()).isNotInstanceOf(SelectKeyGenerator.class);

        var pg = run("pg");
        assertRoles(pg, "save", List.of("VENDOR_KEY"), List.of("VENDOR_ORDERS"));
        assertRoles(pg, "withoutDefault", List.of("VENDOR_ONLY"), List.of("ORDERS"));
        assertComplete(statement(pg, "save"));
        assertThat(dependency(link(pg, "save", "VENDOR_KEY"))).containsEntry("applicability", "COMMON");

        var upper = run("PG");
        assertRoles(upper, "save", List.of("DEFAULT_KEY"), List.of("ORDERS"));
        assertRoles(upper, "withoutDefault", List.of(), List.of("ORDERS"));
        assertComplete(statement(upper, "withoutDefault"));
        assertThat(upper.diagnostics()).isEmpty();

        var unknown = run(null);
        assertRoles(unknown, "save", List.of("DEFAULT_KEY", "VENDOR_KEY"), List.of("ORDERS", "VENDOR_ORDERS"));
        assertRoles(unknown, "withoutDefault", List.of("VENDOR_ONLY"), List.of("ORDERS"));
        assertComplete(statement(unknown, "save"));
        assertComplete(statement(unknown, "withoutDefault"));
        for (String table : List.of("DEFAULT_KEY", "VENDOR_KEY", "ORDERS", "VENDOR_ORDERS")) {
            assertThat(dependency(link(unknown, "save", table))).containsEntry("applicability", "CONDITIONAL");
        }
        assertThat(dependency(link(unknown, "withoutDefault", "VENDOR_ONLY")))
                .containsEntry("applicability", "CONDITIONAL");
        assertThat(dependency(link(unknown, "withoutDefault", "ORDERS"))).containsEntry("applicability", "COMMON");
        assertThat(unknown.artifacts()).extracting(Artifact::id).doesNotContain(table("APP", "ALT_KEY"));
    }

    @Test
    void conflictsOnlyTheSelectedXmlKeySet() throws Exception {
        Path mapper = mapper("""
                <insert id="save">
                  <selectKey keyProperty="id" resultType="long">SELECT id FROM app.default_key</selectKey>
                  <selectKey keyProperty="id" resultType="long" databaseId="pg">SELECT id FROM app.first_pg</selectKey>
                  <selectKey keyProperty="id" resultType="long" databaseId="pg">SELECT id FROM app.second_pg</selectKey>
                  INSERT INTO app.orders(id) VALUES (#{id})
                </insert>
                """);
        assertReferenceKey(reference("other", mapper), "save", "SELECT id FROM app.default_key", null, false);
        assertThatThrownBy(() -> reference("pg", mapper)).isInstanceOf(BuilderException.class)
                .hasMessageContaining(NS + ".save" + SelectKeyGenerator.SELECT_KEY_SUFFIX);

        var conflict = run("pg");
        assertRoles(conflict, "save", List.of(), List.of("ORDERS"));
        assertIncomplete(conflict, "save", "key_mapping_conflict");
        assertThat(conflict.artifacts()).extracting(Artifact::id)
                .doesNotContain(table("APP", "FIRST_PG"), table("APP", "SECOND_PG"), table("APP", "DEFAULT_KEY"));
        var knownDefault = run("other");
        assertRoles(knownDefault, "save", List.of("DEFAULT_KEY"), List.of("ORDERS"));
        assertComplete(statement(knownDefault, "save"));
        assertThat(knownDefault.diagnostics()).isEmpty();

        var unknown = run(null);
        assertRoles(unknown, "save", List.of("DEFAULT_KEY"), List.of("ORDERS"));
        assertIncomplete(unknown, "save", "key_mapping_conflict");
        assertThat(dependency(link(unknown, "save", "DEFAULT_KEY"))).containsEntry("applicability", "UNKNOWN");
        assertThat(dependency(link(unknown, "save", "ORDERS"))).containsEntry("applicability", "UNKNOWN");
    }

    @ParameterizedTest
    @ValueSource(strings = {"${dialect}", ""})
    void unresolvedXmlKeySelectorNeverCompetesAsTheDefault(String selector) throws Exception {
        mapper("""
                <insert id="ambiguous">
                  <selectKey keyProperty="id" resultType="long">SELECT id FROM app.default_key</selectKey>
                  <selectKey keyProperty="id" resultType="long" databaseId="%s">SELECT id FROM app.maybe_key</selectKey>
                  INSERT INTO app.orders(id) VALUES (#{id})
                </insert>
                <insert id="proved">
                  <selectKey keyProperty="id" resultType="long" databaseId="pg">SELECT id FROM app.pg_key</selectKey>
                  INSERT INTO app.orders(id) VALUES (#{id})
                </insert>
                """.formatted(selector));
        var known = run("pg");
        assertRoles(known, "ambiguous", List.of(), List.of("ORDERS"));
        assertIncomplete(known, "ambiguous", "unresolved_key_database_id");
        assertRoles(known, "proved", List.of("PG_KEY"), List.of("ORDERS"));
        assertComplete(statement(known, "proved"));
        assertThat(known.artifacts()).extracting(Artifact::id)
                .doesNotContain(table("APP", "DEFAULT_KEY"), table("APP", "MAYBE_KEY"));
        var unknown = run(null);
        assertRoles(unknown, "ambiguous", List.of(), List.of("ORDERS"));
        assertIncomplete(unknown, "ambiguous", "unresolved_key_database_id");
        assertThat(unknown.diagnostics().toString()).doesNotContain("app.maybe_key", "${dialect}");
    }

    @ParameterizedTest
    @CsvSource(value = {
            "order='before'|unresolved_key_order",
            "order='${phase}'|unresolved_key_order",
            "order=''|unresolved_key_order",
            "statementType='CALLABLE'|unsupported_key_statement_type",
            "statementType='prepared'|unsupported_key_statement_type",
            "statementType='${executionMode}'|unsupported_key_statement_type",
            "statementType=''|unsupported_key_statement_type"
    }, delimiter = '|')
    void unsupportedOrderOrExecutionModeNeverAnalyzesThatKey(String attributes, String reason) throws Exception {
        mapper("""
                <insert id="invalid">
                  <selectKey keyProperty="id" resultType="long" %s>SELECT id FROM app.blocked_key</selectKey>
                  INSERT INTO app.orders(id) VALUES (#{id})
                </insert>
                <update id="proved">
                  <selectKey keyProperty="id" resultType="long" order="AFTER" statementType="PREPARED">
                    SELECT id FROM app.proved_key
                  </selectKey>
                  UPDATE app.orders SET id = #{id}
                </update>
                """.formatted(attributes));
        var run = run(null);
        assertRoles(run, "invalid", List.of(), List.of("ORDERS"));
        assertIncomplete(run, "invalid", reason);
        assertThat(run.artifacts()).extracting(Artifact::id).doesNotContain(table("APP", "BLOCKED_KEY"));
        assertRoles(run, "proved", List.of("PROVED_KEY"), List.of("ORDERS"));
        assertComplete(statement(run, "proved"));
        assertThat(support(link(run, "proved", "PROVED_KEY"))).singleElement()
                .satisfies(item -> assertThat(item).containsEntry("keyOrder", "AFTER"));
        assertThat(support(link(run, "invalid", "ORDERS"))).singleElement()
                .satisfies(item -> assertThat(item).doesNotContainKey("keyOrder"));
    }

    @Test
    void inheritsParentDriverAndTreatsStandaloneProcedureCallAsUnproved() throws Exception {
        mapper("""
                <insert id="custom" lang="demo.Custom">
                  <selectKey keyProperty="id" resultType="long">SELECT id FROM app.custom_key</selectKey>
                  INSERT INTO app.custom_orders(id) VALUES (#{id})
                </insert>
                <insert id="call" lang="xml">
                  <selectKey keyProperty="id" resultType="long">CALL app.get_next_id()</selectKey>
                  INSERT INTO app.orders(id) VALUES (#{id})
                </insert>
                <update id="proved" lang="org.apache.ibatis.scripting.xmltags.XMLLanguageDriver">
                  <selectKey keyProperty="id" resultType="long" order="BEFORE">SELECT id FROM app.proved_key</selectKey>
                  UPDATE app.orders SET id = #{id}
                </update>
                """);
        var run = run(null);
        assertRoles(run, "custom", List.of(), List.of());
        assertIncomplete(run, "custom", "unsupported_language_driver");
        assertRoles(run, "call", List.of(), List.of("ORDERS"));
        assertThat(analysis(statement(run, "call"))).containsEntry("coverage", "INCOMPLETE");
        assertRoles(run, "proved", List.of("PROVED_KEY"), List.of("ORDERS"));
        assertComplete(statement(run, "proved"));
        assertThat(run.artifacts()).extracting(Artifact::id)
                .doesNotContain(table("APP", "CUSTOM_ORDERS"), table("APP", "CUSTOM_KEY"), table("APP", "GET_NEXT_ID"));
        assertThat(run.diagnostics().toString()).doesNotContain("demo.Custom", "app.get_next_id()");
    }

    @Test
    void readsCrossFileIncludeAndPreservesBranchAndKeyOrigins() throws Exception {
        Path parts = write(PARTS_PATH, DTD + """
                <mapper namespace="demo.Parts">
                  <sql id="keyFrom">FROM ${schema}.key_pool k</sql>
                  <sql id="keyJoin">JOIN app.audit_pool a ON a.id = k.id</sql>
                </mapper>
                """);
        Path mapper = mapper("""
                <insert id="save">
                  <selectKey keyProperty="id" resultType="long" order="BEFORE">
                    SELECT k.id
                    <include refid="demo.Parts.keyFrom"><property name="schema" value="app"/></include>
                    <if test="audit"><include refid="demo.Parts.keyJoin"/></if>
                  </selectKey>
                  INSERT INTO app.orders(id) VALUES (#{id})
                </insert>
                """);
        var reference = reference(null, parts, mapper);
        var key = reference.getMappedStatement(NS + ".save" + SelectKeyGenerator.SELECT_KEY_SUFFIX);
        assertThat(sql(key, Map.of("audit", false))).isEqualTo("SELECT k.id FROM app.key_pool k");
        assertThat(sql(key, Map.of("audit", true))).isEqualTo(
                "SELECT k.id FROM app.key_pool k JOIN app.audit_pool a ON a.id = k.id");
        assertThat(sql(mapped(reference, "save"), Map.of("audit", true))).isEqualTo(
                "INSERT INTO app.orders(id) VALUES (?)");

        var run = run(null);
        assertRoles(run, "save", List.of("KEY_POOL", "AUDIT_POOL"), List.of("ORDERS"));
        assertComplete(statement(run, "save"));
        var keyPool = link(run, "save", "KEY_POOL");
        assertThat(dependency(keyPool)).containsEntry("applicability", "COMMON");
        assertThat(support(keyPool)).allSatisfy(item -> assertThat(item).containsEntry("keyOrder", "BEFORE"));
        assertThat(keyPool.evidence()).allSatisfy(item -> {
            assertThat(item.sourcePath()).isEqualTo(PARTS_PATH);
            assertThat(item.lineStart()).isEqualTo(3);
            assertThat(item.lineEnd()).isEqualTo(3);
        });
        var audit = link(run, "save", "AUDIT_POOL");
        assertThat(dependency(audit)).containsEntry("applicability", "CONDITIONAL");
        assertKeySupport(audit, "BEFORE", PARTS_PATH, 4);
        assertThat(support(audit).getFirst().toString()).doesNotContain("SELECT k.id", "JOIN app.audit_pool");
        assertThat(support(link(run, "save", "ORDERS"))).singleElement()
                .satisfies(item -> assertThat(item).doesNotContainKey("keyOrder"));
    }

    @Test
    void tablelessKeyAndUnqualifiedDualAreCompleteWhileQualifiedAndQuotedDualArePhysical() throws Exception {
        Path mapper = mapper("""
                <insert id="identity">
                  <selectKey keyProperty="id" resultType="long">SELECT LAST_INSERT_ID()</selectKey>
                  INSERT INTO app.orders(id) VALUES (#{id})
                </insert>
                <insert id="pseudo">
                  <selectKey keyProperty="id" resultType="long">SELECT seq.NEXTVAL FROM DUAL</selectKey>
                  INSERT INTO app.orders(id) VALUES (#{id})
                </insert>
                <insert id="qualified">
                  <selectKey keyProperty="id" resultType="long">SELECT seq.NEXTVAL FROM app.DUAL</selectKey>
                  INSERT INTO app.orders(id) VALUES (#{id})
                </insert>
                <insert id="quoted">
                  <selectKey keyProperty="id" resultType="long">SELECT seq.NEXTVAL FROM "Dual"</selectKey>
                  INSERT INTO app.orders(id) VALUES (#{id})
                </insert>
                """);
        var reference = reference(null, mapper);
        assertReferenceKey(reference, "identity", "SELECT LAST_INSERT_ID()", null, false);
        assertReferenceKey(reference, "pseudo", "SELECT seq.NEXTVAL FROM DUAL", null, false);
        assertReferenceKey(reference, "qualified", "SELECT seq.NEXTVAL FROM app.DUAL", null, false);
        assertReferenceKey(reference, "quoted", "SELECT seq.NEXTVAL FROM \"Dual\"", null, false);

        var run = run(null);
        assertRoles(run, "identity", List.of(), List.of("ORDERS"));
        assertRoles(run, "pseudo", List.of(), List.of("ORDERS"));
        assertRoles(run, "qualified", List.of("DUAL"), List.of("ORDERS"));
        assertThat(run.directionalLinks()).filteredOn(l -> l.sourceId().equals(id("quoted")))
                .extracting(Link::type, Link::targetId)
                .containsExactlyInAnyOrder(tuple("writes", table("APP", "ORDERS")),
                        tuple("reads", tableId("@missing", "@missing", "q:Dual")));
        assertThat(run.artifacts()).extracting(Artifact::id)
                .doesNotContain(tableId("@missing", "@missing", "u:DUAL"));
        for (String method : List.of("identity", "pseudo", "qualified", "quoted")) {
            assertComplete(statement(run, method));
        }
        assertThat(run.diagnostics()).isEmpty();
    }

    @Test
    void ignoresNestedAndWrongParentElementsWhileKeepingDirectInsertKey() throws Exception {
        write(PATH, """
                <mapper namespace="demo.Mapper">
                  <insert id="write">
                    <if test="true"><selectKey order="BEFORE">SELECT id FROM app.nested_key</selectKey></if>
                    <selectKey keyProperty="id" resultType="long">SELECT id FROM app.direct_key</selectKey>
                    INSERT INTO app.orders(id) VALUES (#{id})
                  </insert>
                  <select id="find">
                    <selectKey>SELECT id FROM app.read_key</selectKey>
                    SELECT id FROM app.orders
                  </select>
                  <delete id="remove">
                    <selectKey>SELECT id FROM app.delete_key</selectKey>
                    DELETE FROM app.orders WHERE id = #{id}
                  </delete>
                  <sql id="standalone">
                    <selectKey>SELECT id FROM app.fragment_key</selectKey>
                  </sql>
                </mapper>
                """);
        var run = run(null);
        assertRoles(run, "write", List.of("DIRECT_KEY"), List.of("ORDERS"));
        assertRoles(run, "find", List.of("ORDERS"), List.of());
        assertRoles(run, "remove", List.of(), List.of("ORDERS"));
        assertThat(run.artifacts()).filteredOn(a -> a.kind().equals("mybatis.statement"))
                .extracting(Artifact::id).containsExactlyInAnyOrder(id("write"), id("find"), id("remove"));
        assertThat(run.artifacts()).filteredOn(a -> a.kind().equals("db.table")).extracting(Artifact::id)
                .containsExactlyInAnyOrder(table("APP", "ORDERS"), table("APP", "DIRECT_KEY"));
        assertComplete(statement(run, "write"));
        assertComplete(statement(run, "find"));
        assertComplete(statement(run, "remove"));
    }

    @Test
    void preservesPositiveSideWhenTheOtherSqlPhaseCannotParse() throws Exception {
        mapper("""
                <insert id="badKey">
                  <selectKey keyProperty="id" resultType="long">SELECT FROM (</selectKey>
                  INSERT INTO app.orders(id) VALUES (#{id})
                </insert>
                <update id="badMain">
                  <selectKey keyProperty="id" resultType="long" order="BEFORE">SELECT id FROM app.key_pool</selectKey>
                  UPDATE (
                </update>
                """);
        var run = run(null);
        assertRoles(run, "badKey", List.of(), List.of("ORDERS"));
        assertRoles(run, "badMain", List.of("KEY_POOL"), List.of());
        assertThat(analysis(statement(run, "badKey"))).containsEntry("coverage", "INCOMPLETE");
        assertThat(analysis(statement(run, "badMain"))).containsEntry("coverage", "INCOMPLETE");
        assertThat(support(link(run, "badMain", "KEY_POOL"))).singleElement()
                .satisfies(item -> assertThat(item).containsEntry("keyOrder", "BEFORE"));
        assertThat(support(link(run, "badKey", "ORDERS"))).singleElement()
                .satisfies(item -> assertThat(item).doesNotContainKey("keyOrder"));
        assertThat(run.artifacts()).filteredOn(a -> a.kind().equals("db.table")).extracting(Artifact::id)
                .containsExactlyInAnyOrder(table("APP", "ORDERS"), table("APP", "KEY_POOL"));
    }

    @Test
    void runtimeSelectedTableLeavesOnlyTheKnownKeyAndMainRoles() throws Exception {
        Path source = mapper("""
                <insert id="save">
                  <selectKey keyProperty="id" resultType="long" order="BEFORE">
                    SELECT k.id FROM app.key_pool k JOIN ${runtimeTable} r ON r.id = k.id
                  </selectKey>
                  INSERT INTO app.orders(id) VALUES (#{id})
                </insert>
                """);
        var reference = reference(null, source);
        var key = reference.getMappedStatement(NS + ".save" + SelectKeyGenerator.SELECT_KEY_SUFFIX);
        assertThat(sql(key, Map.of("runtimeTable", "app.keys_east")))
                .isEqualTo("SELECT k.id FROM app.key_pool k JOIN app.keys_east r ON r.id = k.id");
        assertThat(sql(key, Map.of("runtimeTable", "app.keys_west")))
                .isEqualTo("SELECT k.id FROM app.key_pool k JOIN app.keys_west r ON r.id = k.id");
        assertThat(sql(mapped(reference, "save"), Map.of("id", 1))).isEqualTo("INSERT INTO app.orders(id) VALUES (?)");

        var analyzed = run(null);
        assertRoles(analyzed, "save", List.of("KEY_POOL"), List.of("ORDERS"));
        assertIncomplete(analyzed, "save", "unknown_substitution");
        assertThat(analyzed.artifacts()).filteredOn(a -> a.kind().equals("db.table")).extracting(Artifact::id)
                .containsExactlyInAnyOrder(table("APP", "KEY_POOL"), table("APP", "ORDERS"));
        var read = link(analyzed, "save", "KEY_POOL");
        assertThat(dependency(read)).containsEntry("applicability", "UNKNOWN");
        assertThat(support(read)).singleElement().satisfies(item ->
                assertThat(item).containsEntry("keyOrder", "BEFORE").containsEntry("provenance", "JSQLPARSER"));
        var write = link(analyzed, "save", "ORDERS");
        assertThat(dependency(write)).containsEntry("applicability", "UNKNOWN");
        assertThat(support(write)).singleElement().satisfies(item -> assertThat(item).doesNotContainKey("keyOrder"));
    }

    @Test
    void tooDeepSelectedKeyLeavesIndependentMapperStatementsVisible() throws Exception {
        String deepSql = "<if test=\"true\">".repeat(70) + "SELECT id FROM app.deep_key" + "</if>".repeat(70);
        Path source = mapper("""
                <insert id="save">
                  <selectKey keyProperty="id" resultType="long">
                    %s
                  </selectKey>
                  INSERT INTO app.orders(id) VALUES (#{id})
                </insert>
                <update id="refresh">
                  <selectKey keyProperty="id" resultType="long">
                    SELECT id FROM app.other_key
                  </selectKey>
                  UPDATE app.stock SET ready = 1
                </update>
                """.formatted(deepSql));
        var reference = reference(null, source);
        assertReferenceKey(reference, "save", "SELECT id FROM app.deep_key", null, false);
        assertReferenceKey(reference, "refresh", "SELECT id FROM app.other_key", null, false);

        var analyzed = run(null);
        assertRoles(analyzed, "save", List.of(), List.of("ORDERS"));
        assertIncomplete(analyzed, "save", "variant_limit");
        assertRoles(analyzed, "refresh", List.of("OTHER_KEY"), List.of("STOCK"));
        assertThat(analyzed.diagnostics()).extracting(d -> d.code()).doesNotContain("mybatis.xml_parse_failure");
    }

    private static void assertRoles(MyBatisLineage.Run run, String method, List<String> reads, List<String> writes) {
        assertThat(run.directionalLinks()).filteredOn(l -> l.sourceId().equals(id(method)))
                .filteredOn(l -> l.type().equals("reads")).extracting(Link::targetId)
                .containsExactlyInAnyOrderElementsOf(reads.stream().map(target -> table("APP", target)).toList());
        assertThat(run.directionalLinks()).filteredOn(l -> l.sourceId().equals(id(method)))
                .filteredOn(l -> l.type().equals("writes")).extracting(Link::targetId)
                .containsExactlyInAnyOrderElementsOf(writes.stream().map(target -> table("APP", target)).toList());
    }

    private static void assertIncomplete(MyBatisLineage.Run run, String method, String reason) {
        assertThat(analysis(statement(run, method))).containsEntry("coverage", "INCOMPLETE")
                .containsEntry("reasonCodes", List.of(reason));
        assertThat(run.diagnostics()).anySatisfy(diagnostic -> {
            assertThat(diagnostic.affectedArtifactIds()).containsExactly(id(method));
            assertThat(diagnostic.details()).containsEntry("reason", reason);
            assertThat(diagnostic.sourceLocation()).isEqualTo(PATH);
        });
    }

    private Path mapper(String body) throws Exception {
        return write(PATH, DTD + "<mapper namespace=\"" + NS + "\">\n" + body + "</mapper>\n");
    }

    private Path write(String path, String text) throws Exception {
        Path file = project.resolve(path);
        Files.createDirectories(file.getParent());
        return Files.writeString(file, text);
    }

    private static Configuration reference(String databaseId, Path... files) throws Exception {
        var reference = new Configuration();
        reference.setDatabaseId(databaseId);
        for (Path file : files) {
            try (var input = Files.newInputStream(file)) {
                new XMLMapperBuilder(input, reference, file.getFileName().toString(), reference.getSqlFragments()).parse();
            }
        }
        return reference;
    }

    private static void assertReferenceKey(Configuration reference, String method, String expectedSql,
                                           String databaseId, boolean before) throws Exception {
        var parent = mapped(reference, method);
        assertThat(parent.getKeyGenerator()).isInstanceOf(SelectKeyGenerator.class);
        var field = SelectKeyGenerator.class.getDeclaredField("executeBefore");
        assertThat(field.getType()).isEqualTo(boolean.class);
        assertThat(field.trySetAccessible()).as("MyBatis 3.5.19 executeBefore oracle").isTrue();
        assertThat(field.getBoolean(parent.getKeyGenerator())).isEqualTo(before);
        var key = reference.getMappedStatement(NS + "." + method + SelectKeyGenerator.SELECT_KEY_SUFFIX);
        assertThat(key.getDatabaseId()).isEqualTo(databaseId);
        assertThat(sql(key, Map.of())).isEqualTo(expectedSql);
    }

    private static MappedStatement mapped(Configuration reference, String method) {
        return reference.getMappedStatement(NS + "." + method);
    }

    private static String sql(MappedStatement statement, Map<String, Object> params) {
        return statement.getBoundSql(params).getSql().strip().replaceAll("\\s+", " ");
    }

    private MyBatisLineage.Run run(String databaseId) {
        Map<String, String> settings = databaseId == null ? Map.of() : Map.of("databaseId", databaseId);
        var profile = new ProjectProfile("test", project, List.of(), List.of(), Map.of("mybatis", settings),
                List.of(), Map.of(), "test");
        return MyBatisLineage.analyze(project, new ExtractionContext(profile, null));
    }

    private static String id(String method) {
        return "mybatis.statement:" + NS + "." + method;
    }

    private static Artifact statement(MyBatisLineage.Run run, String method) {
        return run.artifacts().stream().filter(a -> a.id().equals(id(method))).findFirst().orElseThrow();
    }

    private static Link link(MyBatisLineage.Run run, String method, String tableName) {
        return run.directionalLinks().stream().filter(l -> l.sourceId().equals(id(method)))
                .filter(l -> l.targetId().equals(table("APP", tableName))).findFirst().orElseThrow();
    }

    private static void assertKeySupport(Link link, String order, String path, int line) {
        assertThat(link.type()).isEqualTo("reads");
        assertThat(link.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(link.evidence()).singleElement().satisfies(e -> {
            assertThat(e.sourcePath()).isEqualTo(path);
            assertThat(e.lineStart()).isBetween(Math.max(1, line - 1), line);
            assertThat(e.lineEnd()).isBetween(line, line + 1);
        });
        assertThat(support(link)).singleElement().satisfies(item ->
                assertThat(item).containsEntry("keyOrder", order).containsEntry("provenance", "JSQLPARSER"));
    }
}
