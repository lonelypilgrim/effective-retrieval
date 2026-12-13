package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import java.lang.classfile.AnnotationValue;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.effective.retrieval.plugin.mybatis.MyBatisJava420Fixture.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class MyBatisJava420NamespaceTest {
    @Test
    void inheritedMemberTypesShadowBothExplicitImportsAtTheirUses(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        fixture.java("api.Base", """
                package api;
                import java.lang.annotation.Retention;
                import java.lang.annotation.RetentionPolicy;
                public interface Base {
                    @Retention(RetentionPolicy.RUNTIME)
                    @interface Select { String value(); }
                    interface Queries {
                        String SQL = "SELECT * FROM inherited_query_type";
                    }
                }
                """);
        fixture.java("bridge.Middle", """
                package bridge;
                public interface Middle extends api.Base {}
                """);
        fixture.java("other.Queries", """
                package other;
                public interface Queries { String SQL = "SELECT * FROM explicit_import_decoy"; }
                """);
        fixture.java("mapper.Reader", """
                package mapper;
                import org.apache.ibatis.annotations.Select;
                import other.Queries;
                interface Reader extends bridge.Middle {
                    @Select("SELECT * FROM custom_annotation_decoy") int unrelated();
                    @org.apache.ibatis.annotations.Select(Queries.SQL) int read();
                }
                """);

        String sql = "SELECT * FROM inherited_query_type";
        var compiled = fixture.compile();
        compiled.accepted();
        assertThat(compiled.annotations("mapper.Reader", "unrelated")).singleElement().satisfies(annotation -> {
            assertThat(annotation.className().stringValue()).isEqualTo("Lapi/Base$Select;");
            assertThat(((AnnotationValue.OfString) value(annotation, "value")).stringValue())
                    .isEqualTo("SELECT * FROM custom_annotation_decoy");
        });
        assertJavacSql(compiled, "mapper.Reader", "read", "Select", sql);

        Run run = fixture.index();
        String id = statement("mapper.Reader", "read");
        String target = table("INHERITED_QUERY_TYPE");
        run.assertArtifacts(id, target);
        var declaration = Origin.line("mapper.Reader", 6);
        var statement = run.artifact(id);
        assertStatement(statement, sql, "select", declaration, "inherited_query_type");
        assertCoverage(statement, "COMPLETE");
        assertOrigin(statement, "select", declaration);
        assertThat(run.links()).extracting(Link::sourceId, Link::type, Link::targetId)
                .containsExactly(tuple(id, "reads", target));
        assertCommon(link(run, id, "reads", target), Origin.line("api.Base", 8), source("bridge.Middle"));
        assertThat(run.diagnostics()).isEmpty();
    }

    @Test
    void staticFieldAndAnnotationCanUseTheSameSpellingInTheirDifferentNamespaces(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        fixture.java("data.SqlWords", """
                package data;
                public interface SqlWords {
                    String Select = "SELECT * FROM field_namespace";
                }
                """);
        fixture.java("mapper.Reader", """
                package mapper;
                import org.apache.ibatis.annotations.*;
                import static data.SqlWords.*;
                interface Reader {
                    @Select(Select) int fetch();
                }
                """);

        String sql = "SELECT * FROM field_namespace";
        var compiled = fixture.compile();
        compiled.accepted();
        assertJavacSql(compiled, "mapper.Reader", "fetch", "Select", sql);

        String id = statement("mapper.Reader", "fetch");
        String target = table("FIELD_NAMESPACE");
        Run run = fixture.index();
        run.assertArtifacts(id, target);
        var statement = run.artifact(id);
        var declaration = Origin.line("mapper.Reader", 5);
        assertStatement(statement, sql, "select", declaration, "field_namespace");
        assertCoverage(statement, "COMPLETE");
        assertOrigin(statement, "select", declaration);
        assertThat(run.links()).extracting(Link::sourceId, Link::type, Link::targetId)
                .containsExactly(tuple(id, "reads", target));
        assertCommon(link(run, id, "reads", target), Origin.line("data.SqlWords", 3));
        assertThat(run.diagnostics()).isEmpty();
    }

    @Test
    void expressionQualifiedStaticFieldDoesNotBecomeAnAnnotationConstant(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        fixture.java("query.Names", """
                package query;
                public class Names {
                    public static final String SQL = "SELECT * FROM type_qualified";
                }
                """);
        fixture.java("mapper.Reader", """
                package mapper;
                import org.apache.ibatis.annotations.Select;
                import query.Names;
                interface Reader {
                    Names Names = null;
                    @Select(Names.SQL) int expressionQualified();
                    @Select(query.Names.SQL) int typeQualified();
                }
                """);

        fixture.compile().rejected(new CompileError("compiler.err.attribute.value.must.be.constant",
                source("mapper.Reader"), 6));

        Run run = fixture.index();
        String rejected = statement("mapper.Reader", "expressionQualified");
        String control = statement("mapper.Reader", "typeQualified");
        String target = table("TYPE_QUALIFIED");
        run.assertArtifacts(rejected, control, target);
        var unsupported = run.artifact(rejected);
        assertStatement(unsupported, "", "select", Origin.line("mapper.Reader", 6));
        assertCoverage(unsupported, "INCOMPLETE", "java_sql_unresolved");
        assertThat(detail(unsupported).get("dependencies")).isEqualTo(List.of());
        assertThat(run.linksFrom(rejected)).isEmpty();
        assertStatement(run.artifact(control), "SELECT * FROM type_qualified", "select",
                Origin.line("mapper.Reader", 7), "type_qualified");
        assertCoverage(run.artifact(control), "COMPLETE");
        assertThat(run.links()).extracting(Link::sourceId, Link::type, Link::targetId)
                .containsExactly(tuple(control, "reads", target));
        assertCommon(link(run, control, "reads", target), Origin.line("query.Names", 3));
        run.assertDiagnostics("mybatis.dynamic_sql_unresolved", rejected, source("mapper.Reader"), "java_sql_unresolved");
    }

    @Test
    void staticMemberTypeAndPackageWildcardCandidatesHaveEqualPriority(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        fixture.java("vendor.Catalog", """
                package vendor;
                public class Catalog {
                    public interface Queries {
                        String SQL = "SELECT * FROM nested_control";
                    }
                }
                """);
        fixture.java("alternative.Queries", """
                package alternative;
                public interface Queries { String SQL = "SELECT * FROM top_level_decoy"; }
                """);
        fixture.java("mapper.Reader", """
                package mapper;
                import org.apache.ibatis.annotations.Select;
                import static vendor.Catalog.*;
                import alternative.*;
                interface Reader {
                    @Select(Queries.SQL) int ambiguous();
                    @Select(vendor.Catalog.Queries.SQL) int qualified();
                }
                """);

        fixture.compile().rejected(new CompileError("compiler.err.ref.ambiguous", source("mapper.Reader"), 6));

        String rejected = statement("mapper.Reader", "ambiguous");
        String accepted = statement("mapper.Reader", "qualified");
        String target = table("NESTED_CONTROL");
        Run run = fixture.index();
        run.assertArtifacts(rejected, accepted, target);
        var rejectedStatement = run.artifact(rejected);
        assertStatement(rejectedStatement, "", "select", Origin.line("mapper.Reader", 6));
        assertCoverage(rejectedStatement, "INCOMPLETE", "java_sql_unresolved");
        assertOrigin(rejectedStatement, "select", Origin.line("mapper.Reader", 6));
        assertThat(detail(rejectedStatement).get("dependencies")).isEqualTo(List.of());
        assertStatement(run.artifact(accepted), "SELECT * FROM nested_control", "select",
                Origin.line("mapper.Reader", 7), "nested_control");
        assertCoverage(run.artifact(accepted), "COMPLETE");
        assertThat(run.links()).extracting(Link::sourceId, Link::type, Link::targetId)
                .containsExactly(tuple(accepted, "reads", target));
        assertCommon(link(run, accepted, "reads", target), Origin.line("vendor.Catalog", 4));
        run.assertDiagnostics("mybatis.dynamic_sql_unresolved", rejected, source("mapper.Reader"), "java_sql_unresolved");
    }

    @Test
    void unsupportedSelectorExpressionPreventsFalselyChoosingTheDefaultMapping(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        fixture.java("settings.Values", """
                package settings;
                public interface Values {
                    String DATABASE = true ? "tenant" : "other";
                }
                """);
        fixture.java("mapper.Reader", """
                package mapper;
                import org.apache.ibatis.annotations.Select;
                interface Reader {
                    @Select(value = "SELECT * FROM configured_orders", databaseId = settings.Values.DATABASE)
                    @Select("SELECT * FROM fallback_orders")
                    int read();
                }
                """);

        var compiled = fixture.compile();
        compiled.accepted();
        var container = compiled.annotations("mapper.Reader", "read").getFirst();
        var entries = ((AnnotationValue.OfArray) value(container, "value")).values();
        var selected = ((AnnotationValue.OfAnnotation) entries.getFirst()).annotation();
        assertThat(((AnnotationValue.OfString) value(selected, "databaseId")).stringValue()).isEqualTo("tenant");
        assertThat(strings(selected, "value")).containsExactly("SELECT * FROM configured_orders");
        assertThat(strings(((AnnotationValue.OfAnnotation) entries.getLast()).annotation(), "value"))
                .containsExactly("SELECT * FROM fallback_orders");

        Run run = fixture.index(Map.of("databaseId", "tenant"));
        String id = statement("mapper.Reader", "read");
        run.assertArtifacts(id);
        var statement = run.artifact(id);
        assertCoverage(statement, "INCOMPLETE", "unresolved_database_id");
        assertThat(statement.fields()).containsEntry("tables", List.of());
        assertThat(detail(statement).get("dependencies")).isEqualTo(List.of());
        assertThat(run.links()).isEmpty();
        assertThat(run.diagnostics()).extracting(Diagnostic::code, Diagnostic::affectedArtifactIds,
                Diagnostic::sourceLocation, diagnostic -> diagnostic.details().get("reason"),
                diagnostic -> diagnostic.details().get("targetEmitted")).containsExactlyInAnyOrder(
                        tuple("mybatis.dynamic_sql_unresolved", List.of(id), source("mapper.Reader"),
                                "unresolved_database_id", false),
                        tuple("mybatis.source_unresolved", List.of(id), source("mapper.Reader"),
                                "unresolved_database_id", false));
    }
}
