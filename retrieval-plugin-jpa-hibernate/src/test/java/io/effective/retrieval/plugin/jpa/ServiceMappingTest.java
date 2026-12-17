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
}
