package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.plugin.ServiceSyntax.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class GenericBindingTest {
    static final String PORT="package p; interface Port extends Contract<Long,Item> {}";
    static final String CONTRACT="package p; interface Contract<K,E> { void remove(E item); E load(K key); }";
    static final String IMPL="""
        package p;
        class Impl extends Base<Long,Item> implements Port {
            private Store db;
            public Impl(Store db) {
                super(db);
                this.db=db;
            }
            public Item load(Long key) { return db.fetch(key); }
        }
        """;
    static final String BASE="""
        package p;
        import org.springframework.data.jpa.repository.JpaRepository;
        abstract class Base<K,E> implements Contract<K,E> {
            private JpaRepository<E,K> repo;
            public Base(JpaRepository<E,K> db) {
                this.repo=db;
            }
            public void remove(E item) {
                repo.delete(item);
            }
            public E load(K key) { return repo.getOne(key); }
        }
        """;
    static final Set<String> IDS=Set.of("java.class:p.Item","java.class:p.Other","java.class:p.Base",
            "java.class:p.Impl","java.interface:p.Contract","java.interface:p.Port","java.interface:p.Store");
    Optional<Binding> bind(String method,String port,String contract,String impl,String base) {
        return GenericBinding.bind(method,new TypeSource("p.Port",port),new TypeSource("p.Contract",contract),
                new TypeSource("p.Impl",impl),new TypeSource("p.Base",base),Optional.empty(),IDS::contains);
    }
    @Test void twoSourceShapes() {
        var b=bind("remove",PORT,CONTRACT,IMPL,BASE).orElseThrow();
        assertThat(b.repository()).isEqualTo("p.Store");
        assertThat(b.entity()).isEqualTo("p.Item");
        assertThat(b.key()).isEqualTo("java.lang.Long");
        assertThat(b.marker()).isEqualTo("org.springframework.data.jpa.repository.JpaRepository");
        assertThat(b.override()).isFalse();
        assertThat(b.forward()).isEqualTo(5);
        assertThat(b.assignment()).isEqualTo(6);
        assertThat(b.field()).isEqualTo("repo");
        assertThat(b.declaration()).isEqualTo(4);
        assertThat(b.operation()).isEqualTo("delete");
        assertThat(b.invocation()).isEqualTo(9);
        assertThat(b.contractLine()).isEqualTo(1);
        assertThat(b.methodLine()).isEqualTo(8);
        var override=bind("load",PORT,CONTRACT,IMPL,BASE).orElseThrow();
        assertThat(override.override()).isTrue();
        assertThat(override.methodLine()).isEqualTo(8);
        assertThat(override.invocation()).isEqualTo(0);
        assertThat(override.operation()).isEmpty();
        assertThat(override.entity()).isEqualTo(b.entity());
        assertThat(override.repository()).isEqualTo(b.repository());
    }
    @Test void rejectConflictingParents() {
        for(String port:List.of(PORT.replace("Long","Integer"),PORT.replace("Item","Other"),
                PORT.replace("<Long,Item>",""),PORT.replace("Long,Item","Item,Long"),
                PORT.replace("Long,Item","Long,?"),PORT.replace("Long,Item","Long,List<Item>"),
                PORT.replace("p;","q;"),PORT.replace("{}", "{ void remove(Item e); }"),
                PORT.replace("> {}",">,Other {}"),PORT.replace("Contract","Other"))) {
            assertThat(bind("remove",port,CONTRACT,IMPL,BASE)).as(port).isEmpty();
        }
        for(String parent:List.of(CONTRACT.replace("remove","replace"),
                CONTRACT.replace("E item","K item"),CONTRACT.replace("E item","E... item"),
                CONTRACT.replace("E item","E item,K k"),CONTRACT.replace("void remove","static void remove"),
                CONTRACT.replace("void remove","<T> void remove"),
                CONTRACT.replace("E item);","E item); void remove(K item);"),
                CONTRACT.replace("<K,E>","<E>"),CONTRACT.replace("interface","class"))) {
            assertThat(bind("remove",PORT,parent,IMPL,BASE)).as(parent).isEmpty();
        }
    }
    @Test void rejectForwardingAndOverrideErrors() {
        for(String impl:List.of(IMPL.replace("super(db);",""),IMPL.replace("super(db);","super(alias);"),
                IMPL.replace("super(db);","super(copy(db));"),IMPL.replace("super(db);","this(db);"),
                IMPL.replace("Impl(Store db)","Impl(Store db,Long n)"),
                IMPL.replace("Impl(Store db)","Impl() {} public Impl(Store db)"),
                IMPL.replace("class Impl","abstract class Impl"),IMPL.replace("Item>","Other>"),
                IMPL.replace("implements Port","implements Other"),IMPL.replace("Base<Long,Item>","Base"),
                IMPL.replace("load(Long","load(Item"),IMPL.replace("load(Long","load(int"),
                IMPL.replace("public Item load","public Item load(Item i){return i;} public Item load"),
                IMPL.replace("public Item load","private Item load"),IMPL.replace("public Item load","public static Item load"))) {
            assertThat(bind("load",PORT,CONTRACT,impl,BASE)).as(impl).isEmpty();
        }
    }
    @Test void rejectUnprovenRepositoryUses() {
        for(String base:List.of(BASE.replace("repo=db","repo=other"),BASE.replace("repo=db","repo=copy(db)"),
                BASE.replace("repo=db","alias=db"),BASE.replace("repo=db","repo=db;this.repo=null"),
                BASE.replace("private Jpa","private static Jpa"),BASE.replace("repo.delete","other.delete"),
                BASE.replace("repo.delete","Store repo=null;repo.delete"),
                BASE.replace("repo.delete(item);","repo.delete(item);repo.delete(item);"),
                BASE.replace("delete(item)","delete(other)"),BASE.replace("delete(item)","delete()"),
                BASE.replace("delete(item)","delete(copy(item))"),
                BASE.replace("E,K","K,E"),BASE.replace("Contract<K,E>","Contract<E,K>"),
                BASE.replace("implements Contract","implements Port"),BASE.replace("JpaRepository<E,K> repo","Store repo"),
                BASE.replace("public void remove","public static void remove"),
                BASE.replace("public void remove","private void remove"),BASE.replace("package p","package q"))) {
            assertThat(bind("remove",PORT,CONTRACT,IMPL,base)).as(base).isEmpty();
        }
    }
    @Test void positionalVariablesMayHaveDifferentNames() {
        var base=BASE.replaceAll("\\bK\\b","ID").replaceAll("\\bE\\b","Value");
        var delete=bind("remove",PORT,CONTRACT,IMPL,base).orElseThrow();
        assertThat(delete.override()).isFalse();
        assertThat(delete.methodLine()).isEqualTo(8);
        assertThat(delete.invocation()).isEqualTo(9);
        assertThat(delete.assignment()).isEqualTo(6);
        assertThat(delete.repository()).isEqualTo("p.Store");
        assertThat(delete.operation()).isEqualTo("delete");
        var get=bind("load",PORT,CONTRACT,IMPL,base).orElseThrow();
        assertThat(get.override()).isTrue();
        assertThat(get.key()).isEqualTo("java.lang.Long");
        assertThat(get.entity()).isEqualTo("p.Item");
        assertThat(get.operation()).isEmpty();
        assertThat(get.invocation()).isZero();
    }
    @Test void rejectCompetingNamesAndUnknownBindings() {
        var port=new TypeSource("p.Port",PORT);
        var contract=new TypeSource("p.Contract",CONTRACT);
        var impl=new TypeSource("p.Impl",IMPL);
        var base=new TypeSource("p.Base",BASE);
        for(String missing:List.of("p.Contract","p.Port","p.Store","p.Item","p.Base")) {
            assertThat(GenericBinding.bind("load",port,contract,impl,base,Optional.empty(),
                    id->IDS.contains(id) && !id.endsWith(":"+missing))).as(missing).isEmpty();
        }
        for(String extra:List.of("java.class:p.Store","java.enum:p.Port","java.record:p.Item","java.interface:p.Long")) {
            assertThat(GenericBinding.bind("remove",port,contract,impl,base,Optional.empty(),
                    id->IDS.contains(id) || id.equals(extra))).as(extra).isEmpty();
        }
        for(String imports:List.of("import test.*;","import test.Item; import x.Item;",
                "import static p.Item;","import x.Item;","import test.Contract;","import x.Long;")) {
            assertThat(bind("load",PORT.replace("package p;","package p;"+imports),
                    CONTRACT,IMPL,BASE)).as(imports).isEmpty();
        }
    }
    @Test void crossPackageImports() {
        var impl=IMPL.replace("package p;","""
                package service;
                import p.Port;
                import p.Base;
                import data.Store;
                import model.Item;
                """);
        var port=PORT.replace("package p;","package p; import model.Item;");
        var b=GenericBinding.bind("load",new TypeSource("p.Port",port),new TypeSource("p.Contract",CONTRACT),
                new TypeSource("service.Impl",impl),new TypeSource("p.Base",BASE),Optional.empty(),IDS::contains).orElseThrow();
        assertThat(b.entity()).isEqualTo("model.Item");
        assertThat(b.repository()).isEqualTo("data.Store");
        assertThat(b.methodLine()).isEqualTo(13);
        assertThat(b.forward()).isEqualTo(10);
        assertThat(b.contractLine()).isEqualTo(1);
        assertThat(b.assignment()).isEqualTo(6);
        assertThat(b.declaration()).isEqualTo(4);
        assertThat(b.operation()).isEmpty();
    }
    @Test void malformedAndAmbiguousSources() {
        for(String invalid:List.of("","{}","invalid }","package p;","package p; enum Port {}",
                PORT+" interface Port2 {}",
                PORT.replace("Port","Port<A>"),
                PORT.replace("Port","Other"),
                PORT.replace("Long","long"),
                PORT.replace("Item","Item[]"),
                PORT.replace("Long","java.lang.Long"),
                PORT.replace("Item","? extends Item"),
                PORT.replace("Item","Unknown"),
                PORT.replace("Long,Item","Item"))) {
            assertThat(bind("load",invalid,CONTRACT,IMPL,BASE)).as(invalid).isEmpty();
        }
        for(String invalid:List.of(IMPL.replace("super(db);",""),
                IMPL.replace("super(db);","db=null;"),
                IMPL.replace("super(db);","super(db,db);"),
                IMPL.replace("super(db);","this();"),
                IMPL.replace("Store db)","Store... db)"),
                IMPL.replace("Store db)","Store<X> db)"),
                IMPL.replace("Store db)","Missing db)"),
                IMPL.replace("public Impl(","public <U> Impl("),
                IMPL.replace("public Item load","public <U> Item load"),
                IMPL.replace("Long key","Long... key"),
                IMPL.replace("implements Port","implements Port,Extra"))) {
            assertThat(bind("load",PORT,CONTRACT,invalid,BASE)).as(invalid).isEmpty();
        }
    }
    @Test void rejectAliasesAndHiddenMutations() {
        for(String base:List.of(BASE.replace("private Jpa","Jpa"),
                BASE.replace("import org.springframework.data.jpa.repository.JpaRepository;",""),
                BASE.replace("import org.springframework.data.jpa.repository.JpaRepository;","import other.*;"),
                BASE.replace("repo;","repo=null;"),
                BASE.replace("repo;","repo,other;"),
                BASE.replace("repo=db","repo+=db"),
                BASE.replace("this.repo=db;","db=null;this.repo=db;"),
                BASE.replace("this.repo=db;","if(flag) this.repo=db;"),
                BASE.replace("this.repo=db;","repo=db;"),
                BASE.replace("this.repo=db;","this.repo=(db);"),
                BASE.replace("this.repo=db;","this.repo=other.db;"),
                BASE.replace("this.repo=db;","this.repo=super.db;"),
                BASE.replace("public E load","void mutate(){repo=null;} public E load"),
                BASE.replace("public E load","void mutate(){(this.repo)=null;} public E load"),
                BASE.replace("public E load","void mutate(){((repo))=null;} public E load"),
                BASE.replace("implements Contract","extends Unknown implements Contract"),
                BASE.replace("public E load","void mutate(){this.repo=null;} public E load"),
                BASE.replace("Base(JpaRepository<E,K> db)","Base(JpaRepository<E,K> db, Store another)"),
                BASE.replace("Base(JpaRepository<E,K> db)","Base(JpaRepository db)"),
                BASE.replace("Base(JpaRepository<E,K> db)","Base(JpaRepository<K,E> db)"),
                BASE.replace("Base(JpaRepository<E,K> db)","Base(Store<E,K> db)"),
                BASE.replace("public Base(","public Base(){} public Base("),
                BASE.replace("public Base(","public <T> Base("),
                BASE.replace("abstract class","class"),
                BASE.replace("void remove(E item)","void remove(E repo)").replace("delete(item)","delete(repo)"),
                BASE.replace("repo.delete(item)","notify(repo.delete(item))"),
                BASE.replace("repo.delete(item)","this.repo.delete(item)"),
                BASE.replace("repo.delete(item)","repo.delete(item,flag)"))) {
            assertThat(bind("remove",PORT,CONTRACT,IMPL,base)).as(base).isEmpty();
        }
    }
    @Test void inheritedGetterWithNoOverride() {
        var impl=IMPL.replace("Item load","Item other");
        var get=bind("load",PORT,CONTRACT,impl,BASE).orElseThrow();
        assertThat(get.override()).isFalse();
        assertThat(get.methodLine()).isEqualTo(11);
        assertThat(get.invocation()).isEqualTo(11);
        assertThat(get.operation()).isEqualTo("getOne");
        assertThat(get.field()).isEqualTo("repo");
        assertThat(get.entity()).isEqualTo("p.Item");
        assertThat(get.key()).isEqualTo("java.lang.Long");
        assertThat(get.repository()).isEqualTo("p.Store");
    }
    @Test void requireConcreteRepositoryProof() {
        var binding=bind("remove",PORT,CONTRACT,IMPL,BASE).orElseThrow();
        var syntax=new JavaSourceRetrievalPlugin();
        var source="""
            package p;
            import org.springframework.data.jpa.repository.JpaRepository;
            interface Store extends JpaRepository<Item,Long> {}
            """;
        var valid=new TypeSource("p.Store",source);
        assertThat(syntax.accepts(binding,valid,IDS::contains)).isTrue();
        assertThat(syntax.accepts(binding,valid,id->false)).isFalse();
        assertThat(syntax.accepts(binding,new TypeSource("other.Store",source),IDS::contains)).isFalse();
        for(String invalid:List.of(
                source.replace("Store","Other"),
                source.replace("interface","class"),
                source.replace("Store extends","Store<T> extends"),
                source.replace("Item,Long","Long,Item"),
                source.replace("Item,Long","Other,Long"),
                source.replace("Item,Long","Item,Integer"),
                source.replace("Item,Long","Item"),
                source.replace("Item,Long","Item,Long,Other"),
                source.replace("Item,Long","Item,?"),
                source.replace("<Item,Long>",""),
                source.replace("JpaRepository","PagingRepository"),
                source.replace("> {}",">,Another {}"),
                source.replace("p;","p; import another.Item;"),
                source.replace("package p;","package q;"),
                "interface Store extends JpaRepository<Item,Long> {}","")) {
            var type=new TypeSource("p.Store",invalid);
            assertThat(syntax.accepts(binding,type,IDS::contains)).as(invalid).isFalse();
        }
    }
}
