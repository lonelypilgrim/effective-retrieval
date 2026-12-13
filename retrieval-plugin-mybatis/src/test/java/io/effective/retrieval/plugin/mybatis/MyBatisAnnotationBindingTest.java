package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.sdk.FileSelector;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class MyBatisAnnotationBindingTest {
    @TempDir Path root;

    @Test
    void preservesLiteralElementLinesAcrossJoiningAndTrimming() throws IOException {
        write("src/main/java/p/Array.java", """
                package p;
                import org.apache.ibatis.annotations.Select;
                interface Array {
                  @Select({
                    " ",
                    "  SELECT id",
                    "",
                    "FROM orders  "
                  }) int read();
                }
                """);

        var statement = only(read(defaultContext()));
        assertThat(statement.sourceSql()).isEqualTo("SELECT id  FROM orders");
        assertThat(statement.origin()).isEqualTo(new MyBatisAnalysis.Origin(
                "src/main/java/p/Array.java", 4, 9, EvidencePrecision.EXACT_RANGE));
        assertThat(statement.sql().children())
                .extracting(MyBatisAnalysis.Node::tag, MyBatisAnalysis.Node::text, node -> node.origin().startLine())
                .containsExactly(tuple("#text", "SELECT id ", 6), tuple("#text", " ", 7),
                        tuple("#text", "FROM orders", 8));
    }

    @Test
    void resolvesRepeatedAnnotationsAndTheExplicitContainer() throws IOException {
        write("src/main/java/p/Repeated.java", """
                package p;
                import org.apache.ibatis.annotations.Select;
                import static org.apache.ibatis.annotations.Select.List;
                interface Repeated {
                  @Select("SELECT * FROM base")
                  @Select(value = "SELECT * FROM postgres_only", databaseId = "pg")
                  int direct();

                  @List({
                    @Select(value = "SELECT * FROM mysql_only", databaseId = "mysql"),
                    @Select("SELECT * FROM fallback")
                  })
                  int container();
                }
                """);

        var statements = read(defaultContext());
        assertThat(statements).extracting(MyBatisAnalysis.Declaration::id, MyBatisAnalysis.Declaration::databaseId,
                MyBatisAnalysis.Declaration::sourceSql, MyBatisAnalysis.Declaration::unresolvedReason)
                .containsExactly(
                        tuple("mybatis.statement:p.Repeated.direct", "", "SELECT * FROM base", null),
                        tuple("mybatis.statement:p.Repeated.direct", "pg", "SELECT * FROM postgres_only", null),
                        tuple("mybatis.statement:p.Repeated.container", "mysql", "SELECT * FROM mysql_only", null),
                        tuple("mybatis.statement:p.Repeated.container", "", "SELECT * FROM fallback", null));
        assertThat(statements).extracting(statement -> statement.origin().startLine(),
                statement -> statement.origin().endLine())
                .containsExactly(tuple(5, 7), tuple(6, 7), tuple(10, 13), tuple(11, 13));
        assertThat(statements.get(2).sql().children()).singleElement()
                .satisfies(segment -> assertThat(segment.origin().startLine()).isEqualTo(10));
        assertThat(statements.get(3).sql().children()).singleElement()
                .satisfies(segment -> assertThat(segment.origin().startLine()).isEqualTo(11));
    }

    @Test
    void annotatesUnknownDatabaseSelectorWithoutTreatingItAsDefault() throws IOException {
        write("src/main/java/p/Selector.java", """
                package p;
                import org.apache.ibatis.annotations.Select;
                interface Selector {
                  String SELECTOR = "pg" + "16";
                  @Select(value = "SELECT * FROM base", databaseId = SELECTOR)
                  @Select(value = "SELECT * FROM possible_duplicate", databaseId = RuntimeSelector.DB)
                  int read();
                }
                """);

        var statements = read(defaultContext());
        assertThat(statements).extracting(MyBatisAnalysis.Declaration::databaseId,
                MyBatisAnalysis.Declaration::unresolvedReason)
                .containsExactly(tuple("pg16", null), tuple(null, "unresolved_database_id"));
        assertThat(statements.getLast().sql()).isNull();
        assertThat(statements.getLast().sourceSql()).isEmpty();
    }

    @Test
    void usesQualifiedConstantOwnerAndKeepsBothCanonicalAndBinaryNames() throws IOException {
        write("src/main/java/p/Outer.java", """
                package p;
                import org.apache.ibatis.annotations.Select;
                import other.Names;
                interface Outer {
                  interface Inner {
                    @Select(Names.SQL) int read();
                    @Select(p.Names.SQL) int local();
                  }
                }
                """);
        write("src/main/java/other/Names.java", """
                package other;
                public interface Names { String SQL = "SELECT * FROM imported"; }
                """);
        write("src/main/java/p/Names.java", """
                package p;
                interface Names { String SQL = "SELECT * FROM same_package"; }
                """);

        var statements = read(defaultContext());
        assertThat(statements).extracting(MyBatisAnalysis.Declaration::id, MyBatisAnalysis.Declaration::canonicalOwner,
                MyBatisAnalysis.Declaration::sourceSql)
                .containsExactly(tuple("mybatis.statement:p.Outer$Inner.read", "p.Outer.Inner", "SELECT * FROM imported"),
                        tuple("mybatis.statement:p.Outer$Inner.local", "p.Outer.Inner", "SELECT * FROM same_package"));
    }

    @Test
    void suppressesFactsWhenAValueShadowsTheTypePrefixOrTheConstantIsInaccessible() throws IOException {
        write("src/main/java/p/Read.java", """
                package p;
                import org.apache.ibatis.annotations.Select;
                import other.Names;
                interface Read {
                  Object Names = new Object();
                  @Select(Names.SQL) int shadowed();
                  @Select(other.Names.HIDDEN) int inaccessible();
                  @Select(other.Names.SQL) int known();
                }
                """);
        write("src/main/java/other/Names.java", """
                package other;
                public class Names {
                  public static final String SQL = "SELECT * FROM allowed";
                  private static final String HIDDEN = "SELECT * FROM private_source";
                }
                """);

        var statements = read(defaultContext());
        assertThat(statements).extracting(MyBatisAnalysis.Declaration::name, MyBatisAnalysis.Declaration::sourceSql,
                MyBatisAnalysis.Declaration::unresolvedReason)
                .containsExactly(tuple("shadowed", "", "java_sql_unresolved"),
                        tuple("inaccessible", "", "java_sql_unresolved"),
                        tuple("known", "SELECT * FROM allowed", null));
    }

    @Test
    void inheritsAProvenConstantButRefusesAmbiguousInheritedDeclarations() throws IOException {
        write("src/main/java/p/Read.java", """
                package p;
                import org.apache.ibatis.annotations.Select;
                interface Left { String SQL = "SELECT * FROM left_table"; }
                interface Right { String SQL = "SELECT * FROM right_table"; }
                interface Proven extends Left {
                  @Select(SQL) int read();
                }
                interface Ambiguous extends Left, Right {
                  @Select(SQL) int read();
                }
                interface Own extends Left, Right {
                  String SQL = "SELECT * FROM own_table";
                  @Select(SQL) int read();
                }
                """);

        var statements = read(defaultContext());
        assertThat(statements).extracting(MyBatisAnalysis.Declaration::namespace, MyBatisAnalysis.Declaration::sourceSql,
                MyBatisAnalysis.Declaration::unresolvedReason)
                .containsExactly(tuple("p.Proven", "SELECT * FROM left_table", null),
                        tuple("p.Ambiguous", "", "java_sql_unresolved"),
                        tuple("p.Own", "SELECT * FROM own_table", null));
    }

    @Test
    void refusesCyclesAndIllegalForwardReferencesWithoutPoisoningQualifiedReferences() throws IOException {
        write("src/main/java/p/Read.java", """
                package p;
                import org.apache.ibatis.annotations.Select;
                interface Read {
                  String CYCLE_A = Read.CYCLE_B;
                  String CYCLE_B = Read.CYCLE_A;
                  String EARLY = LATER;
                  String QUALIFIED = Read.LATER;
                  String LATER = "SELECT * FROM allowed";
                  @Select(CYCLE_A) int cycle();
                  @Select(EARLY) int forward();
                  @Select(QUALIFIED) int qualified();
                }
                """);

        var statements = read(defaultContext());
        assertThat(statements).extracting(MyBatisAnalysis.Declaration::name, MyBatisAnalysis.Declaration::sourceSql,
                MyBatisAnalysis.Declaration::unresolvedReason)
                .containsExactly(tuple("cycle", "", "java_sql_unresolved"),
                        tuple("forward", "", "java_sql_unresolved"),
                        tuple("qualified", "SELECT * FROM allowed", null));
    }

    @Test
    void boundsReferenceDepthBeforeDoingMoreWork() throws IOException {
        StringBuilder source = new StringBuilder("""
                package p;
                import org.apache.ibatis.annotations.Select;
                interface Read {
                  String A0 = "SELECT * FROM allowed";
                """);
        for (int index = 1; index <= 16; index++) {
            source.append("  String A").append(index).append(" = A").append(index - 1).append(";\n");
        }
        source.append("""
                  @Select(A15) int allowed();
                  @Select(A16) int tooDeep();
                }
                """);
        write("src/main/java/p/Read.java", source.toString());

        assertThat(read(defaultContext())).extracting(MyBatisAnalysis.Declaration::name,
                MyBatisAnalysis.Declaration::sourceSql, MyBatisAnalysis.Declaration::unresolvedReason)
                .containsExactly(tuple("allowed", "SELECT * FROM allowed", null),
                        tuple("tooDeep", "", "java_sql_unresolved"));
    }

    @Test
    void doesNotInterpretAnApplicationStringTypeAsJavaLangString() throws IOException {
        write("src/main/java/p/Read.java", """
                package p;
                import org.apache.ibatis.annotations.Select;
                interface Read {
                  String BAD = "SELECT * FROM unrelated";
                  java.lang.String GOOD = "SELECT * FROM correct";
                  @Select(BAD) int bad();
                  @Select(GOOD) int good();
                }
                class String {}
                """);

        assertThat(read(defaultContext())).extracting(MyBatisAnalysis.Declaration::name,
                MyBatisAnalysis.Declaration::sourceSql, MyBatisAnalysis.Declaration::unresolvedReason)
                .containsExactly(tuple("bad", "", "java_sql_unresolved"),
                        tuple("good", "SELECT * FROM correct", null));
    }

    @Test
    void preservesJavaNumericPromotionAndLeftAssociation() throws IOException {
        write("src/main/java/p/Read.java", """
                package p;
                import org.apache.ibatis.annotations.Select;
                interface Read {
                  @Select(1 + 2 + " then " + 1 + 2) int association();
                  @Select("values " + (2147483647 + 1) + ":" + (2147483647 + 1L)) int overflow();
                  @Select("values " + (0.1F + 0.2F) + ":" + ('A' + 1)) int floatingAndChar();
                  @Select("values " + -2147483648 + ":" + -9223372036854775808L) int minimums();
                  @Select("values " + (true + false)) int invalidPlus();
                }
                """);

        assertThat(read(defaultContext())).extracting(MyBatisAnalysis.Declaration::name,
                MyBatisAnalysis.Declaration::sourceSql, MyBatisAnalysis.Declaration::unresolvedReason)
                .containsExactly(tuple("association", "3 then 12", null),
                        tuple("overflow", "values -2147483648:2147483648", null),
                        tuple("floatingAndChar", "values 0.3:66", null),
                        tuple("minimums", "values -2147483648:-9223372036854775808", null),
                        tuple("invalidPlus", "", "java_sql_unresolved"));
    }

    @Test
    void appliesConfiguredRootsAndGlobalAndPluginFileAdmission(@TempDir Path outside) throws IOException {
        write("src/main/java/p/Fallback.java", mapper("Fallback", "fallback"));
        write("module/custom/p/Allowed.java", mapper("Allowed", "included"));
        write("module/custom/p/GlobalExcluded.java", mapper("GlobalExcluded", "global_excluded"));
        write("module/custom/p/PluginExcluded.java", mapper("PluginExcluded", "plugin_excluded"));
        write("module/test/p/TestMapper.java", mapper("TestMapper", "test_table"));
        write("module/generated/p/Generated.java", mapper("Generated", "generated_table"));
        Path escaped = outside.resolve("Escaped.java");
        Files.writeString(escaped, mapper("Escaped", "outside_root"));
        Files.createSymbolicLink(root.resolve("module/custom/p/Escaped.java"), escaped);
        Files.createSymbolicLink(root.resolve("escape-root"), outside);
        ExtractionContext context = context(Map.of(
                "java.source", List.of("module/custom", "escape-root"),
                "java.test", List.of("module/test"),
                "generated.source", List.of("module/generated")));
        context.setFileSelector(FileSelector.of(List.of(), List.of("**/GlobalExcluded.java")));
        context.setPluginFileSelector(FileSelector.of(List.of(), List.of("**/PluginExcluded.java")));

        var statements = read(context);
        assertThat(statements).extracting(MyBatisAnalysis.Declaration::namespace,
                statement -> statement.origin().path())
                .containsExactly(tuple("p.Allowed", "module/custom/p/Allowed.java"),
                        tuple("p.Generated", "module/generated/p/Generated.java"),
                        tuple("p.TestMapper", "module/test/p/TestMapper.java"));
        assertThat(context.diagnostics()).extracting(diagnostic -> diagnostic.details().get("path"))
                .contains("module/custom/p/Escaped.java");
    }

    @Test
    void keepsDistinctOriginsForDuplicateBinaryIdentityAcrossRoots() throws IOException {
        write("a/src/p/Repeat.java", mapper("Repeat", "first_origin"));
        write("b/src/p/Repeat.java", mapper("Repeat", "second_origin"));

        var statements = read(context(Map.of("java.source", List.of("b/src", "a/src"))));
        assertThat(statements).extracting(MyBatisAnalysis.Declaration::id, statement -> statement.origin().path())
                .containsExactly(tuple("mybatis.statement:p.Repeat.read", "a/src/p/Repeat.java"),
                        tuple("mybatis.statement:p.Repeat.read", "b/src/p/Repeat.java"));
        assertThat(statements).extracting(MyBatisAnalysis.Declaration::sourceSql)
                .containsExactly("SELECT * FROM first_origin", "SELECT * FROM second_origin");
    }

    @Test
    void lowersAnnotatedScriptsThroughTheSafeXmlIntake() throws IOException {
        write("src/main/java/p/Script.java", """
                package p;
                import org.apache.ibatis.annotations.Select;
                interface Script {
                  @Select({"<script>", "SELECT * FROM base", "<if test='audit'> JOIN audit ON audit.id = base.id </if>",
                          "</script>"}) int safe();
                  @Select("<script>&external;</script>") int unsafe();
                  @Select("<script>SELECT * FROM base") int malformed();
                }
                """);

        var statements = read(defaultContext());
        assertThat(statements).extracting(MyBatisAnalysis.Declaration::name, MyBatisAnalysis.Declaration::unresolvedReason)
                .containsExactly(tuple("safe", null), tuple("unsafe", "unsafe_annotation_script"),
                        tuple("malformed", "unsafe_annotation_script"));
        var script = statements.getFirst().sql();
        assertThat(script.tag()).isEqualTo("script");
        assertThat(script.children()).extracting(MyBatisAnalysis.Node::tag).containsExactly("#text", "if", "#text");
        assertThat(script.children().get(1).attributes()).containsEntry("test", "audit");
        assertThat(script.children().get(1).children()).singleElement()
                .satisfies(join -> assertThat(join.text()).contains("JOIN audit"));
        assertThat(statements.subList(1, 3)).allSatisfy(statement -> assertThat(statement.sql()).isNull());
    }

    @Test
    void explicitXmlDriverWorksAndAnUnrelatedLangAnnotationDoesNotOverrideIt() throws IOException {
        write("src/main/java/p/Read.java", """
                package p;
                import org.apache.ibatis.annotations.Select;
                import org.apache.ibatis.scripting.xmltags.XMLLanguageDriver;
                interface Read {
                  @org.apache.ibatis.annotations.Lang(XMLLanguageDriver.class)
                  @Select("SELECT * FROM xml_driver") int xmlDriver();
                  @Lang(Custom.class) @Select("SELECT * FROM unrelated_lang") int unrelated();
                }
                @interface Lang { Class<?> value(); }
                class Custom {}
                """);

        var statements = read(defaultContext());
        assertThat(statements).extracting(MyBatisAnalysis.Declaration::sourceSql,
                MyBatisAnalysis.Declaration::unresolvedReason)
                .containsExactly(tuple("SELECT * FROM xml_driver", null), tuple("SELECT * FROM unrelated_lang", null));
    }

    @Test
    void providerClassAliasesAreSourceBackedAndMissingMethodStaysUnspecified() throws IOException {
        write("src/main/java/p/Read.java", """
                package p;
                import org.apache.ibatis.annotations.DeleteProvider;
                import org.apache.ibatis.annotations.InsertProvider;
                import org.apache.ibatis.annotations.SelectProvider;
                import org.apache.ibatis.annotations.UpdateProvider;
                import external.Provider;
                interface Read {
                  @SelectProvider(Provider.class) int alias();
                  @InsertProvider(value=void.class, type=Local.class, method="makeSql") int typed();
                  @UpdateProvider(value=Local.class, type=Provider.class, method="explicit") int conflict();
                  @DeleteProvider int unspecified();
                  @DeleteProvider(unindexed.vendor.Qualified.class) int qualified();
                }
                class Local {}
                """);

        var statements = read(defaultContext());
        assertThat(statements).extracting(MyBatisAnalysis.Declaration::kind, MyBatisAnalysis.Declaration::provider)
                .containsExactly(tuple("select", Map.of("providerType", "external.Provider")),
                        tuple("insert", Map.of("providerType", "p.Local", "providerMethod", "makeSql")),
                        tuple("update", Map.of("providerMethod", "explicit")),
                        tuple("delete", Map.of()),
                        tuple("delete", Map.of("providerType", "unindexed.vendor.Qualified")));
        assertThat(statements).allSatisfy(statement -> {
            assertThat(statement.sql()).isNull();
            assertThat(statement.sourceSql()).isEmpty();
            assertThat(statement.unresolvedReason()).isEqualTo("provider_sql_unresolved");
        });
    }

    @Test
    void indexesOnlyDirectEligibleInterfaceMethods() throws IOException {
        write("src/main/java/p/Read.java", """
                package p;
                import org.apache.ibatis.annotations.Select;
                interface Parent {
                  @Select("SELECT * FROM base") int inherited();
                }
                interface Child extends Parent {
                  @Select("SELECT * FROM own") int direct();
                  @Select("SELECT * FROM ignored") default int noDefault() { return 1; }
                  @Select("SELECT * FROM ignored") private int noPrivate() { return 1; }
                }
                abstract class Other {
                  @Select("SELECT * FROM ignored") abstract int classMethod();
                }
                """);

        assertThat(read(defaultContext())).extracting(MyBatisAnalysis.Declaration::id,
                MyBatisAnalysis.Declaration::sourceSql)
                .containsExactly(tuple("mybatis.statement:p.Parent.inherited", "SELECT * FROM base"),
                        tuple("mybatis.statement:p.Child.direct", "SELECT * FROM own"));
    }

    @Test
    void recordsOnlyProvenSourceBackedShadowsForWithdrawal() throws IOException {
        write("src/main/java/p/Select.java", """
                package p;
                public @interface Select { String value(); }
                """);
        write("src/main/java/p/Mapper.java", """
                package p;
                import org.apache.ibatis.annotations.*;
                interface Mapper {
                  @Select("SELECT * FROM local_shadow") int formerlyMapped();
                  @org.apache.ibatis.annotations.Select("SELECT * FROM valid") int unaffected();
                }
                """);
        write("src/main/java/q/Mapper.java", """
                package q;
                import org.apache.ibatis.annotations.*;
                import unindexed.vendor.*;
                interface Mapper {
                  @Select("SELECT * FROM ambiguous") int unproven();
                }
                """);

        ExtractionContext context = defaultContext();
        assertThat(read(context)).extracting(MyBatisAnalysis.Declaration::id)
                .containsExactly("mybatis.statement:p.Mapper.unaffected");
        Map<String, java.util.Set<String>> shadows = context.parseRunState().get(MyBatisAnalysis.JAVA_SHADOWS);
        assertThat(shadows).isEqualTo(Map.of(
                "mybatis.statement:p.Mapper.formerlyMapped", java.util.Set.of("src/main/java/p/Select.java")));
        assertThat(context.diagnostics()).extracting(Diagnostic::code, Diagnostic::sourceLocation,
                diagnostic -> diagnostic.details().get("reason"))
                .containsExactly(tuple("mybatis.source_unresolved", "src/main/java/q/Mapper.java", "ambiguous_java_name"));
    }

    @Test
    void pointsAtTheDefiningConstantForItsPortionOfSql() throws IOException {
        write("src/main/java/p/Mapper.java", """
                package p;
                import org.apache.ibatis.annotations.Select;
                import sql.Tables;
                interface Mapper {
                  @Select("SELECT * FROM " + Tables.ORDERS) int read();
                  @Select(Tables.SCRIPT) int scripted();
                }
                """);
        write("src/main/java/sql/Tables.java", """
                package sql;
                public interface Tables {
                  String ORDERS = "orders";
                  String SCRIPT = "<script>SELECT * FROM orders</script>";
                }
                """);

        var statements = read(defaultContext());
        assertThat(statements).extracting(statement -> statement.origin().path())
                .containsExactly("src/main/java/p/Mapper.java", "src/main/java/p/Mapper.java");
        assertThat(statements.getFirst().sql().children()).extracting(MyBatisAnalysis.Node::text,
                node -> node.origin().path(), node -> node.origin().startLine())
                .containsExactly(tuple("SELECT * FROM ", "src/main/java/p/Mapper.java", 5),
                        tuple("orders", "src/main/java/sql/Tables.java", 3));
        assertThat(statements.getLast().sql().children()).singleElement().satisfies(node -> {
            assertThat(node.origin().path()).isEqualTo("src/main/java/sql/Tables.java");
            assertThat(node.origin().startLine()).isEqualTo(4);
        });
    }

    private List<MyBatisAnalysis.Declaration> read(ExtractionContext context) {
        return MyBatisAnnotationInputs.read(root, context);
    }

    private ExtractionContext defaultContext() {
        return context(Map.of());
    }

    private ExtractionContext context(Map<String, List<String>> roots) {
        return new ExtractionContext(new ProjectProfile("test", root, List.of(), List.of(),
                Map.of(), List.of(), roots, "default"), ignored -> null);
    }

    private static MyBatisAnalysis.Declaration only(List<MyBatisAnalysis.Declaration> declarations) {
        assertThat(declarations).hasSize(1);
        return declarations.getFirst();
    }

    private void write(String path, String content) throws IOException {
        Path file = root.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private static String mapper(String type, String table) {
        return """
                package p;
                import org.apache.ibatis.annotations.Select;
                interface %s {
                  @Select("SELECT * FROM %s") int read();
                }
                """.formatted(type, table);
    }
}
