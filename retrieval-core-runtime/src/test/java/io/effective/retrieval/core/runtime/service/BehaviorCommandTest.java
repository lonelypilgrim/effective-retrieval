package io.effective.retrieval.core.runtime.service;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.*;
import org.junit.jupiter.api.io.TempDir;
import io.effective.retrieval.core.runtime.service.LocalEmbeddings.Failure;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

class BehaviorCommandTest {
    @Test void policyParsing() {
        var env=new HashMap<String,String>();
        assertThrows(IllegalArgumentException.class,()->BehaviorCommand.options(env::get));
        env.put("ER_BEHAVIOR_HOME","relative");
        assertThrows(IllegalArgumentException.class,()->BehaviorCommand.options(env::get));
        env.put("ER_BEHAVIOR_HOME","/a/../b");
        assertThrows(IllegalArgumentException.class,()->BehaviorCommand.options(env::get));
        env.put("ER_BEHAVIOR_HOME","/private/area");
        var options=BehaviorCommand.options(env::get);
        assertThat(options.home()).isEqualTo(Path.of("/private/area"));
        assertThat(options.partial()).isFalse();
        assertThat(options.threshold()).isZero();
        env.put("ER_BEHAVIOR_PARTIAL","true");
        env.put("ER_BEHAVIOR_THRESHOLD","8192");
        options=BehaviorCommand.options(env::get);
        assertThat(options.partial()).isTrue();
        assertThat(options.threshold()).isEqualTo(8192);
        for(String invalid:List.of("0","-1","+1"," ","1.2","8193","9223372036854775807","0100")) {
            env.put("ER_BEHAVIOR_THRESHOLD",invalid);
            assertThrows(IllegalArgumentException.class,()->BehaviorCommand.options(env::get));
        }
        env.put("ER_BEHAVIOR_THRESHOLD","1");
        env.put("ER_BEHAVIOR_PARTIAL","false");
        assertThat(BehaviorCommand.options(env::get).threshold()).isOne();
        for(String invalid:List.of("0","1","TRUE"," true","")) {
            env.put("ER_BEHAVIOR_PARTIAL",invalid);
            assertThrows(IllegalArgumentException.class,()->BehaviorCommand.options(env::get));
        }
    }
    @Test @EnabledOnOs(value=OS.LINUX,architectures={"amd64","x86_64"})
    void operatorSurfaceCannotPurgeWrongHome(@TempDir Path temp) throws Exception {
        var root=Files.createDirectory(temp.toRealPath().resolve("root"));
        var home=Files.createDirectory(temp.toRealPath().resolve("private"));
        var mode=java.nio.file.attribute.PosixFilePermissions.fromString("rwx------");
        Files.setPosixFilePermissions(home,mode);
        Files.setPosixFilePermissions(root,mode);
        var env=new HashMap<>(Map.of("EFFECTIVE_RETRIEVAL_ROOT",root.toString(),"ER_BEHAVIOR_HOME",home.toString()));
        for(String invalid:List.of("destroy","REFRESH","","init extra")) {
            var response=BehaviorCommand.run(new String[]{invalid},env::get);
            assertThat(response).containsKey("error");
            assertThat(response.toString()).doesNotContain(home.toString());
        }
        assertThat(BehaviorCommand.run(new String[]{"init","other"},env::get)).containsKey("error");
        assertThat(BehaviorCommand.run(new String[]{},env::get)).containsKey("error");
        assertThat(BehaviorCommand.run(new String[]{"purge"},env::get)).containsEntry("error","invalid_store");
        assertThat(home).isEmptyDirectory();
        assertThat(BehaviorCommand.run(new String[]{"init"},env::get)).containsEntry("status","initialized");
        assertThat(BehaviorCommand.run(new String[]{"init"},env::get)).containsEntry("error","invalid_store");
        assertThat(BehaviorCommand.run(new String[]{"purge"},env::get)).containsEntry("status","purged");
        assertThat(home.resolve("vectors").resolve(BehaviorStore.MARKER)).exists();
        assertThat(BehaviorCommand.run(new String[]{"status"},env::get)).containsKey("error");
        assertThat(BehaviorCommand.run(new String[]{"refresh"},env::get)).containsKey("error");
        env.remove("EFFECTIVE_RETRIEVAL_ROOT");
        assertThat(BehaviorCommand.run(new String[]{"purge"},env::get)).containsKey("error");
        assertThat(BehaviorCommand.run(new String[]{"watch"},env::get)).containsKey("error");
    }
    @Test void repeatedSavesCoalesceAfterQuietPeriod() {
        var batch=new BehaviorBatch();
        assertThat(batch.due(0,null)).isFalse();
        assertThat(batch.due(0,"g1")).isFalse();
        assertThat(batch.due(1000,"g2")).isFalse();
        assertThat(batch.due(1900,"g3")).isFalse();
        assertThat(batch.due(3899,"g3")).isFalse();
        assertThat(batch.due(3900,"g3")).isTrue();
        batch.committed("g3");
        assertThat(batch.due(5900,"g3")).isFalse();
        assertThat(batch.due(10000,"g3")).isFalse();
        assertThat(batch.due(25000,"g3")).isFalse();
        assertThat(batch.due(25001,"g4")).isFalse();
        assertThat(batch.due(27001,"g4")).isTrue();
    }
    @Test void countTriggerDoesNotCountPolls() {
        var batch=new BehaviorBatch();
        for(int i=1;i<=7;i++) {
            assertThat(batch.due(i*200,"g"+i)).isFalse();
            assertThat(batch.due(i*200+100,"g"+i)).isFalse();
        }
        assertThat(batch.due(1600,"g8")).isTrue();
        batch.committed("g9");
        assertThat(batch.due(1800,"g9")).isFalse();
        assertThat(batch.due(9000,"g9")).isFalse();
        assertThat(batch.due(9400,"g10")).isFalse();
        assertThat(batch.due(11500,"g10")).isTrue();
    }
    @Test void maxAttemptBoundAppliesAfterBusyOrUnavailable() {
        var batch=new BehaviorBatch();
        assertThat(batch.due(10,"g1")).isFalse();
        assertThat(batch.due(2010,"g1")).isTrue();
        assertThat(batch.due(6000,null)).isFalse();
        assertThat(batch.due(14000,"g2")).isFalse();
        assertThat(batch.due(15009,"g2")).isFalse();
        assertThat(batch.due(15010,"g2")).isTrue();
        assertThat(batch.due(15100,null)).isFalse();
        assertThat(batch.due(15500,"g3")).isTrue();
        batch.committed("g3");
        assertThat(batch.due(21000,"g4")).isFalse();
    }
    @Test void retryAfterContentionCoalescesToLatestPublication() {
        var now=new AtomicLong();
        var current=new AtomicReference<>("a");
        var events=new ArrayList<Map<String,Object>>();
        var calls=new AtomicInteger();
        BehaviorBatch.watch(now::get,()->now.get()>8000,current::get,()->{
            if(calls.incrementAndGet()==1) {
                current.set("b");
                throw new Failure("busy");
            }
            return Map.of("generation",current.get(),"encoded",1);
        },events::add,()->now.addAndGet(250));
        assertThat(calls.get()).isEqualTo(2);
        assertThat(events).hasSize(2);
        assertThat(events.getFirst()).containsEntry("error","busy");
        assertThat(events.getLast()).containsEntry("generation","b");
    }
    @Test void stopOnWithdrawalOrBadCache() {
        for(String code:List.of("denied","invalid_store","policy_mismatch","invalid_cache","cancelled")) {
            var now=new AtomicLong();
            var events=new ArrayList<Map<String,Object>>();
            var failure=assertThrows(Failure.class,()->BehaviorBatch.watch(now::get,()->now.get()>3000,
                    ()->"first",()->{throw new Failure(code);},events::add,()->now.addAndGet(250)));
            assertThat(failure.getMessage()).isEqualTo(code);
            assertThat(events).isEmpty();
            assertThat(now.get()).isBetween(2000L,2250L);
        }
    }
    @Test void noSpinOnStaleOrFailedRefresh() {
        var now=new AtomicLong();
        var events=new ArrayList<Map<String,Object>>();
        BehaviorBatch.watch(now::get,()->now.get()>=5200,()->"a",
                ()->{throw new Failure("unavailable");},events::add,()->now.addAndGet(250));
        assertThat(events.size()).isBetween(1,4);
        assertThat(events).allMatch(e->e.get("error").equals("unavailable"));
    }
    @Test void operatorRequiresAnIdenticalFreshPublication() {
        BehaviorCommand.requireFresh("FRESH","same","same");
        for(String state:List.of("INVALID","UNKNOWN","STALE","FAILED","CURRENT","NOT_INDEXED","PARTIAL")) {
            var failure=assertThrows(Failure.class,()->BehaviorCommand.requireFresh(state,"old","old"));
            assertThat(failure.getMessage()).as(state).isEqualTo("stale");
        }
        var mismatch=assertThrows(Failure.class,()->BehaviorCommand.requireFresh("FRESH","a","b"));
        assertThat(mismatch.getMessage()).isEqualTo("stale");
        assertThrows(Failure.class,()->BehaviorCommand.requireFresh(null,"same","same"));
        assertThrows(Failure.class,()->BehaviorCommand.requireFresh("FRESH",null,null));
    }
    @Test void commandParsesOneStrictQueryObjectBeforeSearch() {
        var answer=BehaviorCommand.parse("{\"query\":\"read\\nlogs\",\"limit\":3,\"cutoff\":0.1}");
        assertThat(answer).hasSize(3);
        assertThat(answer.get("query")).isEqualTo("read\nlogs");
        assertThat(answer.get("limit")).isEqualTo(3);
        assertThat(answer.get("cutoff")).isEqualTo(0.1);
        for(String raw:List.of("null","[]","42","{","true","\"ok\"","{}{}","{} false","",
                "{\"query\":\"foo\",\"query\":\"bar\"}","{\"x\":{\"a\":false,\"a\":true}}")){
            var failure=assertThrows(Failure.class,()->BehaviorCommand.parse(raw));
            assertThat(failure.getMessage()).as(raw).isEqualTo("invalid_request");
            assertThat(failure.getCause()).isNull();
        }
    }
    @Test void missingOrInvalidOperatorConfigurationIsNotRuntimeFailure() {
        var env=new HashMap<String,String>();
        for(String setting:List.of("","relative","/home/example/../private","/valid")) {
            env.put("ER_BEHAVIOR_HOME",setting);
            assertThat(BehaviorCommand.run(new String[]{"status"},env::get)).containsEntry("error","invalid_request");
        }
        for(String root:List.of("","relative","/project/../other")) {
            env.put("EFFECTIVE_RETRIEVAL_ROOT",root);
            assertThat(BehaviorCommand.run(new String[]{"init"},env::get)).containsEntry("error","invalid_request");
        }
        env.put("EFFECTIVE_RETRIEVAL_ROOT","/project");
        env.put("ER_BEHAVIOR_PARTIAL","sometimes");
        assertThat(BehaviorCommand.run(new String[]{"query","{}"},env::get)).containsEntry("error","invalid_request");
    }
}
