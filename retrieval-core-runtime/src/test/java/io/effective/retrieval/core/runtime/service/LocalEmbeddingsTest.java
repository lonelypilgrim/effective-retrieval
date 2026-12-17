package io.effective.retrieval.core.runtime.service;

import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.LocalEmbeddings.*;
import io.effective.retrieval.core.runtime.service.EmbeddingDocuments.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.*;
import org.junit.jupiter.api.io.TempDir;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

@EnabledOnOs(value=OS.LINUX,architectures={"amd64","x86_64"})
class LocalEmbeddingsTest {
    @TempDir Path temp;
    Path project,grant,source;
    static final String KIND="java.method";
    static final String SECRET="never-include-123";
    static final String CODE="class Fixture { void work(){} }\n";
    final RetrievalRuntimeFactory factory=RetrievalRuntimeFactory.withPlugins(List.of());
    AgentProject session;
    RetrievalService service;
    BooleanSupplier cancel=()->false;
    EmbeddingDocuments provider=new EmbeddingDocumentsTest().provider;

    void mode(Path p,String s) throws Exception {
        Files.setPosixFilePermissions(p,PosixFilePermissions.fromString(s));
    }
    @BeforeEach void setup() throws Exception {
        project=Files.createDirectory(temp.toRealPath().resolve(SECRET));
        source=Files.writeString(Files.createDirectories(project.resolve("src/main/java")).resolve("Fixture.java"),CODE);
        grant=Files.createDirectory(temp.resolve("area")).toRealPath().resolve("policy");
        Files.writeString(grant,ResponseJson.toJsonRaw(Map.of("project",project.toString(),"kind",KIND,
                "scope","indexed-java","encoder","qwen","expires",System.currentTimeMillis()/1000+1800)));
        mode(grant.getParent(),"rwx------");
        mode(grant,"rw-------");
        service=factory.create(project);
        session=new AgentProject(project,service::loadStoredIndex,Map.of(),List.of(),p->p.endsWith(".java"),p->false);
    }
    @AfterEach void close() {service.release();}
    void index() throws Exception {
        service.indexProject(project);
        var gen=io.effective.retrieval.core.runtime.index.GenerationPublication.inspect(project).generation();
        assertThat(gen).isNotBlank();
        session=new AgentProject(project,p->new io.effective.retrieval.core.api.model.RetrievalStatus(gen,gen,
                "FRESH",List.of(),"SUCCEEDED",p.toString(),null,null,null,null,null,null,null),
                Map.of(),List.of(),p->p.endsWith(".java"),p->false);
        try(var paths=Files.walk(project)) {
            for(Path f:paths.toList()) mode(f,Files.isDirectory(f)?"rwx------":"rw-------");
        }
    }
    Result invoke() {
        return LocalEmbeddings.encode(session,factory,grant,KIND,List.of(SECRET),30000,cancel);
    }
    void error(String code,org.junit.jupiter.api.function.Executable action) {
        var failure=assertThrows(Failure.class,action);
        assertThat(failure.getMessage()).isEqualTo(code);
        assertThat(failure.toString()).doesNotContain(SECRET);
        assertThat(failure.getCause()).isNull();
        assertThat(failure.getStackTrace()).isEmpty();
        assertThat(failure.getSuppressed()).isEmpty();
    }
    @Test void noNativeLaunchOnMissingGrantOrMissingPublication() throws Exception {
        error("unavailable",this::invoke);
        Files.delete(grant);
        error("denied",this::invoke);
        assertThat(session.valid()).isTrue();
        assertThat(session.project(Map.of())).containsEntry("freshness","MISSING");
    }
    @Test void cancelBeforeAuthorization() {
        cancel=()->true;
        error("cancelled",this::invoke);
    }
    @Test void denyCodeRank() throws Exception {
        Files.writeString(grant,Files.readString(grant).replace("qwen","coderank"));
        error("denied",this::invoke);
    }
    @Test void runtimeFailureDoesNotLeak() {
        cancel=()->{throw new IllegalStateException(SECRET);};
        error("denied",this::invoke);
    }
    @Test void absentProjectionKeepsBaselineWorking() throws Exception {
        index();
        error("unavailable",this::invoke);
        assertThat(session.project(Map.of())).containsEntry("freshness","FRESH");
    }
    String read(LocalEmbeddings.Read<String> callback) {
        return LocalEmbeddings.checked(session,grant,KIND,30000,cancel,callback);
    }
    @Test void checkedSnapshotRequiresMatchingSource() throws Exception {
        index();
        assertThat(read((tree,authority,check)->{
            assertThat(tree.required("src/main/java/Fixture.java")).isEqualTo(CODE);
            assertThat(tree.generation()).isNotBlank();
            assertThat(authority.identity()).isNotBlank();
            check.run();
            return "done";
        })).isEqualTo("done");
        Files.writeString(source,CODE.replace("work","edit"));
        error("unavailable",()->read((tree,authority,check)->{throw new AssertionError();}));
    }
    @Test void changeThenRestoreDuringEncodeStillRevokes() throws Exception {
        index();
        error("revoked",()->read((tree,authority,check)->{
            Files.writeString(source,CODE.replace("work","edit"));
            Files.writeString(source,CODE);
            check.run();
            throw new AssertionError();
        }));
    }
    @Test void changeOnReturnDiscardsValue() throws Exception {
        index();
        error("revoked",()->read((tree,authority,check)->{
            check.run();
            Files.writeString(source,CODE+"// new\n");
            return SECRET;
        }));
    }
    @Test void grantRemovedAtReturnDiscardsValue() throws Exception {
        index();
        error("revoked",()->read((tree,authority,check)->{
            check.run();
            Files.delete(grant);
            return SECRET;
        }));
    }
    @Test void checkedCallbackDeadlineAndCancel() throws Exception {
        index();
        var stop=new java.util.concurrent.atomic.AtomicBoolean();
        cancel=stop::get;
        error("cancelled",()->read((tree,authority,check)->{
            check.run();
            stop.set(true);
            check.run();
            throw new AssertionError();
        }));
    }
    @Test void checkedCallbackFailuresAreRedacted() throws Exception {
        index();
        error("unavailable",()->read((tree,authority,check)->{
            throw new IllegalStateException(SECRET);
        }));
        error("invalid_response",()->read((tree,authority,check)->{
            throw new Failure("invalid_response");
        }));
    }
    @Test void roleAndRepresentationSeparation() {
        String query=LocalEmbeddings.querySpace();
        String method=LocalEmbeddings.documentSpace(provider);
        String changedOwner=LocalEmbeddings.documentSpace(new EmbeddingDocuments("other",provider.projection()));
        var newKind=new EmbeddingDocumentsTest.Provider(provider.owner(),"other","other");
        String changedKind=LocalEmbeddings.documentSpace(new EmbeddingDocuments(provider.owner(),newKind));
        assertThat(query).isEqualTo(LocalEmbeddings.querySpace());
        assertThat(method).isEqualTo(LocalEmbeddings.documentSpace(provider));
        assertThat(List.of(query,method,changedOwner,changedKind)).doesNotHaveDuplicates();
        assertThat(query).doesNotContain(QwenProtocol.PREFIX);
        assertThat(method).doesNotContain(provider.owner());
    }
    @Test void orderedReturnContainsNoRawInput() {
        var docs=List.of(new Document("a","Foo.java",42,55,SECRET),new Document("b","Foo.java",56,63,"second"));
        var items=new Inventory(docs,List.of("x"));
        var first=new LocalEmbeddings.Vector(7,new float[]{1});
        var second=new LocalEmbeddings.Vector(21,new float[]{2});
        var query=new LocalEmbeddings.Vector(41,new float[]{3});
        var result=LocalEmbeddings.result("gen",provider,items,List.of(first,second,query));
        assertThat(result.generation()).isEqualTo("gen");
        assertThat(result.documentSpace()).isEqualTo(LocalEmbeddings.documentSpace(provider));
        assertThat(result.querySpace()).isEqualTo(LocalEmbeddings.querySpace());
        assertThat(result.documents()).hasSize(2);
        assertThat(result.excluded()).containsExactly("x");
        var a=result.documents().getFirst();
        assertThat(a.id()).isEqualTo("a");
        assertThat(a.path()).isEqualTo("Foo.java");
        assertThat(a.start()).isEqualTo(42);
        assertThat(a.end()).isEqualTo(55);
        assertThat(a.digest()).isNotEqualTo(result.documents().getLast().digest());
        assertThat(a.digest()).isEqualTo(LocalEmbeddings.hash(SECRET));
        assertThat(a.vector()).isSameAs(first);
        assertThat(result.documents().getLast().vector()).isSameAs(second);
        assertThat(result.queries()).containsExactly(query);
        assertThat(result.toString()).doesNotContain(SECRET,"Foo.java");
        assertThat(a.toString()).doesNotContain(SECRET,"Foo.java");
        assertThrows(UnsupportedOperationException.class,()->result.documents().clear());
        assertThrows(UnsupportedOperationException.class,()->result.queries().clear());
    }
    @Test void immutableVector() {
        float[] data={0.4f,0.9f};
        var vector=new LocalEmbeddings.Vector(5,data);
        data[0]=7f;
        vector.values()[1]=6f;
        assertThat(vector.tokens()).isEqualTo(5);
        assertThat(vector.values()).containsExactly(0.4f,0.9f);
        assertThat(vector.toString()).isEqualTo("Vector");
    }

    @Test void oversizedQueryListIsRejectedEvenWithoutProvider() throws Exception {
        index();
        var tooMany=Collections.nCopies(129,SECRET);
        error("input_limit",()->LocalEmbeddings.encode(session,factory,grant,KIND,tooMany,30000,cancel));
        assertThat(session.project(Map.of())).containsEntry("freshness","FRESH");
    }
    @Test void authorizationTakesPrecedenceOverQueryValidation() throws Exception {
        Files.delete(grant);
        var tooMany=Collections.nCopies(129,SECRET);
        error("denied",()->LocalEmbeddings.encode(session,factory,grant,KIND,tooMany,30000,cancel));
    }

    @Test void nullQuestionsRespectInputBoundsBeforeLaunch() throws Exception {
        index();
        var invalid=new ArrayList<String>();
        invalid.add(SECRET);
        invalid.add(null);
        error("input_limit",()->LocalEmbeddings.encode(session,factory,grant,KIND,invalid,30000,cancel));
        error("input_limit",()->LocalEmbeddings.encode(session,factory,grant,KIND,null,30000,cancel));
        assertThat(session.valid()).isTrue();
    }
}
