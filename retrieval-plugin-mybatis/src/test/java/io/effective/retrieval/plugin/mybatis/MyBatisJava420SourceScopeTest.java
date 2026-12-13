package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Link;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.effective.retrieval.plugin.mybatis.MyBatisJava420Fixture.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class MyBatisJava420SourceScopeTest {
    @Test
    void excludingTheOnlyKnownSourceInAWildcardPackageRefusesOnlyTheUnqualifiedLookup(@TempDir Path work)
            throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        fixture.java("vendor.Other", """
                package vendor;
                public @interface Other {}
                """);
        fixture.java("mapper.Wildcard", """
                package mapper;
                import org.apache.ibatis.annotations.*;
                import vendor.*;
                interface Wildcard {
                    @Select("SELECT * FROM scoped_wildcard") int find();
                }
                """);
        fixture.java("mapper.Explicit", """
                package mapper;
                import org.apache.ibatis.annotations.Select;
                import vendor.*;
                interface Explicit {
                    @Select("SELECT * FROM explicit_always") int find();
                }
                """);

        var compiled = fixture.compile();
        compiled.accepted();
        assertJavacSql(compiled, "mapper.Wildcard", "find", "Select", "SELECT * FROM scoped_wildcard");
        assertJavacSql(compiled, "mapper.Explicit", "find", "Select", "SELECT * FROM explicit_always");

        String wildcard = statement("mapper.Wildcard", "find");
        String explicit = statement("mapper.Explicit", "find");
        String fromWildcard = table("SCOPED_WILDCARD");
        String fromExplicit = table("EXPLICIT_ALWAYS");
        var wildcardOrigin = Origin.line("mapper.Wildcard", 5);
        var explicitOrigin = Origin.line("mapper.Explicit", 5);
        Run completeScope = fixture.index();
        completeScope.assertArtifacts(wildcard, explicit, fromWildcard, fromExplicit);
        assertCoverage(completeScope.artifact(wildcard), "COMPLETE");
        assertCoverage(completeScope.artifact(explicit), "COMPLETE");
        assertThat(completeScope.links()).extracting(Link::sourceId, Link::type, Link::targetId)
                .containsExactlyInAnyOrder(tuple(wildcard, "reads", fromWildcard), tuple(explicit, "reads", fromExplicit));
        assertCommon(link(completeScope, wildcard, "reads", fromWildcard), wildcardOrigin);
        var unaffected = link(completeScope, explicit, "reads", fromExplicit);
        assertCommon(unaffected, explicitOrigin);
        assertThat(completeScope.diagnostics()).isEmpty();

        Run narrowerScope = fixture.index(Map.of(), List.of(source("vendor.Other")));
        narrowerScope.assertArtifacts(explicit, fromExplicit);
        assertCoverage(narrowerScope.artifact(explicit), "COMPLETE");
        assertThat(narrowerScope.links()).containsExactly(unaffected);
        assertThat(narrowerScope.linksFrom(wildcard)).isEmpty();
        narrowerScope.assertDiagnostics("mybatis.source_unresolved", wildcard, wildcardOrigin.path(), "ambiguous_java_name");
    }

    @Test
    void initializerUsesTheImportsOfItsOwnCompilationUnitRatherThanTheMapperImports(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        fixture.java("trusted.Tables", """
                package trusted;
                public interface Tables { String NAME = "bound_in_initializer"; }
                """);
        fixture.java("decoy.Tables", """
                package decoy;
                public interface Tables { String NAME = "bound_in_mapper_only"; }
                """);
        fixture.java("config.Pipeline", """
                package config;
                import trusted.Tables;
                public interface Pipeline {
                    String SQL = "SELECT * FROM " + Tables.NAME;
                }
                """);
        fixture.java("mapper.Reader", """
                package mapper;
                import org.apache.ibatis.annotations.Select;
                import decoy.Tables;
                import config.Pipeline;
                interface Reader {
                    @Select(Pipeline.SQL) int externalInitializer();
                    @Select("SELECT * FROM " + Tables.NAME) int localControl();
                }
                """);

        var compiled = fixture.compile();
        compiled.accepted();
        String externalSql = "SELECT * FROM bound_in_initializer";
        String localSql = "SELECT * FROM bound_in_mapper_only";
        assertJavacSql(compiled, "mapper.Reader", "externalInitializer", "Select", externalSql);
        assertJavacSql(compiled, "mapper.Reader", "localControl", "Select", localSql);

        String external = statement("mapper.Reader", "externalInitializer");
        String local = statement("mapper.Reader", "localControl");
        String externalTable = table("BOUND_IN_INITIALIZER");
        String localTable = table("BOUND_IN_MAPPER_ONLY");
        Run run = fixture.index();
        run.assertArtifacts(external, local, externalTable, localTable);
        var externalOrigin = Origin.line("mapper.Reader", 6);
        var localOrigin = Origin.line("mapper.Reader", 7);
        assertStatement(run.artifact(external), externalSql, "select", externalOrigin, "bound_in_initializer");
        assertStatement(run.artifact(local), localSql, "select", localOrigin, "bound_in_mapper_only");
        assertCoverage(run.artifact(external), "COMPLETE");
        assertCoverage(run.artifact(local), "COMPLETE");
        assertOrigin(run.artifact(external), "select", externalOrigin);
        assertOrigin(run.artifact(local), "select", localOrigin);
        assertThat(run.links()).extracting(Link::sourceId, Link::type, Link::targetId)
                .containsExactlyInAnyOrder(tuple(external, "reads", externalTable), tuple(local, "reads", localTable));
        assertCommon(link(run, external, "reads", externalTable), Origin.line("trusted.Tables", 2), source("config.Pipeline"));
        assertCommon(link(run, local, "reads", localTable), Origin.line("decoy.Tables", 2));
        assertThat(run.diagnostics()).isEmpty();
    }

    @Test
    void aPublicNestedTypeAndFieldCannotBypassAnInaccessibleEnclosingType(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        fixture.java("api.Host", """
                package api;
                public class Host {
                    private static class Hidden {
                        public interface Query {
                            String SQL = "SELECT * FROM private_path";
                        }
                    }
                    public static class Open {
                        public interface Query {
                            String SQL = "SELECT * FROM public_path";
                        }
                    }
                }
                """);
        fixture.java("mapper.Reader", """
                package mapper;
                import org.apache.ibatis.annotations.Select;
                import api.Host;
                interface Reader {
                    @Select(Host.Hidden.Query.SQL) int rejected();
                    @Select(Host.Open.Query.SQL) int accepted();
                }
                """);

        fixture.compile().rejected(new CompileError("compiler.err.report.access", source("mapper.Reader"), 5));

        Run run = fixture.index();
        String rejected = statement("mapper.Reader", "rejected");
        String accepted = statement("mapper.Reader", "accepted");
        String target = table("PUBLIC_PATH");
        run.assertArtifacts(rejected, accepted, target);
        var rejectedOrigin = Origin.line("mapper.Reader", 5);
        var acceptedOrigin = Origin.line("mapper.Reader", 6);
        assertStatement(run.artifact(rejected), "", "select", rejectedOrigin);
        assertCoverage(run.artifact(rejected), "INCOMPLETE", "java_sql_unresolved");
        assertOrigin(run.artifact(rejected), "select", rejectedOrigin);
        assertThat(detail(run.artifact(rejected)).get("dependencies")).isEqualTo(List.of());
        assertStatement(run.artifact(accepted), "SELECT * FROM public_path", "select", acceptedOrigin, "public_path");
        assertCoverage(run.artifact(accepted), "COMPLETE");
        assertThat(run.links()).extracting(Link::sourceId, Link::type, Link::targetId)
                .containsExactly(tuple(accepted, "reads", target));
        assertCommon(link(run, accepted, "reads", target), Origin.line("api.Host", 10));
        run.assertDiagnostics("mybatis.dynamic_sql_unresolved", rejected, rejectedOrigin.path(), "java_sql_unresolved");
    }
}
