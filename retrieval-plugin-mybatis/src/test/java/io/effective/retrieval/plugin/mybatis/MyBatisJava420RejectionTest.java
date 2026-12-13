package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Link;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import static io.effective.retrieval.plugin.mybatis.MyBatisJava420Fixture.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class MyBatisJava420RejectionTest {
    @Test
    void knownWildcardTypeAmbiguityCannotBorrowEitherOwnersSql(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        fixture.java("left.Queries", """
                package left;
                public interface Queries {
                    String SQL = "SELECT * FROM left_candidate";
                }
                """);
        fixture.java("right.Queries", """
                package right;
                public interface Queries {
                    String SQL = "SELECT * FROM right_candidate";
                }
                """);
        String mapper = """
                package mapper;
                import org.apache.ibatis.annotations.Select;
                import left.*;
                import right.*;
                interface Reader {
                    @Select(Queries.SQL) int read();
                }
                """;
        fixture.java("mapper.Reader", mapper);

        fixture.compile().rejected(new CompileError("compiler.err.ref.ambiguous", source("mapper.Reader"), 6));

        String id = statement("mapper.Reader", "read");
        var declaration = Origin.line("mapper.Reader", 6);
        Run ambiguous = fixture.index();
        ambiguous.assertArtifacts(id);
        assertUnresolved(ambiguous, id, declaration, "java_sql_unresolved");
        assertThat(ambiguous.links()).isEmpty();

        fixture.java("mapper.Reader", mapper.replace("import left.*;", "import left.Queries;"));
        var compiled = fixture.compile();
        compiled.accepted();
        String sql = "SELECT * FROM left_candidate";
        assertJavacSql(compiled, "mapper.Reader", "read", "Select", sql);

        Run explicit = fixture.index();
        String target = table("LEFT_CANDIDATE");
        explicit.assertArtifacts(id, target);
        assertStatement(explicit.artifact(id), sql, "select", declaration, "left_candidate");
        assertCoverage(explicit.artifact(id), "COMPLETE");
        assertThat(explicit.links()).hasSize(1);
        assertCommon(link(explicit, id, "reads", target), Origin.line("left.Queries", 3));
        assertThat(explicit.diagnostics()).isEmpty();
    }

    @Test
    void twoKnownAnnotationWildcardPackagesBlockOnlyTheAmbiguousSpelling(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        fixture.java("other.Select", """
                package other;
                public @interface Select { String value(); }
                """);
        fixture.java("mapper.Reader", """
                package mapper;
                import org.apache.ibatis.annotations.*;
                import other.*;
                interface Reader {
                    @Select("SELECT * FROM forbidden_unqualified") int ambiguous();
                    @org.apache.ibatis.annotations.Select("SELECT * FROM explicit_control") int clear();
                }
                """);

        fixture.compile().rejected(new CompileError("compiler.err.ref.ambiguous", source("mapper.Reader"), 5));

        String id = statement("mapper.Reader", "clear");
        String target = table("EXPLICIT_CONTROL");
        var declaration = Origin.line("mapper.Reader", 6);
        Run run = fixture.index();
        run.assertArtifacts(id, target);
        assertStatement(run.artifact(id), "SELECT * FROM explicit_control", "select", declaration, "explicit_control");
        assertCoverage(run.artifact(id), "COMPLETE");
        assertOrigin(run.artifact(id), "select", declaration);
        assertThat(run.links()).extracting(Link::sourceId, Link::targetId).containsExactly(tuple(id, target));
        assertCommon(link(run, id, "reads", target), declaration);
        run.assertDiagnostics("mybatis.source_unresolved", statement("mapper.Reader", "ambiguous"),
                source("mapper.Reader"), "ambiguous_java_name");
    }

    @Test
    void distinctStaticWildcardDeclarationsAcrossPackagesRemainAmbiguousDespiteAnExplicitControl(@TempDir Path work)
            throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        fixture.java("reads.Left", """
                package reads;
                public interface Left { String SQL = "SELECT * FROM left_side"; }
                """);
        fixture.java("archive.Right", """
                package archive;
                public interface Right { String SQL = "SELECT * FROM right_side"; }
                """);
        fixture.java("mapper.Reader", """
                package mapper;
                import org.apache.ibatis.annotations.Select;
                import static reads.Left.*;
                import static archive.Right.*;
                interface Reader {
                    @Select(SQL) int ambiguous();
                    @Select(reads.Left.SQL) int left();
                }
                """);

        // Compile the actual sources rather than assuming that two equal-priority imports are illegal.
        fixture.compile().rejected(new CompileError("compiler.err.ref.ambiguous", source("mapper.Reader"), 6));

        Run run = fixture.index();
        String ambiguous = statement("mapper.Reader", "ambiguous");
        String left = statement("mapper.Reader", "left");
        String target = table("LEFT_SIDE");
        run.assertArtifacts(ambiguous, left, target);
        assertUnresolved(run, ambiguous, Origin.line("mapper.Reader", 6), "java_sql_unresolved");
        var statement = run.artifact(left);
        assertStatement(statement, "SELECT * FROM left_side", "select", Origin.line("mapper.Reader", 7), "left_side");
        assertCoverage(statement, "COMPLETE");
        assertThat(run.links()).extracting(Link::sourceId, Link::type, Link::targetId)
                .containsExactly(tuple(left, "reads", target));
        assertCommon(link(run, left, "reads", target), Origin.line("reads.Left", 2),
                source("archive.Right"));
    }

    static Stream<Arguments> inaccessibleVisibility() {
        return Stream.of(
                Arguments.of("private", "compiler.err.report.access"),
                Arguments.of("protected", "compiler.err.report.access"),
                Arguments.of("", "compiler.err.not.def.public.cant.access"));
    }

    @ParameterizedTest(name = "visibility={0}")
    @MethodSource("inaccessibleVisibility")
    void inaccessibleQualifiedFieldNeverBorrowsAnImportOfTheSameName(String visibility, String errorCode,
            @TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        fixture.java("restricted.Queries", """
                package restricted;
                public class Queries {
                    %s static final String SQL = "SELECT * FROM inaccessible_target";
                }
                """.formatted(visibility));
        fixture.java("permitted.Queries", """
                package permitted;
                public interface Queries {
                    String SQL = "SELECT * FROM accessible_control";
                }
                """);
        fixture.java("mapper.Reader", """
                package mapper;
                import org.apache.ibatis.annotations.Select;
                import static permitted.Queries.SQL;
                interface Reader {
                    @Select(restricted.Queries.SQL) int forbidden();
                    @Select(SQL) int allowed();
                }
                """);

        fixture.compile().rejected(new CompileError(errorCode, source("mapper.Reader"), 5));

        String forbidden = statement("mapper.Reader", "forbidden");
        String allowed = statement("mapper.Reader", "allowed");
        String target = table("ACCESSIBLE_CONTROL");
        Run run = fixture.index();
        run.assertArtifacts(forbidden, allowed, target);
        assertUnresolved(run, forbidden, Origin.line("mapper.Reader", 5), "java_sql_unresolved");
        assertStatement(run.artifact(allowed), "SELECT * FROM accessible_control", "select",
                Origin.line("mapper.Reader", 6), "accessible_control");
        assertCoverage(run.artifact(allowed), "COMPLETE");
        assertThat(run.links()).extracting(Link::sourceId, Link::type, Link::targetId)
                .containsExactly(tuple(allowed, "reads", target));
        assertCommon(link(run, allowed, "reads", target), Origin.line("permitted.Queries", 3));
        assertThat(detail(run.artifact(forbidden)).get("dependencies")).isEqualTo(List.of());
    }

    @Test
    void publicMemberDoesNotMakeAPackagePrivateOwnerAccessibleFromAnotherPackage(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        fixture.java("restricted.Hidden", """
                package restricted;
                class Hidden {
                    public static final String SQL = "SELECT * FROM hidden_owner";
                }
                """);
        fixture.java("mapper.Reader", """
                package mapper;
                import org.apache.ibatis.annotations.Select;
                interface Reader {
                    @Select(restricted.Hidden.SQL) int hidden();
                }
                """);

        fixture.compile().rejected(new CompileError("compiler.err.not.def.public.cant.access",
                source("mapper.Reader"), 4));

        Run run = fixture.index();
        String id = statement("mapper.Reader", "hidden");
        run.assertArtifacts(id);
        assertUnresolved(run, id, Origin.line("mapper.Reader", 4), "java_sql_unresolved");
        assertThat(run.links()).isEmpty();
    }

    @Test
    void identicalSqlInDistinctInheritedDeclarationsCannotBeConflatedByValue(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        fixture.java("one.First", """
                package one;
                public interface First { String SQL = "SELECT * FROM duplicated_value"; }
                """);
        fixture.java("two.Second", """
                package two;
                public interface Second { String SQL = "SELECT * FROM duplicated_value"; }
                """);
        fixture.java("mapper.Reader", """
                package mapper;
                import org.apache.ibatis.annotations.Select;
                interface Reader extends one.First, two.Second {
                    @Select(SQL) int ambiguous();
                    @Select(two.Second.SQL) int exact();
                }
                """);

        fixture.compile().rejected(new CompileError("compiler.err.ref.ambiguous", source("mapper.Reader"), 4));

        String ambiguous = statement("mapper.Reader", "ambiguous");
        String exact = statement("mapper.Reader", "exact");
        String target = table("DUPLICATED_VALUE");
        Run run = fixture.index();
        run.assertArtifacts(ambiguous, exact, target);
        assertUnresolved(run, ambiguous, Origin.line("mapper.Reader", 4), "java_sql_unresolved");
        assertStatement(run.artifact(exact), "SELECT * FROM duplicated_value", "select",
                Origin.line("mapper.Reader", 5), "duplicated_value");
        assertCoverage(run.artifact(exact), "COMPLETE");
        assertThat(run.links()).extracting(Link::sourceId, Link::type, Link::targetId)
                .containsExactly(tuple(exact, "reads", target));
        assertCommon(link(run, exact, "reads", target), Origin.line("two.Second", 2), source("one.First"));
    }

    private static void assertUnresolved(Run run, String id, Origin declaration, String reason) {
        var statement = run.artifact(id);
        assertStatement(statement, "", "select", declaration);
        assertCoverage(statement, "INCOMPLETE", reason);
        assertOrigin(statement, "select", declaration);
        assertThat(detail(statement).get("dependencies")).isEqualTo(List.of());
        assertThat(run.linksFrom(id)).isEmpty();
        run.assertDiagnostics("mybatis.dynamic_sql_unresolved", id, declaration.path(), reason);
    }
}
