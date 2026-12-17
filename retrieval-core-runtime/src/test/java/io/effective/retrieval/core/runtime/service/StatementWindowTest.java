package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.plugin.StatementProvider;
import static io.effective.retrieval.core.api.plugin.StatementProvider.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

class StatementWindowTest {
    String id="method:Example#execute()";
    String source="private header\nexecute(){\nif(ready)\n  service\n    .save(image);\n}\nOUTSIDE";
    String question="Where do we save an image?";
    Map<String,Object> base=Map.of("line",2,"path","a","lines",List.of("execute(){"),"status","source");
    Control c=new Control("then",3);
    Window window=new Window("save",5,6,4,5,6,List.of(c));
    Result hit=new Result(Kind.CANDIDATE,window);
    class Stub implements StatementProvider {
        int calls;
        boolean owns=true;
        Result answer=hit;
        @Override public boolean owns(String key) {return owns && key.equals(id);}
        @Override public Result locate(String key,String text,int start,String q) {
            assertThat(key).isEqualTo(id);
            assertThat(text).isNotEmpty();
            assertThat(start).isEqualTo(2);
            assertThat(q).isEqualTo(question);
            calls++;
            return answer;
        }
    }
    Stub stub=new Stub();
    Map<String,Object> deliver(String text,Map<String,Object> response,StatementProvider... providers) {
        return StatementWindow.add(response,List.of(providers),id,text,2,question);
    }
    void rejected(Window w) {
        stub.answer=new Result(Kind.CANDIDATE,w);
        var out=deliver(source,base,stub);
        assertThat(out).as(w.toString()).containsEntry("statementStatus","unsupported");
        assertThat(out).containsAllEntriesOf(base);
        assertThat(out).doesNotContainKey("statement");
        assertThat(out.toString()).doesNotContain("OUTSIDE","private header");
    }
    @Test void validQuestion() {
        assertThat(StatementWindow.valid(question)).isTrue();
        assertThat(StatementWindow.valid("😃".repeat(512))).isTrue();
        assertThat(StatementWindow.valid("é".repeat(512))).isTrue();
        assertThat(StatementWindow.valid("查找保存图像")).isTrue();
        assertThat(StatementWindow.valid(null)).isFalse();
        assertThat(StatementWindow.valid(2)).isFalse();
        assertThat(StatementWindow.valid(Map.of())).isFalse();
        for(String q:List.of(""," "," leading","trailing ","x".repeat(513),"😃".repeat(513),"x\tx","x\nx",
                "a\rb","a\u2028b","a\u2029b","a\u007fb","a\u202eb","a\ud800b","a\ue000b","a\u0378b"))
            assertThat(StatementWindow.valid(q)).as(q).isFalse();
    }
    @Test void resultCannotSmuggleOptionalWindow() {
        assertThrows(IllegalArgumentException.class,()->new Result(Kind.CANDIDATE,null));
        assertThrows(IllegalArgumentException.class,()->new Result(Kind.UNSUPPORTED,window));
        assertThrows(IllegalArgumentException.class,()->new Result(Kind.WITHHELD,window));
        assertThrows(IllegalArgumentException.class,()->new Result(null,null));
        assertThat(UNSUPPORTED.window()).isNull();
        assertThat(WITHHELD.window()).isNull();
        var mutable=new ArrayList<Control>();
        var record=new Window("save",5,6,4,5,6,mutable);
        mutable.add(c);
        assertThat(record.controls()).isEmpty();
    }
    @Test void onlyOneMatchingOwnerMayRun() {
        assertThat(deliver(source,base)).containsEntry("statementStatus","unsupported");
        var duplicate=new Stub();
        assertThat(deliver(source,base,duplicate,stub)).containsEntry("statementStatus","unsupported");
        assertThat(stub.calls).isZero();
        assertThat(duplicate.calls).isZero();
        duplicate.owns=false;
        assertThat(deliver(source,base,duplicate,stub)).containsEntry("statementStatus","candidate");
        assertThat(stub.calls).isOne();
        assertThat(duplicate.calls).isZero();
        stub.owns=false;
        assertThat(deliver(source,base,stub,duplicate)).containsEntry("statementStatus","unsupported");
        assertThat(stub.calls).isOne();
    }
    @Test void ownershipAndLocatorExceptionsDoNotEscape() {
        Stub broken=new Stub() {
            @Override public boolean owns(String key) {throw new IllegalStateException("private failure");}
        };
        Stub failed=new Stub() {
            @Override public Result locate(String key,String text,int start,String q) {throw new IllegalArgumentException("private failure");}
        };
        stub.answer=null;
        for(var p:List.of(broken,failed,stub)) {
            var answer=deliver(source,base,p);
            assertThat(answer).containsEntry("statementStatus","unsupported");
            assertThat(answer).doesNotContainKey("statement");
            assertThat(answer).containsAllEntriesOf(base);
            assertThat(answer.toString()).doesNotContain("private failure");
        }
    }
    @Test void distinctOutcomesPreserveMethod() {
        stub.answer=UNSUPPORTED;
        assertThat(deliver(source,base,stub)).containsEntry("statementStatus","unsupported");
        stub.answer=WITHHELD;
        var withheld=deliver(source,base,stub);
        assertThat(withheld).containsEntry("statementStatus","withheld");
        assertThat(withheld).containsAllEntriesOf(base);
        assertThat(withheld).doesNotContainKey("statement");
        var error=Map.<String,Object>of("status","error","error","response_limit");
        assertThat(deliver(source,error,stub)).isSameAs(error);
        assertThat(stub.calls).isEqualTo(2);
        assertThat(StatementWindow.add(base,List.of(stub),id,source,2,null)).isSameAs(base);
        assertThat(stub.calls).isEqualTo(2);
    }
    @Test void readOnlyDisplayComesFromSource() {
        var out=deliver(source,base,stub);
        assertThat(out).containsAllEntriesOf(base);
        assertThat(out).containsEntry("statementStatus","candidate");
        assertThat(out).containsOnlyKeys("status","path","line","lines","statementStatus","statement");
        assertThat(base).doesNotContainKey("statement");
        var detail=(Map<?,?>)out.get("statement");
        assertThat(detail.get("line")).isEqualTo(5);
        assertThat(detail.get("column")).isEqualTo(6);
        assertThat(detail.get("name")).isEqualTo("save");
        assertThat(detail.get("start")).isEqualTo(4);
        assertThat(detail.get("end")).isEqualTo(5);
        assertThat(detail.get("lines")).isEqualTo(List.of("  service","    .save(image);"));
        assertThat(detail.get("controls")).isEqualTo(List.of(c));
        assertThat(detail.get("untrusted")).isEqualTo(true);
        assertThat(detail.get("confidence")).isEqualTo("HEURISTIC");
        assertThat(detail).hasSize(9);
        assertThat(out.toString()).doesNotContain("OUTSIDE","private header",question);
        assertThat(AgentLookup.size(out)).isLessThanOrEqualTo(4096);
    }
    @Test void refuseForgedCoordinates() {
        rejected(new Window("save",5,6,1,5,6,List.of()));
        rejected(new Window("save",5,6,3,7,7,List.of()));
        rejected(new Window("save",5,6,4,7,6,List.of()));
        rejected(new Window("save",5,6,4,5,8,List.of()));
        rejected(new Window("save",5,6,4,5,4,List.of()));
        rejected(new Window("save",5,6,4,4,6,List.of()));
        rejected(new Window("save",5,6,6,6,6,List.of()));
        rejected(new Window("save",5,7,4,5,6,List.of()));
        rejected(new Window("save",5,-1,4,5,6,List.of()));
        rejected(new Window("delete",5,6,4,5,6,List.of()));
        rejected(new Window("sav",5,6,4,5,6,List.of()));
        rejected(new Window("ave",5,7,4,5,6,List.of()));
        rejected(new Window("save(",5,6,4,5,6,List.of()));
        rejected(new Window("",5,6,4,5,6,List.of()));
        rejected(new Window("save",5,6,4,5,6,List.of(c,c,c,c,c)));
        for(var bad:List.of(new Control("then",1),new Control("else",7),new Control("catch",6),
                           new Control("private",3),new Control("unless",4)))
            rejected(new Window("save",5,6,4,5,6,List.of(bad)));
    }
    @Test void widthCap() {
        var shortBody=source.replace("service","a".repeat(600));
        var longBody=source.replace("service","a".repeat(641));
        assertThat(deliver(shortBody,base,stub)).containsEntry("statementStatus","candidate");
        assertThat(deliver(longBody,base,stub)).containsEntry("statementStatus","unsupported");
        stub.answer=new Result(Kind.CANDIDATE,new Window("save",5,6,4,5,402,List.of()));
        assertThat(deliver(source+"\n".repeat(405),base,stub)).containsEntry("statementStatus","unsupported");
    }
    @Test void exactSerializedByteBoundAndNoSourceLoss() {
        int space=4096-AgentLookup.size(deliver(source,base,stub));
        var padded=new LinkedHashMap<>(base);
        padded.put("pad","");
        int available=4096-AgentLookup.size(deliver(source,padded,stub));
        assertThat(available).isLessThan(space);
        padded.put("pad","x".repeat(available));
        var full=deliver(source,padded,stub);
        assertThat(full).containsEntry("statementStatus","candidate");
        assertThat(AgentLookup.size(full)).isEqualTo(4096);
        padded.put("pad","x".repeat(available)+"é");
        var fallback=deliver(source,padded,stub);
        assertThat(fallback).containsAllEntriesOf(padded);
        assertThat(fallback).containsEntry("statementStatus","budget");
        assertThat(fallback).doesNotContainKey("statement");
        assertThat(AgentLookup.size(fallback)).isLessThan(4096);
        padded.put("pad","");
        padded.put("pad","x".repeat(4096-AgentLookup.size(padded)));
        assertThat(AgentLookup.size(padded)).isEqualTo(4096);
        assertThat(deliver(source,padded,stub)).isEqualTo(padded);
        stub.answer=WITHHELD;
        assertThat(deliver(source,padded,stub)).isEqualTo(padded);
        stub.answer=UNSUPPORTED;
        assertThat(deliver(source,padded,stub)).isEqualTo(padded);
    }
}
