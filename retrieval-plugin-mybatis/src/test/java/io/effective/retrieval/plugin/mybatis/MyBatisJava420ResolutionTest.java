package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Link;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.effective.retrieval.plugin.mybatis.MyBatisJava420Fixture.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class MyBatisJava420ResolutionTest {
    @Test
    void diamondInheritanceDeduplicatesOneDeclarationAndAttestsBothBranches(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        fixture.java("base.Root", """
                package base;
                public interface Root {
                    String SQL = "INSERT INTO archived_orders SELECT id FROM live_orders";
                }
                """);
        fixture.java("path.Left", """
                package path;
                public interface Left extends base.Root {}
                """);
        fixture.java("path.Right", """
                package path;
                public interface Right extends base.Root {}
                """);
        fixture.java("decoy.Unrelated", """
                package decoy;
                public interface Unrelated { String SQL = "SELECT * FROM unrelated"; }
                """);
        fixture.java("mapper.Archive", """
                package mapper;
                import org.apache.ibatis.annotations.Insert;
                public interface Archive extends path.Left, path.Right {
                    @Insert(SQL)
                    int archive();
                }
                """);

        String sql = "INSERT INTO archived_orders SELECT id FROM live_orders";
        String statementId = statement("mapper.Archive", "archive");
        String readId = table("LIVE_ORDERS");
        String writeId = table("ARCHIVED_ORDERS");
        var declaration = Origin.range("mapper.Archive", 4, 5);
        var origin = Origin.line("base.Root", 3);
        var compiled = fixture.compile();
        compiled.accepted();
        assertJavacSql(compiled, "mapper.Archive", "archive", "Insert", sql);

        Run run = fixture.index();
        run.assertArtifacts(statementId, readId, writeId);
        var statement = run.artifact(statementId);
        assertStatement(statement, sql, "insert", declaration, "archived_orders", "live_orders");
        assertCoverage(statement, "COMPLETE");
        assertOrigin(statement, "insert", declaration);
        assertThat(run.links()).extracting(Link::sourceId, Link::type, Link::targetId)
                .containsExactlyInAnyOrder(tuple(statementId, "reads", readId), tuple(statementId, "writes", writeId));
        var read = link(run, statementId, "reads", readId);
        var write = link(run, statementId, "writes", writeId);
        assertCommon(read, origin, source("path.Left"), source("path.Right"));
        assertCommon(write, origin, source("path.Left"), source("path.Right"));
        assertThat(run.artifact(readId).evidence()).isEqualTo(read.evidence());
        assertThat(run.artifact(writeId).evidence()).isEqualTo(write.evidence());
        assertThat(run.diagnostics()).isEmpty();
    }

    @Test
    void onDemandStaticImportsOfTheSameInheritedFieldDoNotCreateAmbiguity(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        fixture.java("base.Shared", """
                package base;
                public interface Shared {
                    String SQL = "UPDATE work_queue SET state = 'pending'";
                }
                """);
        fixture.java("owner.First", """
                package owner;
                public interface First extends base.Shared {}
                """);
        fixture.java("owner.Second", """
                package owner;
                public interface Second extends base.Shared {}
                """);
        fixture.java("mapper.Queue", """
                package mapper;
                import org.apache.ibatis.annotations.Update;
                import static owner.First.*;
                import static owner.Second.*;
                interface Queue {
                    @Update(SQL) int reset();
                }
                """);

        String sql = "UPDATE work_queue SET state = 'pending'";
        var compiled = fixture.compile();
        compiled.accepted();
        assertJavacSql(compiled, "mapper.Queue", "reset", "Update", sql);

        String statementId = statement("mapper.Queue", "reset");
        String targetId = table("WORK_QUEUE");
        Run run = fixture.index();
        run.assertArtifacts(statementId, targetId);
        var declaration = Origin.line("mapper.Queue", 6);
        var statement = run.artifact(statementId);
        assertStatement(statement, sql, "update", declaration, "work_queue");
        assertCoverage(statement, "COMPLETE");
        assertOrigin(statement, "update", declaration);
        assertThat(run.links()).extracting(Link::type, Link::targetId).containsExactly(tuple("writes", targetId));
        var link = link(run, statementId, "writes", targetId);
        assertCommon(link, Origin.line("base.Shared", 3), source("owner.First"), source("owner.Second"));
        assertThat(run.diagnostics()).isEmpty();
    }

    @Test
    void distinctWildcardOwnersContributeOneFieldAndAnEmptyLookupWitness(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        fixture.java("queries.Reads", """
                package queries;
                public interface Reads {
                    String SQL = "SELECT id FROM accepted_reads";
                }
                """);
        fixture.java("decoy.Commands", """
                package decoy;
                public interface Commands {
                    String OTHER = "DELETE FROM unrelated_commands";
                }
                """);
        fixture.java("mapper.Reader", """
                package mapper;
                import org.apache.ibatis.annotations.Select;
                import static queries.Reads.*;
                import static decoy.Commands.*;
                interface Reader {
                    @Select(SQL) int read();
                }
                """);

        String sql = "SELECT id FROM accepted_reads";
        var compiled = fixture.compile();
        compiled.accepted();
        assertJavacSql(compiled, "mapper.Reader", "read", "Select", sql);

        String id = statement("mapper.Reader", "read");
        String table = table("ACCEPTED_READS");
        Run run = fixture.index();
        run.assertArtifacts(id, table);
        var statement = run.artifact(id);
        assertStatement(statement, sql, "select", Origin.line("mapper.Reader", 6), "accepted_reads");
        assertCoverage(statement, "COMPLETE");
        assertThat(run.links()).extracting(Link::sourceId, Link::type, Link::targetId)
                .containsExactly(tuple(id, "reads", table));
        var read = link(run, id, "reads", table);
        assertCommon(read, Origin.line("queries.Reads", 3), source("decoy.Commands"));
        assertThat(run.artifact(table).sourceLocation()).isEqualTo(source("queries.Reads"));
        assertThat(run.diagnostics()).isEmpty();
    }

    @Test
    void onDemandMemberTypeImportResolvesTheNestedConstantOwner(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        fixture.java("library.Catalog", """
                package library;
                public class Catalog {
                    public interface Queries {
                        String FETCH = "SELECT * FROM indexed_nested_owner";
                    }
                }
                """);
        fixture.java("other.Unused", """
                package other;
                public interface Unused { String FETCH = "SELECT * FROM unrelated_owner"; }
                """);
        fixture.java("mapper.Reader", """
                package mapper;
                import org.apache.ibatis.annotations.Select;
                import library.Catalog.*;
                import other.*;
                interface Reader {
                    @Select(Queries.FETCH) int read();
                }
                """);

        String sql = "SELECT * FROM indexed_nested_owner";
        var compiled = fixture.compile();
        compiled.accepted();
        assertJavacSql(compiled, "mapper.Reader", "read", "Select", sql);

        String id = statement("mapper.Reader", "read");
        String target = table("INDEXED_NESTED_OWNER");
        Run run = fixture.index();
        run.assertArtifacts(id, target);
        var statement = run.artifact(id);
        var declaration = Origin.line("mapper.Reader", 6);
        assertStatement(statement, sql, "select", declaration, "indexed_nested_owner");
        assertCoverage(statement, "COMPLETE");
        assertOrigin(statement, "select", declaration);
        assertThat(run.links()).hasSize(1);
        assertCommon(link(run, id, "reads", target), Origin.line("library.Catalog", 4));
        assertThat(run.diagnostics()).isEmpty();
    }

    @Test
    void inheritedFieldPrecedesASingleStaticImportOfTheSameName(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        fixture.java("base.Owner", """
                package base;
                public interface Owner {
                    String SQL = "DELETE FROM retained_history";
                }
                """);
        fixture.java("decoy.Owner", """
                package decoy;
                public interface Owner {
                    String SQL = "DELETE FROM must_not_write";
                }
                """);
        fixture.java("mapper.Prune", """
                package mapper;
                import org.apache.ibatis.annotations.Delete;
                import static decoy.Owner.SQL;
                interface Prune extends base.Owner {
                    @Delete(SQL) int prune();
                }
                """);

        String sql = "DELETE FROM retained_history";
        var compiled = fixture.compile();
        compiled.accepted();
        assertJavacSql(compiled, "mapper.Prune", "prune", "Delete", sql);

        String id = statement("mapper.Prune", "prune");
        String target = table("RETAINED_HISTORY");
        Run run = fixture.index();
        run.assertArtifacts(id, target);
        var statement = run.artifact(id);
        assertStatement(statement, sql, "delete", Origin.line("mapper.Prune", 5), "retained_history");
        assertCoverage(statement, "COMPLETE");
        assertThat(run.links()).hasSize(1);
        assertCommon(link(run, id, "writes", target), Origin.line("base.Owner", 3));
        assertThat(run.diagnostics()).isEmpty();
    }

    @Test
    void explicitStaticFieldWinsOverAKnownWildcardFieldWithoutClaimingItsOrigin(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        fixture.java("literal.Values", """
                package literal;
                public interface Values {
                    String SQL = "SELECT * FROM chosen_table";
                }
                """);
        fixture.java("explicit.Choice", """
                package explicit;
                public interface Choice {
                    String SQL = literal.Values.SQL;
                }
                """);
        fixture.java("wildcard.Options", """
                package wildcard;
                public interface Options {
                    String SQL = "SELECT * FROM lower_precedence";
                    String OTHER = "SELECT * FROM wildcard_control";
                }
                """);
        fixture.java("mapper.Reader", """
                package mapper;
                import org.apache.ibatis.annotations.Select;
                import static explicit.Choice.SQL;
                import static wildcard.Options.*;
                interface Reader {
                    @Select(SQL) int explicit();
                    @Select(OTHER) int wildcard();
                }
                """);

        String chosenSql = "SELECT * FROM chosen_table";
        String controlSql = "SELECT * FROM wildcard_control";
        var compiled = fixture.compile();
        compiled.accepted();
        assertJavacSql(compiled, "mapper.Reader", "explicit", "Select", chosenSql);
        assertJavacSql(compiled, "mapper.Reader", "wildcard", "Select", controlSql);

        String chosen = statement("mapper.Reader", "explicit");
        String control = statement("mapper.Reader", "wildcard");
        String chosenTable = table("CHOSEN_TABLE");
        String controlTable = table("WILDCARD_CONTROL");
        Run run = fixture.index();
        run.assertArtifacts(chosen, control, chosenTable, controlTable);
        var explicit = run.artifact(chosen);
        var wildcard = run.artifact(control);
        assertStatement(explicit, chosenSql, "select", Origin.line("mapper.Reader", 6), "chosen_table");
        assertStatement(wildcard, controlSql, "select", Origin.line("mapper.Reader", 7), "wildcard_control");
        assertCoverage(explicit, "COMPLETE");
        assertCoverage(wildcard, "COMPLETE");
        assertThat(run.links()).extracting(Link::sourceId, Link::type, Link::targetId)
                .containsExactlyInAnyOrder(tuple(chosen, "reads", chosenTable), tuple(control, "reads", controlTable));
        assertCommon(link(run, chosen, "reads", chosenTable), Origin.line("literal.Values", 3), source("explicit.Choice"));
        assertCommon(link(run, control, "reads", controlTable), Origin.line("wildcard.Options", 4));
        assertThat(run.diagnostics()).isEmpty();
    }

    @Test
    void privateConstantRemainsAccessibleInsideItsDeclaringNest(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        fixture.java("nest.Outer", """
                package nest;
                import org.apache.ibatis.annotations.Delete;
                public class Outer {
                    private static final String SQL = "DELETE FROM internal_queue";

                    public interface Inner {
                        @Delete(Outer.SQL) int clear();
                    }
                }
                """);

        String sql = "DELETE FROM internal_queue";
        var compiled = fixture.compile();
        compiled.accepted();
        assertJavacSql(compiled, "nest.Outer$Inner", "clear", "Delete", sql);

        String id = statement("nest.Outer$Inner", "clear");
        String target = table("INTERNAL_QUEUE");
        Run run = fixture.index();
        run.assertArtifacts(id, target);
        var statement = run.artifact(id);
        var declaration = Origin.line("nest.Outer", 7);
        assertStatement(statement, sql, "delete", declaration, "internal_queue");
        assertCoverage(statement, "COMPLETE");
        assertOrigin(statement, "delete", declaration);
        assertThat(statement.fields()).containsEntry("namespace", "nest.Outer$Inner")
                .containsEntry("mybatis.declaringType", "nest.Outer.Inner")
                .containsEntry("mybatis.declaringPath", source("nest.Outer"));
        assertThat(run.links()).hasSize(1);
        var link = link(run, id, "writes", target);
        assertCommon(link, Origin.line("nest.Outer", 4));
        Origin.line("nest.Outer", 4).assertEvidence(run.artifact(target).evidence(), Confidence.INFERRED);
        assertThat(run.diagnostics()).isEmpty();
    }
}
