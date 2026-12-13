package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Link;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.apache.ibatis.builder.BuilderException;
import org.apache.ibatis.executor.keygen.SelectKeyGenerator;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import static io.effective.retrieval.plugin.mybatis.MyBatisJava420Fixture.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

class MyBatisSelectKeyAnnotationTest {
    private static final String OWNER = "example.Mapper";
    private static final String INSERT_SQL = "INSERT INTO orders (id) VALUES (1)";
    private static final String ORDER_TABLE = "db.table:catalog=@missing;schema=@missing;table=u:ORDERS";
    private static final String KEY_TABLE = "db.table:catalog=@missing;schema=@missing;table=u:KEY_POOL";

    @Test
    void arrayKeyAddsAReadOnTheParentIdWithTheMyBatisBeforeOrder(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        fixture.java(OWNER, """
                package example;
                import org.apache.ibatis.annotations.Insert;
                import org.apache.ibatis.annotations.SelectKey;
                public interface Mapper {
                    @Insert("INSERT INTO orders (id) VALUES (1)")
                    @SelectKey(statement = {"SELECT token", "FROM key_pool"},
                        keyProperty = "id", resultType = int.class, before = true)
                    int add();
                }
                """);

        var compiled = fixture.compile();
        compiled.accepted();
        assertThat(render(compiled, OWNER, "add", null, Map.of()))
                .isEqualTo(new Rendered(INSERT_SQL, "SELECT token FROM key_pool", "BEFORE"));

        Run run = fixture.index();
        String id = statement(OWNER, "add");
        run.assertArtifacts(id, ORDER_TABLE, KEY_TABLE);
        var statement = run.artifact(id);
        assertThat(statement.fields()).containsEntry("sql", INSERT_SQL)
                .containsEntry("statementKind", "insert")
                .containsEntry("tables", List.of("key_pool", "orders"));
        assertCoverage(statement, "COMPLETE");
        assertThat(run.links()).extracting(Link::sourceId, Link::type, Link::targetId)
                .containsExactlyInAnyOrder(tuple(id, "reads", KEY_TABLE), tuple(id, "writes", ORDER_TABLE));
        assertPhase(link(run, id, "writes", ORDER_TABLE), Origin.line(OWNER, 5), null, "COMMON");
        assertPhase(link(run, id, "reads", KEY_TABLE), Origin.line(OWNER, 6), "BEFORE", "COMMON");
        assertThat(run.diagnostics()).isEmpty();
    }

    @Test
    void externalScriptOrderAndDatabaseConstantsKeepTheirOwnWitnesses(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        fixture.java("keys.Script", """
                package keys;
                public interface Script {
                    String SQL = "<script>SELECT token FROM key_pool WHERE id = #{id}</script>";
                }
                """);
        fixture.java("keys.Order", """
                package keys;
                public interface Order {
                    boolean BEFORE = false;
                }
                """);
        fixture.java("keys.Database", """
                package keys;
                public interface Database { String ID = "vendor"; }
                """);
        fixture.java(OWNER, """
                package example;
                import org.apache.ibatis.annotations.Update;
                import org.apache.ibatis.annotations.SelectKey;
                import org.apache.ibatis.mapping.StatementType;
                public interface Mapper {
                    @Update("UPDATE orders SET id = 2")
                    @SelectKey(statement = keys.Script.SQL, keyProperty = "id", resultType = int.class,
                        before = (keys.Order.BEFORE), databaseId = keys.Database.ID, statementType = StatementType.STATEMENT)
                    int revise();
                }
                """);

        var compiled = fixture.compile();
        compiled.accepted();
        assertThat(render(compiled, OWNER, "revise", "vendor", Map.of("id", 4)))
                .isEqualTo(new Rendered("UPDATE orders SET id = 2", "SELECT token FROM key_pool WHERE id = ?", "AFTER"));
        assertThat(render(compiled, OWNER, "revise", "other", Map.of()))
                .isEqualTo(new Rendered("UPDATE orders SET id = 2", null, null));

        String id = statement(OWNER, "revise");
        Run matching = fixture.index(Map.of("databaseId", "vendor"));
        matching.assertArtifacts(id, ORDER_TABLE, KEY_TABLE);
        assertCoverage(matching.artifact(id), "COMPLETE");
        assertThat(matching.links()).extracting(Link::sourceId, Link::type, Link::targetId)
                .containsExactlyInAnyOrder(tuple(id, "writes", ORDER_TABLE), tuple(id, "reads", KEY_TABLE));
        assertPhase(link(matching, id, "writes", ORDER_TABLE), Origin.line(OWNER, 6), null, "COMMON");
        var key = link(matching, id, "reads", KEY_TABLE);
        assertPhase(key, Origin.line("keys.Script", 3), "AFTER", "COMMON");
        assertThat(((Map<?, ?>) key.fields().get("mybatis.analysis")).get("sourceInputs"))
                .isEqualTo(List.of(source("keys.Database"), source("keys.Order")));
        assertThat(matching.diagnostics()).isEmpty();

        Run unmatched = fixture.index(Map.of("databaseId", "other"));
        assertMainOnly(unmatched, id, Origin.line(OWNER, 6), "COMMON");
        assertCoverage(unmatched.artifact(id), "COMPLETE");
        assertThat(unmatched.diagnostics()).isEmpty();

        Run excluded = fixture.index(Map.of("databaseId", "vendor"), List.of(source("keys.Script")));
        assertMainOnly(excluded, id, Origin.line(OWNER, 6), "UNKNOWN");
        assertCoverage(excluded.artifact(id), "INCOMPLETE", "java_sql_unresolved");
        assertReason(excluded, id, "java_sql_unresolved");
    }

