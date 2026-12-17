package io.effective.retrieval.core.api.plugin;

import java.util.List;

/** Optional, advisory invocation location in one checked method. Physical coordinates are one-based. */
public interface StatementProvider {
    enum Kind { CANDIDATE, WITHHELD, UNSUPPORTED }
    record Control(String kind,int line) {}
    record Window(String name,int line,int column,int start,int end,int methodEnd,List<Control> controls) {
        public Window {controls=List.copyOf(controls);}
    }
    record Result(Kind kind,Window window) {
        public Result {
            if(kind==null || (kind==Kind.CANDIDATE)!=(window!=null)) throw new IllegalArgumentException();
        }
    }
    Result UNSUPPORTED=new Result(Kind.UNSUPPORTED,null);
    Result WITHHELD=new Result(Kind.WITHHELD,null);
    boolean owns(String artifactId);
    Result locate(String artifactId,String source,int storedStart,String question);

    static boolean printable(int cp) {
        return cp!=0x2028 && cp!=0x2029 && switch(Character.getType(cp)) {
            case Character.CONTROL,Character.FORMAT,Character.PRIVATE_USE,Character.SURROGATE,Character.UNASSIGNED -> false;
            default -> true;
        };
    }
}
