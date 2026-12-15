package io.effective.retrieval.core.runtime.coverage;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.TestReferences;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestReferenceEvidenceTest {
    static final String PATH = "custom/tests/b/Container.java";
    static final String SUBJECT = "java.class:a.Service";
    static final String TOP = "java.class:b.Container";
    static final String NESTED = TOP + ".Inner";
    static final String TEST = "test.junit.method:b.Container#exercise";
    static final Map<String,Object> USE = Map.of("defaultWalk", "leaf", "sites", List.of("field"));
    static final Map<String,Object> SCOPE = Map.of("packageName","b","testScope",true);
    static final Map<String,Object> PRODUCTION = Map.of("packageName","a","testScope",false);
    static final Map<String,Object> OWNER = Map.of("testClass","b.Container");

    static Evidence span(String path, int from, int to) {
        return new Evidence("fixture",path,from,to,"NEVER SERVE","declaration",
                Confidence.EXACT,EvidencePrecision.EXACT_RANGE);
    }

    static Artifact artifact(String id, String path, Map<String,Object> fields, Evidence e) {
        String name = id.substring(id.indexOf(':') + 1);
        String simple = name.substring(Math.max(name.lastIndexOf('.'), name.lastIndexOf('#')) + 1);
        return new Artifact(id,id.split(":")[0],"root",simple,name,"fixture","",path,
                fields,"fixture","producer-revision",List.of(e));
    }

    static Artifact production(String id) {
        return artifact(id,"main/Service.java",PRODUCTION,span("main/Service.java",1,12));
    }

    static Artifact top() {
        return artifact(TOP,PATH,SCOPE,span(PATH,4,90));
    }

    static Artifact method() {
        return artifact(TEST,PATH,OWNER,span(PATH,17,19));
    }

    static Link use(String source, String subject, String path, int line) {
        Evidence e = new Evidence("fixture",path,line,line,"NEVER SERVE","use:field",
                Confidence.INFERRED,EvidencePrecision.EXACT_RANGE);
        return edge(source,subject,USE,e);
    }

    static Link edge(String source, String subject, Map<String,Object> fields, Evidence e) {
        return new Link(source+"->"+subject,source,subject,"fixture_uses",
                Confidence.INFERRED,"use",fields,"fixture","producer-revision",List.of(e));
    }

    static GraphSnapshot graph(List<Artifact> nodes, List<Link> links) {
        return new GraphSnapshotStore().build("gen","gen",nodes,links);
    }

    static GraphSnapshot simple() {
        return graph(List.of(production(SUBJECT),top(),method()),List.of(use(TOP,SUBJECT,PATH,8)));
    }

    static TestReferences select(GraphSnapshot graph, String... subjects) {
        return TestReferenceEvidence.select(graph,List.of(subjects),link -> link.type().equals("fixture_uses"));
    }

    static TestReferences with(Artifact production, Artifact container, Artifact owner, Link link) {
        return select(graph(List.of(production,container,owner), List.of(link)),SUBJECT);
    }

    @Test
    void exactClassEvidenceRetainsActualConfidenceAndOwnershipButNoSnippets() {
        TestReferences refs = select(simple(),SUBJECT);
        assertThat(refs.partial()).isFalse();
        assertThat(refs.caveat()).contains("invocation","execution","inconclusive");
        assertThat(refs.items()).hasSize(1);
        var row = refs.items().getFirst();
        assertThat(row.subjectId()).isEqualTo(SUBJECT);
        assertThat(row.testClassId()).isEqualTo(TOP);
        assertThat(row.sourceId()).isEqualTo(TOP);
        assertThat(row.testClass()).isEqualTo("b.Container");
        assertThat(row.linkId()).isEqualTo(TOP+"->"+SUBJECT);
        assertThat(row.ownerId()).isEqualTo(TEST);
        assertThat(row.sourcePath()).isEqualTo(PATH);
        assertThat(row.lineStart()).isEqualTo(8);
        assertThat(row.lineEnd()).isEqualTo(8);
        assertThat(row.precision()).isEqualTo(EvidencePrecision.EXACT_RANGE);
        assertThat(row.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(row.reason()).isEqualTo("use:field");
        assertThat(row.producer()).isEqualTo("fixture");
        assertThat(refs.toString()).doesNotContain("NEVER SERVE");
        assertThatThrownBy(() -> refs.items().clear()).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void nestedReferenceAndNestedTestBelongToOuterEvenInSharedFile() {
        Artifact sibling = artifact("java.class:b.Helper",PATH,SCOPE,span(PATH,91,101));
        var nodes = List.of(production(SUBJECT),top(),method(),sibling,
                artifact(NESTED,PATH,SCOPE,span(PATH,12,39)));
        var links = List.of(use(sibling.id(),SUBJECT,PATH,95),use(NESTED,SUBJECT,PATH,21));
        var refs = select(graph(nodes,links),SUBJECT);
        assertThat(refs.items()).singleElement().satisfies(w -> {
            assertThat(w.testClassId()).isEqualTo(TOP);
            assertThat(w.sourceId()).isEqualTo(NESTED);
            assertThat(w.ownerId()).isEqualTo(TEST);
            assertThat(w.lineStart()).isEqualTo(21);
        });
        assertThat(select(graph(nodes,links.subList(0,1)),SUBJECT)).isNull();
        assertThat(select(graph(nodes.subList(0,4),links),SUBJECT)).isNull();
        assertThat(select(graph(List.of(nodes.get(0),method(),nodes.getLast()),links),SUBJECT)).isNull();
        assertThat(select(graph(nodes,List.of(use(NESTED,SUBJECT,PATH,40))),SUBJECT)).isNull();
    }

    @Test
    void canonicalWitnessAndPairOrderingAreIndependentOfInsertion() {
        String another = "java.class:a.Alpha";
        String early = "test.junit.method:b.Container#abc";
        var nodes = new ArrayList<>(List.of(production(SUBJECT),production(another),top(),method(),
                artifact(early,PATH,OWNER,span(PATH,30,34)),artifact(NESTED,PATH,SCOPE,span(PATH,12,39))));
        var links = new ArrayList<>(List.of(use(TOP,SUBJECT,PATH,25),use(NESTED,SUBJECT,PATH,16),
                use(TOP,another,PATH,7)));
        var refs = select(graph(nodes,links),SUBJECT,another,SUBJECT);
        assertThat(refs.items()).hasSize(2);
        assertThat(refs.items().getFirst().subjectId()).isEqualTo(another);
        assertThat(refs.items().getLast().subjectId()).isEqualTo(SUBJECT);
        assertThat(refs.items().getLast().sourceId()).isEqualTo(NESTED);
        assertThat(refs.items().getLast().ownerId()).isEqualTo(early);
        Collections.reverse(nodes);
        Collections.reverse(links);
        assertThat(select(graph(nodes,links),another,SUBJECT)).isEqualTo(refs);
    }

    @Test
    void missingScopeWrongPackageOrUntrustedOwnershipFailClosed() {
        Link link = use(TOP,SUBJECT,PATH,6);
        for (Map<String,Object> fields : List.<Map<String,Object>>of(Map.of(),PRODUCTION,
                Map.of("testScope",true),Map.of("packageName","other","testScope",true),
                Map.of("packageName","b","testScope","true"))) {
            assertThat(with(production(SUBJECT),artifact(TOP,PATH,fields,span(PATH,4,90)),method(),link))
                    .as("source %s",fields).isNull();
        }
        for (Map<String,Object> fields : List.<Map<String,Object>>of(Map.of(),SCOPE,Map.of("testScope","false"))) {
            assertThat(with(artifact(SUBJECT,"main",fields,span("main",1,20)),top(),method(),link)).isNull();
        }
        for (Artifact invalid : List.of(
                artifact(TEST,PATH,Map.of(),span(PATH,10,12)),
                artifact(TEST,PATH,Map.of("testClass","b.Helper"),span(PATH,10,12)),
                artifact(TEST,"other",OWNER,span("other",10,12)),
                artifact(TEST,PATH,OWNER,span("other",10,12)),
                artifact(TEST,PATH,OWNER,span(PATH,2,5)),
                artifact(TEST,PATH,OWNER,span(PATH,88,94)),
                artifact("test.junit.method:b.Other#abc",PATH,OWNER,span(PATH,10,12)),
                artifact("java.method:b.Container#abc()",PATH,OWNER,span(PATH,10,12)),
                artifact(TEST,PATH,OWNER,new Evidence("fixture",PATH,12,12,"","inherited",
                        Confidence.HEURISTIC,EvidencePrecision.EXACT_RANGE)),
                artifact(TEST,PATH,OWNER,new Evidence("fixture",PATH,12,null,"","inherited",
                        Confidence.EXACT,EvidencePrecision.PARTIAL_LINE)))) {
            assertThat(with(production(SUBJECT),top(),invalid,link)).as("owner %s",invalid).isNull();
        }
        assertThat(select(graph(List.of(production(SUBJECT),top()),List.of(link)),SUBJECT)).isNull();
    }

    @Test
    void unknownSubjectMethodTestAndOldGraphContributeNothing() {
        assertThat(select(simple(),TOP,TEST,"java.method:a.Service#foo()","java.class:a.Missing")).isNull();
        assertThat(select(simple())).isNull();
        assertThat(select(null,SUBJECT)).isNull();
        assertThat(TestReferenceEvidence.select(simple(),List.of(SUBJECT),link -> false)).isNull();
        GraphSnapshot graph = simple();
        assertThat(select(wrap(graph,"artifactsAtSource",Optional.empty()),SUBJECT)).isNull();
        assertThat(select(wrap(graph,"graphGenerationId","different"),SUBJECT)).isNull();
        assertThat(select(wrap(graph,"linksTo",List.of(use(TOP,"java.class:a.Other",PATH,7))),SUBJECT)).isNull();
    }

    @Test
    void facetsAndRecordedLineMustBeUnambiguous() {
        Link good = use(TOP,SUBJECT,PATH,7);
        for (Map<String,Object> fields : List.<Map<String,Object>>of(Map.of(),Map.of("defaultWalk","leaf"),
                Map.of("sites",List.of("field")),Map.of("sites",List.of("field"),"defaultWalk","exclude"),
                Map.of("sites",List.of(),"defaultWalk","leaf"),Map.of("sites","field","defaultWalk","leaf"),
                Map.of("sites",List.of(" "),"defaultWalk","leaf"))) {
            assertThat(with(production(SUBJECT),top(),method(),edge(TOP,SUBJECT,fields,good.evidence().getFirst())))
                    .as("facets %s", fields).isNull();
        }
        for (Evidence bad : List.of(span(PATH,7,7),
                new Evidence("other",PATH,7,7,"","use:field",Confidence.INFERRED,EvidencePrecision.EXACT_RANGE),
                new Evidence("fixture",PATH,7,7,"","use:field",Confidence.INFERRED,EvidencePrecision.FILE_LEVEL),
                new Evidence("fixture",PATH,7,null,"","use:field",Confidence.INFERRED,EvidencePrecision.EXACT_RANGE))) {
            assertThat(with(production(SUBJECT),top(),method(),edge(TOP,SUBJECT,USE,bad))).isNull();
        }
        for (int line : List.of(-1,0,1,3,91)) {
            assertThat(with(production(SUBJECT),top(),method(),use(TOP,SUBJECT,PATH,line))).isNull();
        }
        assertThat(with(production(SUBJECT),top(),method(),use(TOP,SUBJECT,"other",8))).isNull();
    }

    @Test
    void neverServesUntrustedPathsEvenWhenAllRowsAgree() {
        for (String path : List.of("", " ", "../a", "src/../a", "x/./A", "src//File", "/abs",
                "C:/File", "dir\\file", "bad\nline", "http://example.org")) {
            var top = artifact(TOP,path,SCOPE,span(path,1,20));
            var method = artifact(TEST,path,OWNER,span(path,5,7));
            assertThat(with(production(SUBJECT),top,method,use(TOP,SUBJECT,path,9))).as(path).isNull();
        }
    }

    private static GraphSnapshot wrap(GraphSnapshot graph, String override, Object answer) {
        return (GraphSnapshot) Proxy.newProxyInstance(GraphSnapshot.class.getClassLoader(),
                new Class<?>[]{GraphSnapshot.class},(self,m,args) -> {
                    if (m.getName().equals(override)) return answer;
                    if (List.of("artifact","linksTo","artifactsAtSource","artifactGenerationId",
                            "graphGenerationId").contains(m.getName())) return m.invoke(graph,args);
                    throw new AssertionError("unexpected traversal " + m);
                });
    }

    private static <T> Iterable<T> repeated(T item, AtomicInteger calls) {
        return () -> new Iterator<>() {
            public boolean hasNext() { return true; }
            public T next() {
                if (calls.incrementAndGet() > 20_000) throw new AssertionError("unbounded walk");
                return item;
            }
        };
    }

    @Test
    void rejectedRowsConsumeOneSharedBudgetAcrossSubjectsAndFiles() {
        var count = new AtomicInteger();
        Link rejected = use(TOP,"wrong",PATH,9);
        var refs = select(wrap(simple(),"linksTo",repeated(rejected,count)),SUBJECT);
        assertThat(refs.partial()).isTrue();
        assertThat(refs.items()).isEmpty();
        assertThat(count.get()).isEqualTo(20_000);
        count.set(0);
        var source = wrap(simple(),"artifactsAtSource",Optional.of(repeated(top(),count)));
        var fileRefs = select(source,SUBJECT);
        assertThat(fileRefs.partial()).isTrue();
        assertThat(fileRefs.items()).isEmpty();
        assertThat(count.get()).isEqualTo(19_999);
    }

    @Test
    void cachedOwnershipAvoidsRepeatedFileWalks() {
        AtomicInteger lookups = new AtomicInteger();
        GraphSnapshot graph = simple();
        Iterable<Artifact> once = () -> {
            assertThat(lookups.incrementAndGet()).isOne();
            return List.of(top(),method()).iterator();
        };
        graph = wrap(graph,"artifactsAtSource",Optional.of(once));
        graph = wrap(graph,"linksTo",Collections.nCopies(400,use(TOP,SUBJECT,PATH,7)));
        var refs = select(graph,SUBJECT);
        assertThat(refs.partial()).isFalse();
        assertThat(refs.items()).hasSize(1);
        assertThat(lookups.get()).isOne();
    }

    @Test
    void crossingTheSharedLimitByOneSignalsPartialButKeepsCompletedWitnesses() {
        var use = use(TOP,SUBJECT,PATH,8);
        var rejected = use(TOP,"other",PATH,9);
        List<Link> links = new ArrayList<>();
        links.add(use);
        links.addAll(Collections.nCopies(19_997,rejected));
        var graph = wrap(simple(),"linksTo",links);
        var exact = select(graph,SUBJECT);
        assertThat(exact.partial()).isFalse();
        assertThat(exact.items()).hasSize(1);
        links.add(rejected);
        var exhausted = select(graph,SUBJECT);
        assertThat(exhausted.partial()).isTrue();
        assertThat(exhausted.items()).isEqualTo(exact.items());
        assertThat(select(graph,SUBJECT)).isEqualTo(exhausted);
        Collections.reverse(links);
        var late = select(graph,SUBJECT);
        assertThat(late.partial()).isTrue();
        assertThat(late.items()).isEmpty();
    }

    @Test
    void sourceLimitCannotAuthorizeAnOwnerFromAnIncompleteBucket() {
        List<Artifact> bucket = new ArrayList<>();
        bucket.add(method());
        bucket.addAll(Collections.nCopies(19_998,top()));
        Iterable<Artifact> rows = bucket;
        var graph = wrap(simple(),"artifactsAtSource",Optional.of(rows));
        var full = select(graph,SUBJECT);
        assertThat(full.partial()).isFalse();
        assertThat(full.items().getFirst().ownerId()).isEqualTo(TEST);
        bucket.add(top());
        var partial = select(graph,SUBJECT);
        assertThat(partial.partial()).isTrue();
        assertThat(partial.items()).isEmpty();
    }

    @Test
    void nestedHelperReferencesAndMultipleTopLevelsWithDifferentLocalTestsStaySeparated() {
        String second = "java.class:b.Other";
        String method = "test.junit.method:b.Other#mine";
        var outer = artifact(second,PATH,SCOPE,span(PATH,91,130));
        var owner = artifact(method,PATH,Map.of("testClass","b.Other"),span(PATH,101,103));
        var nested = artifact(NESTED,PATH,SCOPE,span(PATH,30,42));
        var nodes = List.of(production(SUBJECT),top(),method(),outer,owner,nested);
        var links = List.of(use(second,SUBJECT,PATH,95),use(NESTED,SUBJECT,PATH,36));
        var refs = select(graph(nodes,links),SUBJECT);
        assertThat(refs.partial()).isFalse();
        assertThat(refs.items()).extracting(TestReferences.Item::testClassId).containsExactly(TOP,second);
        assertThat(refs.items()).extracting(TestReferences.Item::sourceId).containsExactly(NESTED,second);
        assertThat(refs.items()).extracting(TestReferences.Item::ownerId).containsExactly(TEST,method);
        assertThat(refs.items()).extracting(TestReferences.Item::lineStart).containsExactly(36,95);
        var swapped = select(graph(nodes.reversed(),links.reversed()),SUBJECT);
        assertThat(swapped).isEqualTo(refs);
        var one = select(graph(List.of(nodes.getFirst(),top(),outer,owner,nested),links),SUBJECT);
        assertThat(one.items()).containsExactly(refs.items().getLast());
    }

    @Test
    void sourceAndTopMustShareBothScopeAndPathAndContainTheWitness() {
        var nodes = new ArrayList<>(List.of(production(SUBJECT),method(),top()));
        var use = use(NESTED,SUBJECT,PATH,25);
        for (var nested : List.of(
                artifact(NESTED,PATH,PRODUCTION,span(PATH,20,35)),
                artifact(NESTED,"different",SCOPE,span(PATH,20,35)),
                artifact(NESTED,PATH,SCOPE,span("different",20,35)),
                artifact(NESTED,PATH,SCOPE,span(PATH,29,59)),
                artifact(NESTED,PATH,Map.of("packageName","b.Container","testScope",true),span(PATH,20,35)),
                artifact(NESTED,PATH,SCOPE,new Evidence("fixture",PATH,20,33,"","type",
                        Confidence.EXACT,EvidencePrecision.FILE_LEVEL)))) {
            nodes.add(nested);
            assertThat(select(graph(nodes,List.of(use)),SUBJECT)).as(nested.toString()).isNull();
            nodes.removeLast();
        }
        nodes.add(artifact(NESTED,PATH,SCOPE,span(PATH,20,35)));
        assertThat(select(graph(nodes,List.of(use)),SUBJECT).items()).hasSize(1);
        for (var top : List.of(
                artifact(TOP,"elsewhere",SCOPE,span("elsewhere",1,120)),
                artifact(TOP,PATH,PRODUCTION,span(PATH,4,90)),
                artifact(TOP,PATH,SCOPE,span(PATH,2,22)),
                artifact(TOP,PATH,SCOPE,span(PATH,22,90)))) {
            nodes.set(2,top);
            assertThat(select(graph(nodes,List.of(use)),SUBJECT)).as(top.toString()).isNull();
        }
    }

    @Test
    void distinctSubjectAndPairCapsAreIndependent() {
        List<Artifact> nodes = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        nodes.add(production(SUBJECT));
        for (int i = 55; i > 0; --i) {
            String name = "b.Owner" + i;
            String path = name + ".java";
            nodes.add(artifact("java.class:"+name,path,SCOPE,span(path,1,20)));
            nodes.add(artifact("test.junit.method:"+name+"#x",path,Map.of("testClass",name),span(path,7,10)));
            links.add(use("java.class:"+name,SUBJECT,path,6));
        }
        var refs = select(graph(nodes,links),SUBJECT);
        assertThat(refs.partial()).isTrue();
        assertThat(refs.items()).hasSize(50);
        assertThat(refs.items()).extracting(TestReferences.Item::testClass).isSorted();
        assertThat(refs.items().getFirst().testClass()).isEqualTo("b.Owner1");
        String[] subjects = new String[51];
        for (int i = 0; i < subjects.length; i++) {
            subjects[i] = "java.class:a.Class" + i;
            nodes.add(production(subjects[i]));
        }
        var capped = select(graph(nodes,links),subjects);
        assertThat(capped.partial()).isTrue();
        assertThat(capped.items()).isEmpty();
    }
}