    @Test
    void explicitContainerChoosesMatchingKeyThenDefaultAndKeepsUnknownChoicesConditional(@TempDir Path work)
            throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        fixture.java(OWNER, """
                package example;
                import org.apache.ibatis.annotations.Insert;
                import org.apache.ibatis.annotations.SelectKey;
                public interface Mapper {
                    @Insert("INSERT INTO orders (id) VALUES (1)")
                    @SelectKey.List({
                        @SelectKey(statement = "SELECT token FROM default_keys", keyProperty = "id",
                            resultType = int.class, before = true),
                        @SelectKey(statement = "SELECT token FROM vendor_keys", keyProperty = "id",
                            resultType = int.class, before = false, databaseId = "vendor")
                    })
                    int add();
                }
                """);

        var compiled = fixture.compile();
        compiled.accepted();
        assertThat(render(compiled, OWNER, "add", "vendor", Map.of()))
                .isEqualTo(new Rendered(INSERT_SQL, "SELECT token FROM vendor_keys", "AFTER"));
        assertThat(render(compiled, OWNER, "add", "unmatched", Map.of()))
                .isEqualTo(new Rendered(INSERT_SQL, "SELECT token FROM default_keys", "BEFORE"));
        assertThat(render(compiled, OWNER, "add", null, Map.of()))
                .isEqualTo(new Rendered(INSERT_SQL, "SELECT token FROM default_keys", "BEFORE"));

        String id = statement(OWNER, "add");
        String defaultKeys = table("DEFAULT_KEYS");
        String vendorKeys = table("VENDOR_KEYS");
        Run matching = fixture.index(Map.of("databaseId", "vendor"));
        matching.assertArtifacts(id, ORDER_TABLE, vendorKeys);
        assertCoverage(matching.artifact(id), "COMPLETE");
        assertPhase(link(matching, id, "reads", vendorKeys), Origin.line(OWNER, 9), "AFTER", "COMMON");
        assertThat(matching.links()).extracting(Link::type, Link::targetId)
                .containsExactlyInAnyOrder(tuple("writes", ORDER_TABLE), tuple("reads", vendorKeys));

        Run unmatched = fixture.index(Map.of("databaseId", "unmatched"));
        unmatched.assertArtifacts(id, ORDER_TABLE, defaultKeys);
        assertCoverage(unmatched.artifact(id), "COMPLETE");
        assertPhase(link(unmatched, id, "reads", defaultKeys), Origin.line(OWNER, 7), "BEFORE", "COMMON");

