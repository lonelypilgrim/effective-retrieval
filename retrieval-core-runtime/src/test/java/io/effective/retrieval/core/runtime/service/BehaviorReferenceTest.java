package io.effective.retrieval.core.runtime.service;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.*;
import org.junit.jupiter.api.io.TempDir;
import static org.assertj.core.api.Assertions.assertThat;
import io.effective.retrieval.core.runtime.service.LocalEmbeddings.Failure;
import io.effective.retrieval.core.runtime.service.EmbeddingDocuments.*;

@EnabledOnOs(value=OS.LINUX,architectures={"amd64","x86_64"})
class BehaviorReferenceTest {
    @TempDir Path temp;
    final BehaviorIndexTest setup=new BehaviorIndexTest();
    AtomicInteger inference=new AtomicInteger();
    AtomicLong time=new AtomicLong();
    AgentReferences references;
    BehaviorSearch search;
    String id="java.method:Fixture#work()";
    String path="src/main/java/Fixture.java";
    String query="where is work done";
    Map<String,Object> args=Map.of("query",query);
    Runnable during=()->{};
    AgentReferences registry() {
        var lookup=new AgentLookup(setup.fixture.session,r->{throw new AssertionError();},
                (q,c)->{throw new AssertionError();});
        return new AgentReferences(lookup,(a,b,c)->0,true,true,time::get);
    }
    BehaviorSearch handler(AgentReferences refs) {
        return new BehaviorSearch(setup.index,refs,(text,check)->{
            inference.incrementAndGet();
            assertThat(text).isEqualTo(query);
            during.run();
            check.run();
            return BehaviorSnapshotTest.vector(2,0);
        });
    }
    @BeforeEach void setup() throws Exception {
        setup.temp=temp;
        setup.setup();
        var doc=new Document(id,path,1,1,"prepared text","work()");
        setup.inventory=new Inventory(List.of(doc),List.of());
        setup.refresh();
        references=registry();
        search=handler(references);
    }
    @AfterEach void close() {setup.close();}
    @SuppressWarnings("unchecked")
    Map<String,Object> top(Map<String,Object> page) {
        assertThat(page).containsEntry("status","candidates");
        assertThat(AgentLookup.size(page)).isLessThanOrEqualTo(4096);
        var rows=(List<Map<String,Object>>)page.get("rows");
        assertThat(rows).hasSize(1);
        return rows.getFirst();
    }
    String ref() {
        var row=top(search.search(args));
        assertThat(row).containsEntry("sourceRole","lead");
        assertThat(row).containsEntry("id",id).containsEntry("path",path);
        assertThat(row.get("sourceRef").toString()).matches("[a-f0-9]{32}");
        return row.get("sourceRef").toString();
    }
    Map<String,Object> read(String token) {return references.open(Map.of("ref",token));}
    @Test void leadIsRecheckedWithoutRunningQueryAgain() {
        String token=ref();
        assertThat(references.size()).isOne();
        assertThat(inference.get()).isOne();
        var result=read(token);
        assertThat(result).containsEntry("status","source").containsEntry("sourceRole","lead");
        assertThat(result).containsEntry("line",1).containsEntry("id",id);
        assertThat(result).containsEntry("untrusted",true);
        assertThat(result.get("lines").toString()).contains("void work").doesNotContain("prepared text");
        assertThat(read(token)).isEqualTo(result);
        assertThat(inference.get()).isOne();
        assertThat(references.open(Map.of("ref",token,"line",1))).containsEntry("error","invalid_request");
        assertThat(references.cite(Map.of("ref",token,"role","declaration"))).containsEntry("error","stale_reference");
        assertThat(references.cite(Map.of("ref",token,"role","lead"))).containsEntry("error","invalid_request");
        assertThat(inference.get()).isOne();
        assertThat(read(token)).isEqualTo(result);
    }
    @Test void commandCoordinatesWithoutSessionHandles() {
        var cli=handler(null);
        var result=top(cli.search(args));
        assertThat(result).doesNotContainKeys("sourceRef","sourceRole");
        var mcp=new HashMap<>(top(search.search(args)));
        mcp.remove("sourceRef");
        mcp.remove("sourceRole");
        assertThat(mcp).isEqualTo(result);
        assertThat(inference.get()).isEqualTo(2);
    }
    @Test void sessionLifetimeAndReset() {
        var token=ref();
        assertThat(registry().open(Map.of("ref",token))).containsEntry("error","stale_reference");
        assertThat(read(token)).containsEntry("status","source");
        time.set(TimeUnit.MINUTES.toNanos(10));
        assertThat(read(token)).containsEntry("error","stale_reference");
        assertThat(references.size()).isZero();
        var another=ref();
        references.clear();
        assertThat(read(another)).containsEntry("error","stale_reference");
        assertThat(inference.get()).isEqualTo(2);
    }
    @Test void revokedGrantDisablesQueryAndLead() throws Exception {
        String token=ref();
        Files.delete(setup.lease);
        assertThat(read(token)).containsEntry("error","stale_reference");
        assertThat(search.search(args)).containsEntry("error","denied");
        assertThat(inference.get()).isOne();
        assertThat(setup.active).exists();
    }
    @Test void changedAndRestoredWorkingSourceCannotReopen() throws Exception {
        String token=ref();
        var source=setup.fixture.source;
        String text=Files.readString(source);
        Files.writeString(source,text+"// changed\n");
        Files.writeString(source,text);
        assertThat(read(token)).containsEntry("error","stale_reference");
        assertThat(search.search(args)).containsEntry("error","stale");
        assertThat(inference.get()).isOne();
    }
    @Test void changedThresholdInvalidatesOldHandles() {
        String token=ref();
        setup.create(false,128).refresh(()->false);
        assertThat(read(token)).containsEntry("error","stale_reference");
        assertThat(search.search(args)).containsEntry("error","stale");
        assertThat(inference.get()).isOne();
    }
    @Test void noInferenceOnInvalidArgumentsOrStaleCache() {
        assertThat(search.search(Map.of())).containsEntry("error","invalid_request");
        assertThat(search.search(Map.of("query",query,"unknown",true))).containsEntry("error","invalid_request");
        assertThat(inference.get()).isZero();
        BehaviorStore.locked(setup.fixture.project,setup.home,s->{s.purge();return true;});
        assertThat(search.search(args)).containsEntry("error","stale");
        assertThat(inference.get()).isZero();
        assertThat(references.size()).isZero();
    }
    @Test void noPendingLeakAfterChangesAtDelivery() {
        during=()->{
            try {Files.delete(setup.lease);}
            catch(Exception failure) {throw new AssertionError(failure);}
        };
        var answer=search.search(args);
        assertThat(answer).containsEntry("error","revoked");
        assertThat(answer).doesNotContainKeys("rows","sourceRef");
        assertThat(references.size()).isZero();
        assertThat(inference.get()).isOne();
    }
    @Test void nativeErrorsRedactedAndDeterministicPreviewUnaffected() throws Exception {
        var token=ordinary();
        during=()->{throw new Failure("timeout");};
        var answer=search.search(args);
        assertThat(answer).containsEntry("error","timeout");
        assertThat(answer.toString()).doesNotContain(query,temp.toString());
        assertThat(references.size()).isOne();
        assertThat(read(token)).containsEntry("sourceRole","preview");
        BehaviorStore.locked(setup.fixture.project,setup.home,store->{
            assertThat(search.search(args)).containsEntry("error","busy");
            assertThat(read(token)).containsEntry("sourceRole","preview");
            return null;
        });
        Files.writeString(setup.active,"broken");
        assertThat(search.search(args)).containsEntry("error","invalid_cache");
        assertThat(read(token)).containsEntry("sourceRole","preview");
        Files.delete(setup.lease);
        assertThat(search.search(args)).containsEntry("error","denied");
        assertThat(read(token)).containsEntry("sourceRole","preview");
        assertThat(inference.get()).isOne();
    }
    String ordinary() {
        var answer=references.lookup(Map.of("query",path,"mode","file","references",true));
        assertThat(answer).doesNotContainKey("error");
        var rows=(List<?>)answer.get("rows");
        var row=(Map<?,?>)rows.getFirst();
        return row.get("sourceRef").toString();
    }
    @Test void semanticStatementOpenDoesNotInferOrConferCitation() throws Exception {
        var token=ref();
        var request=Map.<String,Object>of("ref",token,"statementQuery","load data");
        var base=read(token);
        assertThat(base).doesNotContainKey("statementStatus");
        var answer=references.open(request);
        assertThat(answer).containsAllEntriesOf(base);
        assertThat(answer).containsEntry("statementStatus","unsupported");
        assertThat(answer).doesNotContainKey("statement");
        assertThat(references.open(Map.of("ref",token,"statementQuery","load data","line",2)))
                .containsEntry("error","invalid_request");
        assertThat(references.cite(Map.of("ref",token,"role","declaration","statementQuery","load data")))
                .containsEntry("error","invalid_request");
        assertThat(references.cite(Map.of("ref",token,"role","declaration"))).containsEntry("error","stale_reference");
        assertThat(references.open(request)).isEqualTo(answer);
        assertThat(inference.get()).isOne();
        Files.delete(setup.lease);
        assertThat(references.open(request)).containsEntry("error","stale_reference");
        assertThat(references.size()).isZero();
        assertThat(inference.get()).isOne();
    }
    private void withLocator(Runnable intervention) {
        var lookup=new AgentLookup(setup.fixture.session,r->{throw new AssertionError();},
                (q,c)->{throw new AssertionError();});
        var locator=new io.effective.retrieval.core.api.plugin.StatementProvider() {
            @Override public boolean owns(String key) {return key.equals(id);}
            @Override public Result locate(String key,String source,int start,String q) {
                assertThat(key).isEqualTo(id);
                assertThat(source).isEqualTo(LocalEmbeddingsTest.CODE);
                assertThat(start).isEqualTo(1);
                assertThat(q).isEqualTo("save work");
                intervention.run();
                return WITHHELD;
            }
        };
        references=new AgentReferences(lookup,(a,b,c)->0,true,true,time::get,List.of(locator));
        search=handler(references);
    }
    @Test void withdrawalWhileComputingHintBlocksEvenTheOrdinaryWindow() throws Exception {
        withLocator(()->{
            try {Files.delete(setup.lease);}
            catch(Exception failure) {throw new AssertionError(failure);}
        });
        var token=ref();
        assertThat(references.size()).isOne();
        var out=references.open(Map.of("ref",token,"statementQuery","save work"));
        assertThat(out).containsEntry("error","stale_reference");
        assertThat(out).containsOnlyKeys("status","error","next");
        assertThat(out.toString()).doesNotContain(id,path,"save work","Fixture");
        assertThat(references.size()).isZero();
        assertThat(inference.get()).isOne();
        assertThat(setup.lease).doesNotExist();
        assertThat(setup.active).exists();
        assertThat(read(token)).containsEntry("error","stale_reference");
    }
    @Test void restoredMethodBytesDuringHintDoNotResurrectTheGrant() {
        withLocator(()->{
            try {
                Files.writeString(setup.fixture.source,"unpublished");
                Files.writeString(setup.fixture.source,LocalEmbeddingsTest.CODE);
            } catch(Exception failure) {throw new AssertionError(failure);}
        });
        var token=ref();
        var out=references.open(Map.of("ref",token,"statementQuery","save work"));
        assertThat(out).containsEntry("error","stale_reference");
        assertThat(out).containsOnlyKeys("status","error","next");
        assertThat(out.toString()).doesNotContain(id,path,"save work","unpublished","Fixture");
        assertThat(references.size()).isZero();
        assertThat(inference.get()).isOne();
        assertThat(read(token)).containsEntry("error","stale_reference");
    }
    @Test void expirationDuringHintWithholdsSourceAndSuggestion() {
        withLocator(()->time.set(TimeUnit.MINUTES.toNanos(10)));
        var token=ref();
        var out=references.open(Map.of("ref",token,"statementQuery","save work"));
        assertThat(out).containsEntry("error","stale_reference");
        assertThat(out).containsOnlyKeys("status","error","next");
        assertThat(out.toString()).doesNotContain(id,path,"save work","Fixture");
        assertThat(time.get()).isEqualTo(TimeUnit.MINUTES.toNanos(10));
        assertThat(references.size()).isZero();
        assertThat(inference.get()).isOne();
        assertThat(read(token)).containsEntry("error","stale_reference");
    }
}
