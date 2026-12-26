package io.effective.retrieval.plugin.jpa;

import io.effective.retrieval.core.api.plugin.ServiceSyntax.Tables;
import io.effective.retrieval.core.api.model.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class ServiceMappingTest {
    final Tables tables=new JpaHibernateRetrievalPlugin();
    static final String TABLE="db.table:catalog=@missing;schema=@missing;table=u:LOGS";
    static final String TEXT="""
        package p;
        import jakarta.persistence.Table;
        @Table(name = "logs")
        class Item {}
        """;
    Artifact entity(String q) {
        var evidence=new Evidence("jpa-hibernate","Item.java",3,4,"a","reason",Confidence.EXACT,EvidencePrecision.EXACT_RANGE);
        return new Artifact("jpa.entity:"+q,"jpa.entity","root","Item",q,"item","","Item.java",
                Map.of("testScope",false),"jpa-hibernate","artifacts-1",List.of(evidence));
    }
    Optional<Tables.Location> table(String s) {return tables.explicitTable(entity("p.Item"),s,TABLE);}
    @Test void exactTableLiteral() {
        var expected=new Tables.Location(4,3);
        assertThat(table(TEXT)).contains(expected);
        assertThat(table(TEXT.replace("logs","Logs"))).contains(expected);
        assertThat(table(TEXT.replace("jakarta","javax"))).contains(expected);
        assertThat(table(TEXT.replace("@Table","@javax.persistence.Table"))).contains(expected);
        assertThat(table(TEXT.replace("@Table","@jakarta.persistence.Table"))).contains(expected);
        assertThat(table(TEXT.replace("class","public class"))).contains(expected);
        assertThat(table(TEXT.replace("\n","\r\n"))).contains(expected);
        assertThat(table("\n\n"+TEXT)).contains(new Tables.Location(6,5));
    }
    @Test void rejectInferredOrUnrelatedTables() {
        for(String bad:List.of("// @Table(name=\"logs\")","@Table","@Table(name=\"other\")",
                "@Table(name=NAME)","@Table(name=\"lo\"+\"gs\")","@fake.Table(name=\"logs\")",
                "@Table(name=\"logs\") @Table(name=\"other\")","@Table(name=\"logs\",name=\"other\")",
                "@Table(name=\"\\\"logs\\\"\")","@Table(name=\"logs\") class Other {}")) {
            assertThat(table(TEXT.replace("@Table(name = \"logs\")",bad))).as(bad).isEmpty();
        }
        assertThat(table(TEXT.replace("jakarta","other"))).isEmpty();
        assertThat(table(TEXT.replace("Item","Wrong"))).isEmpty();
        assertThat(table(TEXT.replace("package p","package x"))).isEmpty();
        assertThat(table(TEXT.replace("class","interface"))).isEmpty();
        assertThat(table(TEXT.replace("class","abstract class")+" class Other {}")).isEmpty();
        assertThat(table(TEXT.replace("class Item {}","bad!"))).isEmpty();
        assertThat(table(TEXT.replace("Table;","*;"))).isEmpty();
        assertThat(table(TEXT.replace("logs","l\\u006fgs"))).isEmpty();
        assertThat(tables.explicitTable(entity("p.Other"),TEXT,TABLE)).isEmpty();
        assertThat(tables.explicitTable(entity("p.Item"),TEXT,TABLE+"2")).isEmpty();
        assertThat(tables.explicitTable(entity("p.Item"),TEXT,"db.table:LOGS")).isEmpty();
        assertThat(tables.explicitTable(entity("p.Item"),TEXT,TABLE.replace("u:","q:"))).isEmpty();
    }

    private Optional<Tables.Location> indexed(String imports,Set<String> ids) {
        return tables.explicitTable(entity("p.Item"),TEXT.replace("import jakarta.persistence.Table;",imports),TABLE,ids::contains);
    }
    @Test void indexedWildcardsPreservePositions() {
        for(String pkg:List.of("javax.persistence","jakarta.persistence")) {
            var star="import "+pkg+".*;";
            assertThat(indexed(star,Set.of())).contains(new Tables.Location(4,3));
            assertThat(indexed(star+"\nimport java.util.*;",Set.of())).contains(new Tables.Location(5,4));
            assertThat(indexed("import java.util.*;\n"+star,Set.of("java.annotation:q.Table")))
                    .contains(new Tables.Location(5,4));
            assertThat(table(TEXT.replace("import jakarta.persistence.Table;",star))).isEmpty();
            assertThat(indexed(star+"\nimport x.Table;",Set.of())).isEmpty();
            assertThat(indexed(star+"\nimport static x.Other.Table;",Set.of())).isEmpty();
            assertThat(indexed(star+"\nimport x.*;",Set.of())).isEmpty();
            assertThat(indexed(star+"\nimport static x.Other.*;",Set.of())).isEmpty();
            assertThat(indexed(star+"\n"+star,Set.of())).isEmpty();
            for(String kind:List.of("annotation","enum","record","class","interface")) {
                assertThat(indexed(star,Set.of("java."+kind+":p.Table"))).isEmpty();
                assertThat(indexed(star,Set.of("java."+kind+":"+pkg+".Table"))).isEmpty();
            }
        }
        assertThat(indexed("import jakarta.persistence.*; import javax.persistence.*;",Set.of())).isEmpty();
        assertThat(indexed("import java.util.*;",Set.of())).isEmpty();
        assertThat(indexed("import javax.persistence.foo.*;",Set.of())).isEmpty();
        assertThat(indexed("import static javax.persistence.*;",Set.of())).isEmpty();
    }
    @Test void wildcardStillRequiresExactTableAndNoLocalType() {
        String text=TEXT.replace("Table;","*;");
        assertThat(tables.explicitTable(entity("p.Item"),text,TABLE+"x",id->false)).isEmpty();
        assertThat(tables.explicitTable(entity("p.Item"),text.replace("{}", "{ @interface Table {} }"),TABLE,id->false)).isEmpty();
        assertThat(tables.explicitTable(entity("p.Item"),text.replace("\"logs\"","NAME"),TABLE,id->false)).isEmpty();
        assertThat(tables.explicitTable(entity("p.Item"),text.replace("Item","Other"),TABLE,id->false)).isEmpty();
        assertThat(tables.explicitTable(entity("p.Item"),text.replace("@Table","@x.Table"),TABLE,id->false)).isEmpty();
        assertThat(tables.explicitTable(entity("p.Item"),text.replace("@Table","@javax.persistence.Table"),TABLE,id->true))
                .contains(new Tables.Location(4,3));
    }

    @Test void lookupIsBoundedAndUnusedForDirectImports() {
        var ids=new HashSet<String>();
        String source=TEXT.replace("Table;","*;");
        var result=tables.explicitTable(entity("p.Item"),source,TABLE,id->{
            assertThat(ids.add(id)).isTrue();
            return false;
        });
        assertThat(result).contains(new Tables.Location(4,3));
        assertThat(ids).hasSize(10);
        assertThat(ids).contains("java.annotation:p.Table","java.annotation:jakarta.persistence.Table");
        assertThat(ids).doesNotContain("java.annotation:javax.persistence.Table");
        assertThat(tables.explicitTable(entity("p.Item"),TEXT,TABLE,id->{
            throw new AssertionError("direct import triggered lookup");
        })).contains(new Tables.Location(4,3));
    }

    @Test void legacyPluginReceivesItsOriginalArguments() {
        var expected=entity("p.Item");
        Tables legacy=(artifact,text,id)->{
            assertThat(artifact).isSameAs(expected);
            assertThat(text).isEqualTo(TEXT);
            assertThat(id).isEqualTo(TABLE);
            return Optional.of(new Tables.Location(4,3));
        };
        var result=legacy.explicitTable(expected,TEXT,TABLE,id->{
            throw new AssertionError("legacy provider must not require graph access");
        });
        assertThat(result).contains(new Tables.Location(4,3));
    }

    @Test void lombokWildcardPreservesLiteralAndDeclarationLines() {
        for (var pkg : List.of("jakarta.persistence", "javax.persistence")) {
            String star = "import " + pkg + ".*;";
            String lombok = "import lombok.*;";
            for (String pair : List.of(star + "\n" + lombok, lombok + "\n" + star)) {
                String src = TEXT.replace("import jakarta.persistence.Table;", pair)
                        .replace("name = ", "\n name =\n ");
                assertThat(table(src)).isEmpty();
                var visited = new HashSet<String>();
                assertThat(tables.explicitTable(entity("p.Item"), src, TABLE, id -> !visited.add(id)))
                        .contains(new Tables.Location(7, 4));
                assertThat(tables.explicitTableLiteral(entity("p.Item"), src, TABLE, id -> false))
                        .contains(new Tables.Location(7, 6));
                var expected = new HashSet<String>();
                for (String kind : List.of("annotation", "enum", "record", "interface", "class")) {
                    for (String owner : List.of("p", pkg, "lombok")) {
                        String id = "java." + kind + ":" + owner + ".Table";
                        expected.add(id);
                        assertThat(indexed(pair, Set.of(id))).as(id).isEmpty();
                    }
                }
                assertThat(visited).isEqualTo(expected);
            }
        }
    }

    @Test void lombokIsNotAnotherProviderOrAnArbitraryWildcard() {
        String lombok = "import lombok.*;";
        String star = "import jakarta.persistence.*;";
        String pair = star + lombok;
        for (var imports : List.of(lombok, lombok + lombok, pair + lombok, pair + star,
                pair + "import java.util.*;", pair + "import javax.persistence.*;",
                pair + "import custom.Table;", star + "import static lombok.*;",
                star + "import lombok.experimental.*;", star + "import Lombok.*;")) {
            assertThat(indexed(imports, Set.of())).as(imports).isEmpty();
        }
        String src = TEXT.replace("import jakarta.persistence.Table;", pair);
        assertThat(tables.explicitTable(entity("p.Item"), src, TABLE + "2", id -> false)).isEmpty();
        assertThat(tables.explicitTable(entity("p.Item"), src.replace("{}", "{class Table {}}"),
                TABLE, id -> false)).isEmpty();
        var failure = new IllegalStateException("index unavailable");
        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                tables.explicitTableLiteral(entity("p.Item"), src, TABLE, id -> {
                    if (id.equals("java.annotation:lombok.Table")) throw failure;
                    return false;
                })).isSameAs(failure);
        assertThat(indexed(pair + "import javax.persistence.Table;", Set.of("java.class:lombok.Table")))
                .contains(new Tables.Location(4, 3));
    }
}
