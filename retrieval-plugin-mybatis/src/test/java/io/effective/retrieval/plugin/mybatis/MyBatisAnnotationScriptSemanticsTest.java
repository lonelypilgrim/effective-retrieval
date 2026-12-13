package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Link;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.apache.ibatis.builder.BuilderException;
import org.apache.ibatis.scripting.xmltags.XMLLanguageDriver;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import static io.effective.retrieval.plugin.mybatis.MyBatisJava420Fixture.assertCoverage;
import static io.effective.retrieval.plugin.mybatis.MyBatisJava420Fixture.detail;
import static io.effective.retrieval.plugin.mybatis.MyBatisJava420Fixture.statement;
import static io.effective.retrieval.plugin.mybatis.MyBatisJava420Fixture.table;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

class MyBatisAnnotationScriptSemanticsTest {
    private static final String OWNER = "p.Mapper";
    private static final String STATEMENT = statement(OWNER, "find");

    static Stream<Arguments> validScripts() {
        return Stream.of(
                Arguments.of("declared prefix on ignored arm", true,
                        "<script><choose><x:when xmlns:x='urn:probe' test='true'>SELECT id FROM phantom</x:when>"
                                + "<otherwise>SELECT id FROM live_table</otherwise></choose></script>",
                        "SELECT id FROM live_table", table("LIVE_TABLE")),
                Arguments.of("undeclared prefix on ignored arm", false,
                        "<script><choose><x:when test='true'>SELECT id FROM phantom</x:when>"
                                + "<otherwise>SELECT id FROM live_table</otherwise></choose></script>",
                        "SELECT id FROM live_table", table("LIVE_TABLE")),
                Arguments.of("unqualified arm before default execution", true,
                        "<script><choose><otherwise>SELECT id FROM phantom</otherwise>"
                                + "<if test='true'>SELECT id FROM live_table</if></choose></script>",
                        "SELECT id FROM live_table", table("LIVE_TABLE")),
                Arguments.of("ignored subtree and text", false,
                        "<script><choose>SELECT id FROM phantom"
                                + "<bind><bad/></bind><otherwise>SELECT id FROM live_table</otherwise></choose></script>",
                        "SELECT id FROM live_table", table("LIVE_TABLE")),
                Arguments.of("prefixed trim override", true,
                        "<script>SELECT id FROM <trim xmlns:x='urn:probe' x:prefixOverrides='audit.'>"
                                + "audit.live_table</trim></script>",
                        "SELECT id FROM audit.live_table", qualified("AUDIT", "LIVE_TABLE")),
                Arguments.of("only unqualified override applies", false,
                        "<script>SELECT id FROM <trim x:prefixOverrides='audit.' prefixOverrides='sales.'"
                                + " xmlns:x='urn:probe'>audit.live_table</trim></script>",
                        "SELECT id FROM audit.live_table", qualified("AUDIT", "LIVE_TABLE")),
                Arguments.of("otherwise outside choose", false,
                        "<script><otherwise>SELECT id FROM live_table</otherwise></script>",
                        "SELECT id FROM live_table", table("LIVE_TABLE")),
                Arguments.of("when outside choose", true,
                        "<script><when test='true'>SELECT id FROM live_table</when></script>",
                        "SELECT id FROM live_table", table("LIVE_TABLE")),
                Arguments.of("unqualified trim control", false,
                        "<script>SELECT id FROM <trim prefixOverrides='audit.'>audit.live_table</trim></script>",
                        "SELECT id FROM live_table", table("LIVE_TABLE")),
                Arguments.of("standalone bind handler ignores children", true,
                        "<script><bind name='bound' value='1'><unknown/></bind>SELECT id FROM live_table</script>",
                        "SELECT id FROM live_table", table("LIVE_TABLE")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("validScripts")
    void validScriptAgreesWithPinnedDriverAndEmitsOneSourcedRead(String label, boolean provider,
            String script, String sql, String target, @TempDir Path directory) throws Exception {
        assertThat(render(script)).isEqualTo(sql);

        var run = fixture(directory, provider, script).index();

        var artifact = run.artifact(STATEMENT);
        assertCoverage(artifact, "COMPLETE");
        assertThat(artifact.fields()).containsEntry("sql", script);
        assertThat(run.linksFrom(STATEMENT)).singleElement().satisfies(link -> {
            assertThat(link.targetId()).isEqualTo(target);
            assertThat(link.type()).isEqualTo("reads");
            assertThat(link.producer()).isEqualTo("mybatis");
            assertThat(link.confidence()).isEqualTo(Confidence.INFERRED);
            MyBatisJava420Fixture.Origin.line(provider ? "p.Provider" : OWNER, 4)
                    .assertEvidence(link.evidence(), Confidence.INFERRED);
            assertThat(((Map<?, ?>) link.fields().get("mybatis.analysis")).get("applicability")).isEqualTo("COMMON");
        });
        assertThat(run.artifacts()).filteredOn(a -> a.kind().equals("db.table"))
                .extracting(a -> a.id()).containsExactly(target);
        assertThat(run.diagnostics()).isEmpty();
    }

    static Stream<Arguments> rejectedScripts() {
        return Stream.of(
                Arguments.of(true, "Unknown element <include>",
                        "SELECT id FROM live_table <include refid='p.Fragments.part'/>"),
                Arguments.of(false, "Unknown element <selectKey>",
                        "SELECT id FROM live_table <selectKey>SELECT id FROM phantom</selectKey>"),
                Arguments.of(true, "Unknown element <select>",
                        "<select>SELECT id FROM phantom</select>"),
                Arguments.of(false, "Unknown element <x:if>",
                        "SELECT id FROM live_table <x:if xmlns:x='urn:probe' test='false'/>"),
                Arguments.of(true, "Unknown element <bad>",
                        "SELECT id FROM live_table <if test='false'><bad/></if>"),
                Arguments.of(false, "Too many default",
                        "<choose><otherwise>SELECT id FROM live_table</otherwise>"
                                + "<otherwise>SELECT id FROM phantom</otherwise></choose>"));
    }

    @ParameterizedTest
    @MethodSource("rejectedScripts")
    void driverRejectionSuppressesAllRolesIncludingSqlBeforeBadNode(boolean provider, String error,
            String body, @TempDir Path directory) throws Exception {
        String script = "<script>" + body + "</script>";
        assertThatThrownBy(() -> render(script)).isInstanceOf(BuilderException.class).hasMessageContaining(error);
        var fixture = fixture(directory, provider, script);
        writeXml(directory, """
                <mapper namespace="p.Fragments"><sql id="part">WHERE id = 1</sql></mapper>
                """);

        var run = fixture.index();

        assertCoverage(run.artifact(STATEMENT), "INCOMPLETE", "unsafe_annotation_script");
        assertThat(run.linksFrom(STATEMENT)).isEmpty();
        assertThat(run.artifacts()).noneMatch(artifact -> artifact.kind().equals("db.table"));
        run.assertDiagnostics("mybatis.dynamic_sql_unresolved", STATEMENT, MyBatisJava420Fixture.source(OWNER),
                "unsafe_annotation_script");
    }

    @Test
    void prefixedRequiredAttributeNeverSuppliesTheTestExpression(@TempDir Path directory) throws Exception {
        String script = "<script>SELECT id FROM base_table <if xmlns:x='urn:probe' x:test='false'>"
                + "JOIN phantom ON 1=1</if></script>";
        var sql = new XMLLanguageDriver().createSqlSource(new Configuration(), script, Map.class);
        assertThatThrownBy(() -> sql.getBoundSql(Map.of())).isInstanceOf(RuntimeException.class);

        var run = fixture(directory, false, script).index();

        assertThat(detail(run.artifact(STATEMENT)).get("coverage")).isEqualTo("INCOMPLETE");
        assertThat(run.linksFrom(STATEMENT)).noneMatch(link -> link.targetId().equals(table("PHANTOM")));
    }

    @Test
    void rejectedProviderMainKeepsIndependentAnnotationKeyAndXmlMapper(@TempDir Path directory) throws Exception {
        var fixture = new MyBatisJava420Fixture(directory);
        fixture.java(OWNER, """
                package p;
                import org.apache.ibatis.annotations.*;
                public interface Mapper {
                    @InsertProvider(type=Provider.class, method="find")
                    @SelectKey(statement="SELECT id FROM key_table", keyProperty="id", before=true, resultType=int.class)
                    int find();
                }
                """);
        fixture.java("p.Provider", """
                package p;
                public class Provider {
                    public static String find() {
                        return "<script>INSERT INTO bad_write(id) VALUES(1)<selectKey>SELECT 1</selectKey></script>";
                    }
                }
                """);
        writeXml(directory, """
                <mapper namespace="p.Xml">
                  <sql id="target">xml_target</sql>
                  <insert id="add">
                    <selectKey keyProperty="id" resultType="int" order="BEFORE">SELECT id FROM xml_keys</selectKey>
                    INSERT INTO <include refid="target"/> (id) VALUES (#{id})
                  </insert>
                </mapper>
                """);

        var run = fixture.index();

        assertCoverage(run.artifact(STATEMENT), "INCOMPLETE", "unsafe_annotation_script");
        assertThat(run.linksFrom(STATEMENT)).singleElement().satisfies(link -> {
            assertThat(link.targetId()).isEqualTo(table("KEY_TABLE"));
            assertThat(link.type()).isEqualTo("reads");
            var analysis = (Map<?, ?>) link.fields().get("mybatis.analysis");
            assertThat((List<?>) analysis.get("support")).singleElement().satisfies(sample ->
                    assertThat(((Map<?, ?>) sample).get("keyOrder")).isEqualTo("BEFORE"));
            MyBatisJava420Fixture.Origin.line(OWNER, 5).assertEvidence(link.evidence(), Confidence.INFERRED);
        });
        String xml = statement("p.Xml", "add");
        assertCoverage(run.artifact(xml), "COMPLETE");
        assertThat(run.linksFrom(xml)).extracting(Link::type, Link::targetId).containsExactlyInAnyOrder(
                tuple("writes", table("XML_TARGET")), tuple("reads", table("XML_KEYS")));
    }

    @Test
    void rejectedAnnotationKeyKeepsIndependentMainWrite(@TempDir Path directory) throws Exception {
        var fixture = new MyBatisJava420Fixture(directory);
        fixture.java(OWNER, """
                package p;
                import org.apache.ibatis.annotations.*;
                public interface Mapper {
                    @Insert("INSERT INTO target(id) VALUES (1)")
                    @SelectKey(statement="<script>SELECT id FROM phantom <select/></script>",
                        keyProperty="id", before=false, resultType=int.class)
                    int find();
                }
                """);

        var run = fixture.index();

        assertCoverage(run.artifact(STATEMENT), "INCOMPLETE", "unsafe_annotation_script");
        assertThat(run.linksFrom(STATEMENT)).extracting(Link::type, Link::targetId)
                .containsExactly(tuple("writes", table("TARGET")));
        assertThat(run.artifacts()).noneMatch(artifact -> artifact.id().equals(table("PHANTOM")));
    }

    private static MyBatisJava420Fixture fixture(Path directory, boolean provider, String script) throws IOException {
        var fixture = new MyBatisJava420Fixture(directory);
        String annotation = provider ? "@SelectProvider(type=Provider.class, method=\"find\")"
                : "@Select(\"" + script + "\")";
        fixture.java(OWNER, """
                package p;
                import org.apache.ibatis.annotations.*;
                public interface Mapper {
                    %s
                    int find();
                }
                """.formatted(annotation));
        if (provider) {
            fixture.java("p.Provider", """
                    package p;
                    public class Provider {
                        public static String find() {
                            return "%s";
                        }
                    }
                    """.formatted(script));
        }
        return fixture;
    }

    private static String render(String script) {
        return new XMLLanguageDriver().createSqlSource(new Configuration(), script, Map.class)
                .getBoundSql(Map.of()).getSql().strip().replaceAll("\\s+", " ");
    }

    private static void writeXml(Path directory, String xml) throws IOException {
        Path resources = Files.createDirectories(directory.resolve("project/src/main/resources"));
        Files.writeString(resources.resolve("Mapper.xml"), xml);
    }

    private static String qualified(String schema, String name) {
        return "db.table:catalog=@missing;schema=u:" + schema + ";table=u:" + name;
    }
}
