package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class MyBatisAnnotationInputsTest {
    @TempDir Path project;

    @Test
    void discoversFullyQualifiedLiteralWithoutMapperMarkerOrJavaSourcePlugin() throws IOException {
        javaFile("p/Orders.java", """
                package p;
                interface Orders {
                  @org.apache.ibatis.annotations.Select("SELECT id FROM orders")
                  int load();
                }
                """);

        Run run = extract();
        Artifact statement = run.statement("p.Orders.load");
        assertThat(statement.evidence()).singleElement().satisfies(evidence -> {
            assertThat(evidence.sourcePath()).isEqualTo("src/main/java/p/Orders.java");
            assertThat(evidence.lineStart()).isEqualTo(3);
            assertThat(evidence.lineEnd()).isEqualTo(4);
        });
        assertThat(run.links()).extracting(Link::sourceId, Link::type, Link::targetId, Link::confidence)
                .containsExactly(tuple(id("p.Orders.load"), "reads", table("ORDERS"), Confidence.INFERRED));
        assertThat(run.artifacts()).extracting(Artifact::kind).doesNotContain("mybatis.mapper");
    }

    @Test
    void joinsArrayElementsWithOneSpaceAndKeepsBothTableRoles() throws IOException {
        javaFile("p/Export.java", """
                package p;
                import org.apache.ibatis.annotations.Insert;
                interface Export {
                  @Insert({"INSERT INTO export_queue", "SELECT id", "FROM orders"})
                  int export();
                }
                """);

        Run run = extract();
        assertThat(run.links()).extracting(Link::sourceId, Link::type, Link::targetId)
                .containsExactlyInAnyOrder(
                        tuple(id("p.Export.export"), "reads", table("ORDERS")),
                        tuple(id("p.Export.export"), "writes", table("EXPORT_QUEUE")));
        assertThat(run.statement("p.Export.export").fields())
                .containsEntry("sql", "INSERT INTO export_queue SELECT id FROM orders");
    }

    @Test
    void decodesTextBlockEscapesBeforeSqlAnalysis() throws IOException {
        javaFile("p/Read.java", """
                package p;
                import org.apache.ibatis.annotations.Select;
                interface Read {
                  @Select(\"\"\"
                      SELECT id
                      FROM\\stext_block_orders
                      \"\"\")
                  int load();
                }
                """);

        Run run = extract();
        assertThat(run.links()).extracting(Link::type, Link::targetId)
                .containsExactly(tuple("reads", table("TEXT_BLOCK_ORDERS")));
        assertThat(run.statement("p.Read.load").fields()).containsEntry("sql",
                "SELECT id\nFROM text_block_orders");
    }

    @Test
    void resolvesCrossFileConstantsInTheirOwnScopesAndPromotesPrimitiveAdditionFirst() throws IOException {
        javaFile("sql/Names.java", """
                package sql;
                public interface Names {
                  String ROOT = "SELECT id FROM batch";
                  String SQL = ROOT + (1 + 2L) + 'x' + true;
                }
                """);
        javaFile("p/Reader.java", """
                package p;
                import static sql.Names.SQL;
                import org.apache.ibatis.annotations.Select;
                interface Reader {
                  String ROOT = "SELECT id FROM phantom";
                  @Select(SQL) int load();
                }
                """);

        Run run = extract();
        assertThat(run.links()).extracting(Link::type, Link::targetId)
                .containsExactly(tuple("reads", table("BATCH3XTRUE")));
        assertThat(run.statement("p.Reader.load").fields())
                .containsEntry("sql", "SELECT id FROM batch3xtrue");
    }

    @Test
    void rendersAParameterSplitAcrossConcatenatedStringsAfterJoining() throws IOException {
        javaFile("p/Read.java", """
                package p;
                import org.apache.ibatis.annotations.Select;
                interface Read {
                  @Select("SELECT id FROM shipments WHERE id = #{" + "id}") int read();
                }
                """);

        Run run = extract();
        assertThat(run.links()).extracting(Link::type, Link::targetId, Link::confidence)
                .containsExactly(tuple("reads", table("SHIPMENTS"), Confidence.INFERRED));
        Artifact statement = run.statement("p.Read.read");
        assertThat(statement.fields()).containsEntry("sql", "SELECT id FROM shipments WHERE id = #{id}");
        assertThat(analysis(statement)).containsEntry("coverage", "COMPLETE");
    }

    @Test
    void samePackageAnnotationShadowsWildcardWhileExplicitImportWinsAcrossFiles() throws IOException {
        javaFile("p/Select.java", """
                package p;
                public @interface Select { String value(); }
                """);
        javaFile("p/Wildcard.java", """
                package p;
                import org.apache.ibatis.annotations.*;
                interface Wildcard {
                  @Select("SELECT * FROM shadowed") int shadowed();
                }
                """);
        javaFile("p/Explicit.java", """
                package p;
                import org.apache.ibatis.annotations.Select;
                interface Explicit {
                  @Select("SELECT * FROM explicit_binding") int proven();
                }
                """);

        Run run = extract();
        assertThat(run.statementIds()).containsExactly(id("p.Explicit.proven"));
        assertThat(run.links()).extracting(Link::type, Link::targetId)
                .containsExactly(tuple("reads", table("EXPLICIT_BINDING")));
    }

    @Test
    void nearerMemberAnnotationShadowsExplicitImportAndDoesNotHideQualifiedUse() throws IOException {
        javaFile("p/Mappers.java", """
                package p;
                import org.apache.ibatis.annotations.Select;
                interface Mappers {
                  @interface Select { String value(); }
                  interface Inner {
                    @Select("SELECT * FROM shadowed") int shadowed();
                    @org.apache.ibatis.annotations.Select("SELECT * FROM proof") int proven();
                  }
                }
                """);

        Run run = extract();
        assertThat(run.statementIds()).containsExactly(id("p.Mappers$Inner.proven"));
        assertThat(run.links()).extracting(Link::sourceId, Link::type, Link::targetId)
                .containsExactly(tuple(id("p.Mappers$Inner.proven"), "reads", table("PROOF")));
    }

    @Test
    void refusesUnknownWildcardTypeCompetitorButAcceptsExplicitBinding() throws IOException {
        javaFile("p/Wildcard.java", """
                package p;
                import org.apache.ibatis.annotations.*;
                import unindexed.types.*;
                interface Wildcard {
                  @Select("SELECT * FROM phantom") int unknown();
                }
                """);
        javaFile("p/Explicit.java", """
                package p;
                import org.apache.ibatis.annotations.Select;
                import unindexed.types.*;
                interface Explicit {
                  @Select("SELECT * FROM stable") int proven();
                }
                """);

        Run run = extract();
        assertThat(run.statementIds()).containsExactly(id("p.Explicit.proven"));
        assertThat(run.links()).extracting(Link::targetId).containsExactly(table("STABLE"));
        assertThat(run.diagnostics()).anySatisfy(diagnostic -> {
            assertThat(diagnostic.code()).isEqualTo("mybatis.source_unresolved");
            assertThat(diagnostic.sourceLocation()).isEqualTo("src/main/java/p/Wildcard.java");
            assertThat(diagnostic.details()).containsEntry("reason", "ambiguous_java_name");
        });
    }

    @Test
    void refusesUnknownStaticWildcardCompetitorAndHonorsSingleStaticImport() throws IOException {
        javaFile("sql/Names.java", """
                package sql;
                public interface Names { String QUERY = "SELECT * FROM stable"; }
                """);
        javaFile("p/Wildcard.java", """
                package p;
                import static sql.Names.*;
                import static unindexed.Values.*;
                import org.apache.ibatis.annotations.Select;
                interface Wildcard { @Select(QUERY) int unknown(); }
                """);
        javaFile("p/Explicit.java", """
                package p;
                import static sql.Names.QUERY;
                import static unindexed.Values.*;
                import org.apache.ibatis.annotations.Select;
                interface Explicit { @Select(QUERY) int proven(); }
                """);

        Run run = extract();
        assertThat(run.statementIds()).containsExactlyInAnyOrder(id("p.Wildcard.unknown"), id("p.Explicit.proven"));
        assertThat(run.links()).extracting(Link::sourceId, Link::targetId)
                .containsExactly(tuple(id("p.Explicit.proven"), table("STABLE")));
        assertThat(analysis(run.statement("p.Wildcard.unknown"))).containsEntry("coverage", "INCOMPLETE");
    }

    @Test
    void distinguishesEqualValuesInDifferentStaticWildcardDeclarations() throws IOException {
        javaFile("sql/Constants.java", """
                package sql;
                public interface Constants {
                  interface Left { String QUERY = "SELECT * FROM shared"; }
                  interface Right { String QUERY = "SELECT * FROM shared"; }
                }
                """);
        javaFile("p/Ambiguous.java", """
                package p;
                import static sql.Constants.Left.*;
                import static sql.Constants.Right.*;
                import org.apache.ibatis.annotations.Select;
                interface Ambiguous { @Select(QUERY) int ambiguous(); }
                """);

        Run run = extract();
        assertThat(analysis(run.statement("p.Ambiguous.ambiguous"))).containsEntry("coverage", "INCOMPLETE");
        assertThat(run.links()).isEmpty();
    }

    @Test
    void refusesNonconstantFieldWithoutTryingAnImportedConstant() throws IOException {
        javaFile("sql/Names.java", """
                package sql;
                public interface Names { String QUERY = "SELECT * FROM phantom"; }
                """);
        javaFile("p/Read.java", """
                package p;
                import static sql.Names.QUERY;
                import org.apache.ibatis.annotations.Select;
                interface Read {
                  String QUERY = System.getProperty("runtime");
                  @Select(QUERY) int load();
                }
                """);

        Run run = extract();
        assertThat(analysis(run.statement("p.Read.load"))).containsEntry("coverage", "INCOMPLETE");
        assertThat(run.links()).isEmpty();
        assertThat(run.diagnostics()).allSatisfy(diagnostic ->
                assertThat(diagnostic.details().toString()).doesNotContain("System.getProperty"));
    }

    @Test
    void nestedOverloadsShareOneBinaryIdentityAndSuppressTheirConflictedEdges() throws IOException {
        javaFile("p/Outer.java", """
                package p;
                import org.apache.ibatis.annotations.Select;
                interface Outer {
                  interface Inner {
                    @Select("SELECT * FROM first_overload") int find();
                    @Select("SELECT * FROM second_overload") int find(int id);
                    @Select("SELECT * FROM independent") int other();
                  }
                }
                """);

        Run run = extract();
        Artifact conflict = run.statement("p.Outer$Inner.find");
        assertThat(conflict.evidence()).extracting(evidence -> evidence.lineStart())
                .containsExactlyInAnyOrder(5, 6);
        assertThat(analysis(conflict)).containsEntry("coverage", "INCOMPLETE");
        assertThat(analysis(conflict).get("reasonCodes").toString()).contains("mapping_conflict");
        assertThat(run.links()).extracting(Link::sourceId, Link::targetId)
                .containsExactly(tuple(id("p.Outer$Inner.other"), table("INDEPENDENT")));
    }

    @Test
    void retainsExplicitProviderMetadataWithoutRunningProvider() throws IOException {
        javaFile("p/ProviderMapper.java", """
                package p;
                import org.apache.ibatis.annotations.SelectProvider;
                interface ProviderMapper {
                  String METHOD = "buildSql";
                  @SelectProvider(type = SqlProvider.class, method = METHOD)
                  int fromProvider();
                }
                class SqlProvider {
                  public static String buildSql() { throw new IllegalStateException(); }
                }
                """);

        Run run = extract();
        Map<String, Object> detail = analysis(run.statement("p.ProviderMapper.fromProvider"));
        assertThat(detail).containsEntry("coverage", "INCOMPLETE");
        assertThat(detail.get("reasonCodes").toString()).contains("provider_sql_unresolved");
        assertThat(detail).containsEntry("providerType", "p.SqlProvider").containsEntry("providerMethod", "buildSql");
        assertThat(run.links()).isEmpty();
    }

    @Test
    void customLanguageDriverMakesOnlyItsMethodIncomplete() throws IOException {
        javaFile("p/DriverMapper.java", """
                package p;
                import org.apache.ibatis.annotations.Lang;
                import org.apache.ibatis.annotations.Select;
                interface DriverMapper {
                  @Lang(CustomDriver.class)
                  @Select("SELECT * FROM undecided") int custom();
                  @Select("SELECT * FROM default_driver") int standard();
                }
                class CustomDriver {}
                """);

        Run run = extract();
        Map<String, Object> detail = analysis(run.statement("p.DriverMapper.custom"));
        assertThat(detail).containsEntry("coverage", "INCOMPLETE");
        assertThat(detail.get("reasonCodes").toString()).contains("unsupported_language_driver");
        assertThat(run.links()).extracting(Link::sourceId, Link::targetId)
                .containsExactly(tuple(id("p.DriverMapper.standard"), table("DEFAULT_DRIVER")));
    }

    private Run extract() {
        ProjectProfile profile = new ProjectProfile("test", project, List.of(), List.of(), Map.of(),
                List.of(), Map.of(), "default");
        MyBatisRetrievalPlugin plugin = new MyBatisRetrievalPlugin();
        ExtractionContext extraction = new ExtractionContext(profile, ignored -> null);
        List<Artifact> artifacts = plugin.artifactExtractors().getFirst().extract(project, extraction);
        LinkContext linking = new LinkContext(profile, ignored -> null, artifacts, LinkExtractionScope.PROJECT_WIDE);
        linking.setParseRunState(extraction.parseRunState());
        List<Link> links = plugin.linkExtractors().getFirst().extract(linking);
        List<Diagnostic> diagnostics = new ArrayList<>(extraction.diagnostics());
        diagnostics.addAll(linking.diagnostics());
        return new Run(artifacts, links, diagnostics);
    }

    private void javaFile(String file, String contents) throws IOException {
        Path target = project.resolve("src/main/java").resolve(file);
        Files.createDirectories(target.getParent());
        Files.writeString(target, contents);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> analysis(Artifact statement) {
        Object analysis = statement.fields().get("mybatis.analysis");
        assertThat(analysis).isInstanceOf(Map.class);
        return (Map<String, Object>) analysis;
    }

    private static String id(String statement) {
        return "mybatis.statement:" + statement;
    }

    private static String table(String name) {
        return "db.table:catalog=@missing;schema=@missing;table=u:" + name;
    }

    private record Run(List<Artifact> artifacts, List<Link> links, List<Diagnostic> diagnostics) {
        Artifact statement(String name) {
            assertThat(artifacts).extracting(Artifact::id).contains(id(name));
            return artifacts.stream().filter(artifact -> artifact.id().equals(id(name))).findFirst().orElseThrow();
        }

        List<String> statementIds() {
            return artifacts.stream().filter(artifact -> artifact.kind().equals("mybatis.statement"))
                    .map(Artifact::id).toList();
        }
    }
}