        Run unknown = fixture.index();
        unknown.assertArtifacts(id, ORDER_TABLE, defaultKeys, vendorKeys);
        assertCoverage(unknown.artifact(id), "COMPLETE");
        assertThat(unknown.links()).extracting(Link::type, Link::targetId).containsExactlyInAnyOrder(
                tuple("writes", ORDER_TABLE), tuple("reads", defaultKeys), tuple("reads", vendorKeys));
        assertPhase(link(unknown, id, "reads", defaultKeys), Origin.line(OWNER, 7), "BEFORE", "CONDITIONAL");
        assertPhase(link(unknown, id, "reads", vendorKeys), Origin.line(OWNER, 9), "AFTER", "CONDITIONAL");
        assertThat(unknown.diagnostics()).isEmpty();
    }

    @Test
    void duplicateSelectorsFailBeforeChoosingEvenForAnotherDatabase(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        fixture.java(OWNER, """
                package example;
                import org.apache.ibatis.annotations.Insert;
                import org.apache.ibatis.annotations.SelectKey;
                public interface Mapper {
                    @Insert("INSERT INTO orders (id) VALUES (1)")
                    @SelectKey(statement = "SELECT token FROM key_pool", keyProperty = "id", resultType = int.class,
                        before = true, databaseId = "duplicate")
                    @SelectKey(statement = "SELECT token FROM other_keys", keyProperty = "id", resultType = int.class,
                        before = false, databaseId = "duplicate")
                    int add();
                }
                """);
        var compiled = fixture.compile();
        compiled.accepted();
        assertThatThrownBy(() -> render(compiled, OWNER, "add", "unrelated", Map.of()))
                .isInstanceOf(BuilderException.class).hasMessageContaining("Detected conflicting annotations");

        String id = statement(OWNER, "add");
        Run run = fixture.index(Map.of("databaseId", "unrelated"));
        assertMainOnly(run, id, Origin.line(OWNER, 5), "UNKNOWN");
        assertCoverage(run.artifact(id), "INCOMPLETE", "key_mapping_conflict");
        assertReason(run, id, "key_mapping_conflict");
    }

    @Test
    void unresolvedSelectorPreventsSelectingOtherwiseValidDefault(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        fixture.java(OWNER, """
                package example;
                import org.apache.ibatis.annotations.Insert;
                import org.apache.ibatis.annotations.SelectKey;
                public interface Mapper {
                    @Insert("INSERT INTO orders (id) VALUES (1)")
                    @SelectKey(statement = "SELECT token FROM default_keys", keyProperty = "id", resultType = int.class,
                        before = true)
                    @SelectKey(statement = "SELECT token FROM vendor_keys", keyProperty = "id", resultType = int.class,
                        before = true, databaseId = true ? "vendor" : "other")
                    int add();
                }
                """);
        var compiled = fixture.compile();
        compiled.accepted();
        assertThat(render(compiled, OWNER, "add", "vendor", Map.of()).key()).isEqualTo("SELECT token FROM vendor_keys");

        String id = statement(OWNER, "add");
        Run run = fixture.index(Map.of("databaseId", "vendor"));
        assertMainOnly(run, id, Origin.line(OWNER, 5), "UNKNOWN");
        assertCoverage(run.artifact(id), "INCOMPLETE", "unresolved_key_database_id");
        assertReason(run, id, "unresolved_key_database_id");
    }

    static Stream<Arguments> unsupportedSelectedKeys() {
        String keySql = '"' + "SELECT token FROM key_pool" + '"';
        String otherSql = '"' + "SELECT token FROM other_keys" + '"';
        return Stream.of(
                Arguments.of("unresolved_key_order", keySql, "(true ? false : true)", ""),
                Arguments.of("java_sql_unresolved", "true ? " + keySql + " : " + otherSql, "true", ""),
                Arguments.of("unsupported_key_statement_type", keySql, "true", ", statementType = StatementType.CALLABLE"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("unsupportedSelectedKeys")
    void unsupportedSelectedKeyDoesNotEraseIndependentMainFacts(String reason, String sql, String before,
            String mode, @TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        fixture.java(OWNER, """
                package example;
                import org.apache.ibatis.annotations.Insert;
                import org.apache.ibatis.annotations.SelectKey;
                import org.apache.ibatis.mapping.StatementType;
                public interface Mapper {
                    @Insert("INSERT INTO orders (id) VALUES (1)")
                    @SelectKey(statement = %s, keyProperty = "id", resultType = int.class, before = %s%s)
                    int add();
                }
                """.formatted(sql, before, mode));
        var compiled = fixture.compile();
        compiled.accepted();
        assertThat(render(compiled, OWNER, "add", null, Map.of()).key()).isEqualTo("SELECT token FROM key_pool");

        String id = statement(OWNER, "add");
        Run run = fixture.index();
        assertMainOnly(run, id, Origin.line(OWNER, 6), "UNKNOWN");
        assertCoverage(run.artifact(id), "INCOMPLETE", reason);
        assertReason(run, id, reason);
    }

    @Test
    void statementTypeQualifierThatBindsToAValueIsNotAnEnumConstant(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        fixture.java(OWNER, """
                package example;
                import org.apache.ibatis.annotations.Insert;
                import org.apache.ibatis.annotations.SelectKey;
                import org.apache.ibatis.mapping.StatementType;
                public interface Mapper {
                    StatementType StatementType = org.apache.ibatis.mapping.StatementType.CALLABLE;
                    @Insert("INSERT INTO orders (id) VALUES (1)")
                    @SelectKey(statement = "SELECT token FROM decoy_keys", keyProperty = "id",
                        resultType = int.class, before = true, statementType = StatementType.PREPARED)
                    int add();
                    @Insert("INSERT INTO orders (id) VALUES (1)")
                    @SelectKey(statement = "SELECT token FROM key_pool", keyProperty = "id", resultType = int.class,
                        before = false, statementType = org.apache.ibatis.mapping.StatementType.PREPARED)
                    int control();
                }
                """);
        fixture.compile().rejected(new CompileError("compiler.err.enum.annotation.must.be.enum.constant", source(OWNER), 9));
        Run run = fixture.index();
        String id = statement(OWNER, "add");
        String control = statement(OWNER, "control");
        run.assertArtifacts(id, control, ORDER_TABLE, KEY_TABLE);
        assertCoverage(run.artifact(id), "INCOMPLETE", "unsupported_key_statement_type");
        assertReason(run, id, "unsupported_key_statement_type");
        assertCoverage(run.artifact(control), "COMPLETE");
        assertThat(run.links()).extracting(Link::sourceId, Link::type, Link::targetId).containsExactlyInAnyOrder(
                tuple(id, "writes", ORDER_TABLE), tuple(control, "writes", ORDER_TABLE), tuple(control, "reads", KEY_TABLE));
        assertPhase(link(run, control, "reads", KEY_TABLE), Origin.line(OWNER, 12), "AFTER", "COMMON");
    }

    @Test
    void customLanguageDriverCannotSupplySourceProvedKeySql(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        fixture.java("example.Custom", """
                package example;
                public class Custom extends org.apache.ibatis.scripting.xmltags.XMLLanguageDriver {}
                """);
        fixture.java(OWNER, """
                package example;
                import org.apache.ibatis.annotations.Insert;
                import org.apache.ibatis.annotations.Lang;
                import org.apache.ibatis.annotations.SelectKey;
                public interface Mapper {
                    @Lang(Custom.class)
                    @Insert("INSERT INTO orders (id) VALUES (1)")
                    @SelectKey(statement = "SELECT token FROM key_pool", keyProperty = "id", resultType = int.class,
                        before = true)
                    int add();
                }
                """);

        var compiled = fixture.compile();
        compiled.accepted();
        assertThat(render(compiled, OWNER, "add", null, Map.of()).key()).isEqualTo("SELECT token FROM key_pool");
        String id = statement(OWNER, "add");
        Run run = fixture.index();
        run.assertArtifacts(id);
        assertCoverage(run.artifact(id), "INCOMPLETE", "unsupported_language_driver");
        assertThat(run.links()).isEmpty();
        assertReason(run, id, "unsupported_language_driver");
    }

    @Test
    void providerParentKeepsProvenKeyWithoutInvokingProvider(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        fixture.java("example.Provider", """
                package example;
                public class Provider {
                    public static String insert() { throw new AssertionError("provider must not run"); }
                }
                """);
        fixture.java(OWNER, """
                package example;
                import org.apache.ibatis.annotations.InsertProvider;
                import org.apache.ibatis.annotations.SelectKey;
                public interface Mapper {
                    @InsertProvider(type = Provider.class, method = "insert")
                    @SelectKey(statement = "SELECT token FROM key_pool", keyProperty = "id", resultType = int.class,
                        before = true)
                    int add();
                }
                """);
        var compiled = fixture.compile();
        compiled.accepted();
        assertThat(render(compiled, OWNER, "add", null, Map.of(), false))
                .isEqualTo(new Rendered(null, "SELECT token FROM key_pool", "BEFORE"));

        String id = statement(OWNER, "add");
        Run run = fixture.index();
        run.assertArtifacts(id, KEY_TABLE);
        assertCoverage(run.artifact(id), "INCOMPLETE", "provider_sql_unresolved");
        assertThat(run.links()).extracting(Link::sourceId, Link::type, Link::targetId)
                .containsExactly(tuple(id, "reads", KEY_TABLE));
        assertPhase(link(run, id, "reads", KEY_TABLE), Origin.line(OWNER, 6), "BEFORE", "UNKNOWN");
        assertReason(run, id, "provider_sql_unresolved");
    }

    @Test
    void onlyAnnotationBuiltInsertOrUpdateCanOwnAnAnnotationKey(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        fixture.java(OWNER, """
                package example;
                import org.apache.ibatis.annotations.*;
                public interface Mapper {
                    @Select("SELECT token FROM read_control")
                    @SelectKey(statement = "SELECT token FROM ignored_read_key", keyProperty = "id", resultType = int.class,
                        before = true)
                    int read();
                    @Delete("DELETE FROM delete_control")
                    @SelectKey(statement = "SELECT token FROM ignored_delete_key", keyProperty = "id", resultType = int.class,
                        before = true)
                    int prune();
                    @SelectKey(statement = "SELECT token FROM ignored_unmapped_key", keyProperty = "id", resultType = int.class,
                        before = true)
                    int unmapped();
                    @SelectKey(statement = "SELECT token FROM ignored_xml_key", keyProperty = "id", resultType = int.class,
                        before = true)
                    int xmlOnly();
                    @Insert("INSERT INTO orders (id) VALUES (1)")
                    @SelectKey(statement = "SELECT token FROM key_pool", keyProperty = "id", resultType = int.class,
                        before = true)
                    int add();
                }
                """);
        Path xml = work.resolve("project/src/main/resources/Mapper.xml");
        Files.createDirectories(xml.getParent());
        Files.writeString(xml, """
                <mapper namespace="example.Mapper">
                  <insert id="xmlOnly">INSERT INTO xml_control (id) VALUES (1)</insert>
                </mapper>
                """);

        var compiled = fixture.compile();
        compiled.accepted();
        assertThat(render(compiled, OWNER, "read", null, Map.of()))
                .isEqualTo(new Rendered("SELECT token FROM read_control", null, null));
        assertThat(render(compiled, OWNER, "prune", null, Map.of()))
                .isEqualTo(new Rendered("DELETE FROM delete_control", null, null));

        String read = statement(OWNER, "read");
        String prune = statement(OWNER, "prune");
        String xmlOnly = statement(OWNER, "xmlOnly");
        String add = statement(OWNER, "add");
        Run run = fixture.index();
        run.assertArtifacts(read, prune, xmlOnly, add, "mybatis.mapper:example.Mapper", ORDER_TABLE, KEY_TABLE,
                table("READ_CONTROL"), table("DELETE_CONTROL"), table("XML_CONTROL"));
        assertThat(run.links()).extracting(Link::sourceId, Link::type, Link::targetId).containsExactlyInAnyOrder(
                tuple(read, "reads", table("READ_CONTROL")), tuple(prune, "writes", table("DELETE_CONTROL")),
                tuple(xmlOnly, "writes", table("XML_CONTROL")), tuple(add, "writes", ORDER_TABLE),
                tuple(add, "reads", KEY_TABLE));
        assertPhase(link(run, add, "reads", KEY_TABLE), Origin.line(OWNER, 19), "BEFORE", "COMMON");
        for (String id : List.of(read, prune, xmlOnly, add)) {
            assertCoverage(run.artifact(id), "COMPLETE");
        }
        assertThat(run.diagnostics()).isEmpty();
    }

    @Test
    void samePackageAnnotationShadowsSelectKeyButQualifiedControlStillWorks(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        fixture.java("example.SelectKey", """
                package example;
                import java.lang.annotation.Retention;
                import java.lang.annotation.RetentionPolicy;
                @Retention(RetentionPolicy.RUNTIME)
                public @interface SelectKey {
                    String[] statement(); String keyProperty(); Class<?> resultType(); boolean before();
                }
                """);
        fixture.java(OWNER, """
                package example;
                import org.apache.ibatis.annotations.*;
                public interface Mapper {
                    @Insert("INSERT INTO orders (id) VALUES (1)")
                    @SelectKey(statement = "SELECT token FROM decoy_keys", keyProperty = "id", resultType = int.class,
                        before = true)
                    int shadow();
                    @Insert("INSERT INTO orders (id) VALUES (1)")
                    @org.apache.ibatis.annotations.SelectKey(statement = "SELECT token FROM key_pool",
                        keyProperty = "id", resultType = int.class, before = false)
                    int control();
                }
                """);

        var compiled = fixture.compile();
        compiled.accepted();
        assertThat(render(compiled, OWNER, "shadow", null, Map.of())).isEqualTo(new Rendered(INSERT_SQL, null, null));
        assertThat(render(compiled, OWNER, "control", null, Map.of()))
                .isEqualTo(new Rendered(INSERT_SQL, "SELECT token FROM key_pool", "AFTER"));
        String shadow = statement(OWNER, "shadow");
        String control = statement(OWNER, "control");
        Run run = fixture.index();
        run.assertArtifacts(shadow, control, ORDER_TABLE, KEY_TABLE);
        assertThat(run.links()).extracting(Link::sourceId, Link::type, Link::targetId).containsExactlyInAnyOrder(
                tuple(shadow, "writes", ORDER_TABLE), tuple(control, "writes", ORDER_TABLE), tuple(control, "reads", KEY_TABLE));
        assertPhase(link(run, control, "reads", KEY_TABLE), Origin.line(OWNER, 9), "AFTER", "COMMON");
        assertCoverage(run.artifact(shadow), "COMPLETE");
        assertCoverage(run.artifact(control), "COMPLETE");
        assertThat(run.diagnostics()).isEmpty();
    }

    @Test
    void emptyContainerAndTableFreeIdentityDoNotCreatePhantomTables(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        fixture.java(OWNER, """
                package example;
                import org.apache.ibatis.annotations.Insert;
                import org.apache.ibatis.annotations.SelectKey;
                public interface Mapper {
                    @Insert("INSERT INTO orders (id) VALUES (1)")
                    @SelectKey.List({})
                    int empty();
                    @Insert("INSERT INTO orders (id) VALUES (1)")
                    @SelectKey(statement = "SELECT LAST_INSERT_ID()", keyProperty = "id", resultType = int.class, before = false)
                    int identity();
                    @Insert("INSERT INTO orders (id) VALUES (1)")
                    @SelectKey(statement = "SELECT token FROM key_pool", keyProperty = "id", resultType = int.class, before = true)
                    int control();
                }
                """);

        var compiled = fixture.compile();
        compiled.accepted();
        assertThat(render(compiled, OWNER, "empty", null, Map.of())).isEqualTo(new Rendered(INSERT_SQL, null, null));
        assertThat(render(compiled, OWNER, "identity", null, Map.of()))
                .isEqualTo(new Rendered(INSERT_SQL, "SELECT LAST_INSERT_ID()", "AFTER"));
        assertThat(render(compiled, OWNER, "control", null, Map.of()))
                .isEqualTo(new Rendered(INSERT_SQL, "SELECT token FROM key_pool", "BEFORE"));

        Run run = fixture.index();
        String empty = statement(OWNER, "empty");
        String identity = statement(OWNER, "identity");
        String control = statement(OWNER, "control");
        run.assertArtifacts(empty, identity, control, ORDER_TABLE, KEY_TABLE);
        assertThat(run.links()).extracting(Link::sourceId, Link::type, Link::targetId).containsExactlyInAnyOrder(
                tuple(empty, "writes", ORDER_TABLE), tuple(identity, "writes", ORDER_TABLE),
                tuple(control, "writes", ORDER_TABLE), tuple(control, "reads", KEY_TABLE));
        assertPhase(link(run, empty, "writes", ORDER_TABLE), Origin.line(OWNER, 5), null, "COMMON");
        assertPhase(link(run, identity, "writes", ORDER_TABLE), Origin.line(OWNER, 8), null, "COMMON");
        assertPhase(link(run, control, "reads", KEY_TABLE), Origin.line(OWNER, 12), "BEFORE", "COMMON");
        for (String id : List.of(empty, identity, control)) {
            assertCoverage(run.artifact(id), "COMPLETE");
        }
        assertThat(run.diagnostics()).isEmpty();
    }

    @Test
    void malformedContainerCannotSilentlyChooseItsOtherwiseValidKey(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        fixture.java(OWNER, """
                package example;
                import org.apache.ibatis.annotations.Insert;
                import org.apache.ibatis.annotations.Select;
                import org.apache.ibatis.annotations.SelectKey;
                public interface Mapper {
                    @Insert("INSERT INTO orders (id) VALUES (1)")
                    @SelectKey.List({
                        @SelectKey(statement = "SELECT token FROM key_pool", keyProperty = "id",
                            resultType = int.class, before = true),
                        @Select("SELECT token FROM not_a_key")
                    })
                    int add();
                }
                """);
        fixture.compile().rejected(new CompileError("compiler.err.prob.found.req", source(OWNER), 10));

        String id = statement(OWNER, "add");
        Run run = fixture.index();
        assertMainOnly(run, id, Origin.line(OWNER, 6), "UNKNOWN");
        assertCoverage(run.artifact(id), "INCOMPLETE", "unresolved_key_annotation");
        assertReason(run, id, "unresolved_key_annotation");
    }

    private static void assertMainOnly(Run run, String id, Origin origin, String applicability) {
        run.assertArtifacts(id, ORDER_TABLE);
        assertThat(run.links()).extracting(Link::sourceId, Link::type, Link::targetId)
                .containsExactly(tuple(id, "writes", ORDER_TABLE));
        assertPhase(link(run, id, "writes", ORDER_TABLE), origin, null, applicability);
    }

    private static void assertReason(Run run, String id, String reason) {
        assertThat(run.diagnostics()).anySatisfy(diagnostic -> {
            assertThat(diagnostic.affectedArtifactIds()).containsExactly(id);
            assertThat(diagnostic.details()).containsEntry("reason", reason);
        });
    }

    private static void assertPhase(Link link, Origin evidence, String keyOrder, String applicability) {
        var dependency = (Map<?, ?>) link.fields().get("mybatis.analysis");
        assertThat(dependency.get("applicability")).isEqualTo(applicability);
        var supports = (List<?>) dependency.get("support");
        assertThat(supports).singleElement().satisfies(item -> {
            var support = (Map<?, ?>) item;
            if (keyOrder == null) {
                assertThat(support.containsKey("keyOrder")).isFalse();
            } else {
                assertThat(support.get("keyOrder")).isEqualTo(keyOrder);
            }
            assertThat(support.get("provenance")).isEqualTo("JSQLPARSER");
            assertThat(support.get("confidence")).isEqualTo("INFERRED");
            assertThat(support.get("evidence")).isEqualTo(evidence.fields());
        });
        evidence.assertEvidence(link.evidence(), Confidence.INFERRED);
    }

    private static Rendered render(Compilation compilation, String owner, String method, String databaseId,
            Map<String, Object> parameters) throws Exception {
        return render(compilation, owner, method, databaseId, parameters, true);
    }

    private static Rendered render(Compilation compilation, String owner, String method, String databaseId,
            Map<String, Object> parameters, boolean renderMain) throws Exception {
        URL[] classes = {compilation.output().toUri().toURL()};
        try (var loader = new URLClassLoader(classes, MyBatisSelectKeyAnnotationTest.class.getClassLoader())) {
            var configuration = new Configuration();
            configuration.setDatabaseId(databaseId);
            configuration.addMapper(Class.forName(owner, false, loader));
            String id = owner + "." + method;
            var statement = configuration.getMappedStatement(id);
            String main = renderMain ? statement.getBoundSql(parameters).getSql() : null;
            String keyId = id + SelectKeyGenerator.SELECT_KEY_SUFFIX;
            if (!configuration.hasStatement(keyId, false)) {
                return new Rendered(main, null, null);
            }
            var generator = statement.getKeyGenerator();
            assertThat(generator).isInstanceOf(SelectKeyGenerator.class);
            var executeBefore = SelectKeyGenerator.class.getDeclaredField("executeBefore");
            assertThat(executeBefore.getType()).isEqualTo(boolean.class);
            executeBefore.setAccessible(true);
            var key = configuration.getMappedStatement(keyId);
            return new Rendered(main, key.getBoundSql(parameters).getSql(),
                    executeBefore.getBoolean(generator) ? "BEFORE" : "AFTER");
        }
    }

    private record Rendered(String main, String key, String order) {}
}
