package io.effective.retrieval.mcp;

import static io.effective.retrieval.mcp.AgentServicePathsTest.*;
import static org.assertj.core.api.Assertions.assertThat;
import java.nio.file.Path;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.*;
import org.junit.jupiter.api.io.TempDir;

@EnabledOnOs(value=OS.LINUX,architectures={"amd64","x86_64"})
class InheritedPathsTest {
    final AgentServicePathsTest t=new AgentServicePathsTest();
    static final String HANDLER=WEB.replace("public void serve()","public void serve(Long key)")
            .replace("port.run();\n        port.run();","Item item=port.load(key);\n        port.remove(item);");
    static final String CHILD="""
        public class First extends Base<Long,Item> implements Port {
            private Store db;
            public First(Store db) {
                super(db);
                this.db=db;
            }
            public Item load(Long key) {
                return db.fetch(key);
            }
        }
        """;
    static final String GENERIC="""
        import org.springframework.data.jpa.repository.JpaRepository;
        public abstract class Base<K,E> implements Contract<K,E> {
            private JpaRepository<E,K> repository;
            public Base(JpaRepository<E,K> db) {
                this.repository=db;
            }
            public E load(K key) { return repository.getOne(key); }
            public void remove(E entity) {
                repository.delete(entity);
            }
        }
        """;
    @BeforeEach void init(@TempDir Path root) throws Exception {
        t.temp=root;
        t.setup();
        t.write("web","Web",HANDLER);
        t.write("api","Port","public interface Port extends Contract<Long,Item> {}");
        t.write("api","Contract","public interface Contract<K,E> {\n E load(K key);\n void remove(E entity);\n}");
        t.write("impl","First",CHILD);
        t.write("impl","Base",GENERIC);
        t.write("data","Store",STORE.replace("void fetch()","Item fetch(Long key)"));
    }
    @Test void inheritedAndOverridden() throws Exception {
        t.index();
        for(var args:List.of(BASIC,COMPACT,FULL)) {
            var page=t.call(args);
            t.status(page,"candidates");
            assertThat(t.call(args)).isEqualTo(page);
            assertThat(page.path("candidates").size()).isEqualTo(2);
            var get=page.at("/candidates/0");
            var remove=page.at("/candidates/1");
            assertThat(page.at("/methodChains/0/service").asText()).isEqualTo("load");
            assertThat(page.at("/methodChains/0/operation").asText()).isEqualTo("fetch");
            assertThat(page.at("/methodChains/0/serviceCall").asText()).isEqualTo("source_observation");
            assertThat(page.at("/methodChains/1/service").asText()).isEqualTo("remove");
            assertThat(page.at("/methodChains/1/operation").asText()).isEqualTo("delete");
            assertThat(page.at("/methodChains/1/operationKind").asText()).isEqualTo("source_observation");
            for(var branch:page.path("candidates")) {
                assertThat(branch.path("dispatch").asText()).isEqualTo("unknown");
                assertThat(branch.at("/call/kind").asText()).isEqualTo("source_observation");
                assertThat(branch.at("/call/methodResolution").asText()).isEqualTo("unresolved");
                assertThat(branch.at("/call").has("proof")).isFalse();
                assertThat(branch.at("/inheritance/forward/line").asInt()).isEqualTo(5);
                assertThat(branch.at("/inheritance/assignment/line").asInt()).isEqualTo(6);
                assertThat(branch.at("/inheritance/key").asText()).isEqualTo("java.lang.Long");
                assertThat(branch.at("/inheritance/entity").asText()).isEqualTo("p.Item");
                assertThat(branch.at("/paths/0/table/id").asText()).endsWith(";table=u:LOGS");
                assertThat(branch.at("/paths/0/table/line").asInt()).isEqualTo(5);
                assertThat(branch.at("/paths/0/repository/path").asText()).endsWith("/Store.java");
            }
            assertThat(get.at("/implementation/name").asText()).isEqualTo("load");
            assertThat(get.at("/implementation/line").asInt()).isEqualTo(8);
            assertThat(get.at("/implementation/path").asText()).endsWith("/First.java");
            assertThat(get.at("/paths/0/operation/name").asText()).isEqualTo("fetch");
            assertThat(get.at("/paths/0/operation/kind").asText()).isEqualTo("stored_call");
            assertThat(get.at("/paths/0/operation/target").asText()).endsWith("Store#fetch(Long)");
            assertThat(remove.at("/implementation/path").asText()).endsWith("/Base.java");
            assertThat(remove.at("/implementation/line").asInt()).isEqualTo(9);
            assertThat(remove.at("/service/line").asInt()).isEqualTo(4);
            assertThat(remove.at("/call/line").asInt()).isEqualTo(10);
            var op=remove.at("/paths/0/operation");
            assertThat(op.path("line").asInt()).isEqualTo(10);
            assertThat(op.path("name").asText()).isEqualTo("delete");
            assertThat(op.path("methodResolution").asText()).isEqualTo("unresolved");
            assertThat(op.path("kind").asText()).isEqualTo("source_observation");
            assertThat(op.toString()).doesNotContain("proof","target","confidence");
        }
        t.refused(t.call(Map.of("verb","GET","route","/flow","verification","indexed")),"invalid_request");
        Files.writeString(t.file("impl","Base")," ",StandardOpenOption.APPEND);
        t.refused(t.call(COMPACT),"evidence_unavailable");
    }
    private void noPath() throws Exception {
        t.index();
        for(var args:List.of(BASIC,COMPACT,FULL)) {
            var page=t.call(args);
            t.status(page,"no_candidates");
            assertThat(page.get("candidates").size()).isZero();
            assertThat(page.toString()).doesNotContain("db.table:");
        }
    }
    @Test void unrelatedConstructor() throws Exception {
        t.write("impl","First",CHILD.replace("super(db)","super(null)"));
        noPath();
    }
    @Test void wrongEntity() throws Exception {
        t.write("data","Other","public class Other {}");
        t.write("impl","First",CHILD.replace("Long,Item","Long,Other"));
        noPath();
    }
    @Test void conflictingImplementations() throws Exception {
        t.write("impl","Second",CHILD.replace("First","Second"));
        noPath();
    }
    @Test void localShadow() throws Exception {
        t.write("web","Web",HANDLER.replace("Item item=", "Port port=null; Item item="));
        noPath();
    }
    @Test void sameLineRefusal() throws Exception {
        t.write("web","Web",HANDLER.replace("load(key);\n        port","load(key); port"));
        noPath();
    }
    @Test void missingMapping() throws Exception {
        t.write("data","Item",DATA.replace("@Table(name = \"logs\")",""));
        noPath();
    }
    @Test void auxiliaryAssignmentAndSameParameterName() throws Exception {
        var base=GENERIC.replace("private Jpa","private Object metadata;\n    private Jpa")
                .replace("E,K> db","E,K> repository")
                .replace("this.repository=db;","this.metadata=getClass();\n        this.repository=repository;");
        t.write("impl","Base",base);
        t.index();
        var standard=t.call(BASIC);
        var small=t.call(COMPACT);
        var full=t.call(FULL);
        for(var page:List.of(standard,small,full)) {
            t.status(page,"candidates");
            assertThat(page.path("candidates").size()).isEqualTo(2);
            var path=page.at("/candidates/1");
            assertThat(path.at("/inheritance/assignment/line").asInt()).isEqualTo(8);
            assertThat(path.at("/inheritance/assignment/path").asText()).endsWith("/Base.java");
            assertThat(path.at("/inheritance/forward/path").asText()).endsWith("/First.java");
            assertThat(path.at("/inheritance/port").asText()).isEqualTo("java.interface:p.Port");
            assertThat(path.at("/paths/0/operation/line").asInt()).isEqualTo(12);
            assertThat(path.at("/paths/0/operation/path").asText()).endsWith("/Base.java");
            assertThat(path.at("/paths/0/entity/path").asText()).endsWith("/Item.java");
            assertThat(path.at("/paths/0/repository/path").asText()).endsWith("/Store.java");
            assertThat(path.at("/call/hint").asText()).isEqualTo("HEURISTIC");
            assertThat(path.at("/call/path").asText()).endsWith("/Web.java");
            assertThat(path.at("/call/column").asInt()).isEqualTo(14);
            assertThat(path.at("/paths/0/dispatch").asText()).isEqualTo("unknown");
            assertThat(path.at("/paths/0/execution").asText()).isEqualTo("unknown");
            assertThat(path.has("override")).isFalse();
        }
        var inherited=standard.at("/candidates/1/paths/0");
        assertThat(inherited.at("/field/id").asText()).isEqualTo("java.field:p.Base#repository");
        assertThat(inherited.at("/field/line").asInt()).isEqualTo(5);
        assertThat(inherited.at("/field/path").asText()).endsWith("/Base.java");
        assertThat(inherited.at("/field/type").asText()).endsWith(".JpaRepository");
        assertThat(inherited.at("/repository/id").asText()).isEqualTo("springdata.repository:p.Store");
        assertThat(inherited.at("/entity/id").asText()).isEqualTo("jpa.entity:p.Item");
        assertThat(inherited.at("/operation/caller").asText()).isEqualTo("java.method:p.Base#remove(E)");
        assertThat(standard.at("/candidates/0/paths/0/operation/proof").asText()).isNotBlank();
        assertThat(small.at("/candidates/0/paths/0/operation").has("proof")).isFalse();
        assertThat(small.at("/candidates/1/paths/0").has("field")).isFalse();
        assertThat(small.at("/candidates/1/inheritance")).isEqualTo(standard.at("/candidates/1/inheritance"));
        assertThat(full.at("/candidates/1/inheritance/assignment/modulePath").asText()).isEqualTo("impl");
        assertThat(full.at("/candidates/0/paths/0/operation/declaration/name").asText()).isEqualTo("fetch");
    }
    @Test void inheritedGetter() throws Exception {
        t.write("impl","First",CHILD.replace("load(Long","other(Long"));
        t.index();
        for(var args:List.of(BASIC,FULL,COMPACT)) {
            var page=t.call(args);
            t.status(page,"candidates");
            assertThat(page.path("candidates").size()).isEqualTo(2);
            var get=page.at("/candidates/0");
            assertThat(get.at("/implementation/path").asText()).endsWith("/Base.java");
            assertThat(get.at("/implementation/line").asInt()).isEqualTo(8);
            assertThat(get.at("/service/path").asText()).endsWith("/Contract.java");
            assertThat(get.at("/service/name").asText()).isEqualTo("load");
            assertThat(get.at("/service/line").asInt()).isEqualTo(3);
            assertThat(get.at("/paths/0/operation/name").asText()).isEqualTo("getOne");
            assertThat(get.at("/paths/0/operation/kind").asText()).isEqualTo("source_observation");
            assertThat(get.at("/paths/0/operation/methodResolution").asText()).isEqualTo("unresolved");
            assertThat(get.at("/paths/0/operation").has("target")).isFalse();
            assertThat(get.at("/paths/0/operation").has("proof")).isFalse();
            assertThat(get.at("/paths/0/operation/line").asInt()).isEqualTo(8);
            assertThat(get.at("/paths/0/table/id").asText()).endsWith(";table=u:LOGS");
        }
    }
    @Test void wrongKey() throws Exception {
        t.write("data","Store",STORE.replace("Item, Long","Item, Integer"));
        noPath();
    }
    @Test void mismatchedRepository() throws Exception {
        t.write("data","Other",DATA.replace("Item","Other").replace("logs","other"));
        t.write("data","Store",STORE.replace("Item, Long","Other, Long"));
        noPath();
    }
    @Test void alternateMarker() throws Exception {
        t.write("data","Store",STORE.replace("jpa.repository.JpaRepository","repository.CrudRepository")
                .replace("JpaRepository","CrudRepository"));
        noPath();
    }
    @Test void noInheritance() throws Exception {
        t.write("api","Port","public interface Port {}");
        noPath();
    }
    @Test void absentImplementation() throws Exception {
        t.write("impl","First",CHILD.replace("implements Port",""));
        noPath();
    }
    @Test void mismatchedContract() throws Exception {
        t.write("api","Other","public interface Other<K,E> {}");
        t.write("impl","Base",GENERIC.replace("implements Contract","implements Other"));
        noPath();
    }
    @Test void overloadedContractDoesNotHideOtherMethod() throws Exception {
        t.write("api","Contract","public interface Contract<K,E> { E load(K k); void remove(E v); void remove(E v, K k); }");
        t.index();
        for(var args:List.of(BASIC,FULL,COMPACT)) {
            var page=t.call(args);
            t.status(page,"candidates");
            assertThat(page.path("candidates").size()).isEqualTo(1);
            assertThat(page.at("/candidates/0/implementation/name").asText()).isEqualTo("load");
            assertThat(page.at("/candidates/0/call/line").asInt()).isEqualTo(9);
            assertThat(page.at("/candidates/0/paths/0/operation/kind").asText()).isEqualTo("stored_call");
        }
    }
    @Test void wrongArity() throws Exception {
        t.write("web","Web",HANDLER.replace("load(key)","load()").replace("remove(item)","remove(item,key)"));
        noPath();
    }
    @Test void staleService() throws Exception {
        t.index();
        Files.writeString(t.file("api","Contract")," ",StandardOpenOption.APPEND);
        t.refused(t.call(BASIC),"evidence_unavailable");
        t.refused(t.call(COMPACT),"evidence_unavailable");
    }
    @Test void distinctRepeatedSitesAreBounded() throws Exception {
        t.write("web","Web",HANDLER.replace("port.remove(item);","port.remove(item);\n".repeat(23)));
        t.index();
        for(var args:List.of(COMPACT,BASIC,FULL)) {
            var page=t.call(args);
            t.status(page,"candidates");
            assertThat(t.call(args)).isEqualTo(page);
            assertThat(page.path("limits").toString()).contains("inherited_sites");
            int size=page.path("candidates").size();
            assertThat(size).isBetween(1,16);
            if(size<16) assertThat(page.path("limits").toString()).contains("bytes");
            for(int i=0;i<size;i++) {
                var candidate=page.path("candidates").get(i);
                assertThat(candidate.at("/call/line").asInt()).isEqualTo(9+i);
                assertThat(candidate.at("/call/kind").asText()).isEqualTo("source_observation");
                assertThat(candidate.path("paths").size()).isEqualTo(1);
                assertThat(candidate.at("/paths/0/table/id").asText()).endsWith(";table=u:LOGS");
                assertThat(candidate.at("/paths/0/operation/name").asText()).isEqualTo(i==0?"fetch":"delete");
            }
        }
    }
    private void extraParent(String definition) throws Exception {
        t.write("api","Extra",definition);
        t.write("api","Contract","public interface Contract<K,E> extends Extra { E load(K k); void remove(E v); }");
        t.write("web","Web",HANDLER.replace("Item item=port.load(key);","Item item=null;"));
    }
    @Test void ancestorOverload() throws Exception {
        extraParent("public interface Extra { default void remove(long n) {} }");
        t.write("web","Web",HANDLER.replace("Item item=port.load(key);","").replace("remove(item)","remove(1L)"));
        noPath();
    }
    @Test void unknownAncestor() throws Exception {
        t.write("api","Contract","public interface Contract<K,E> extends Missing { E load(K k); void remove(E v); }");
        noPath();
    }
    @Test void nestedAncestor() throws Exception {
        t.write("api","Ancestor","public interface Ancestor { default void remove(Long v) {} }");
        extraParent("public interface Extra extends Ancestor {}");
        noPath();
    }
    @Test void markerAncestor() throws Exception {
        extraParent("public interface Extra {}");
        t.index();
        for(var args:List.of(COMPACT,FULL,BASIC)) {
            var page=t.call(args);
            t.status(page,"candidates");
            assertThat(page.path("candidates").size()).isOne();
            var row=page.at("/candidates/0");
            assertThat(row.at("/service/name").asText()).isEqualTo("remove");
            assertThat(row.at("/implementation/path").asText()).endsWith("/Base.java");
            assertThat(row.at("/call/methodResolution").asText()).isEqualTo("unresolved");
            assertThat(row.at("/paths/0/operation/name").asText()).isEqualTo("delete");
            assertThat(row.at("/paths/0/table/id").asText()).endsWith(";table=u:LOGS");
        }
        Files.writeString(t.file("api","Extra")," ",StandardOpenOption.APPEND);
        t.refused(t.call(COMPACT),"evidence_unavailable");
    }
    @Test void parenthesizedAssignment() throws Exception {
        t.write("impl","Base",GENERIC.replace("public E load","void clear(){((this.repository))=null;} public E load"));
        noPath();
    }
}
