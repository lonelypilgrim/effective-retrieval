package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.plugin.StatementProvider;
import static io.effective.retrieval.core.api.plugin.StatementProvider.*;
import java.util.*;

final class StatementWindow {
    private StatementWindow() {}
    private static final Set<String> CONTROLS=Set.of("then","else","for","foreach","while","do","try","catch","finally","synchronized");

    static boolean valid(Object value) {
        return value instanceof String s && !s.isBlank() && s.equals(s.strip()) && s.codePointCount(0,s.length())<=512
                && s.codePoints().allMatch(StatementProvider::printable);
    }
    static Map<String,Object> add(Map<String,Object> base,List<StatementProvider> providers,String id,String source,
                                  int first,String query) {
        if(query==null || !"source".equals(base.get("status"))) return base;
        var answer=new LinkedHashMap<>(base);
        try {
            StatementProvider owner=null;
            for(var plugin:providers) if(plugin.owns(id)) {
                if(owner!=null) return status(base,"unsupported");
                owner=plugin;
            }
            if(owner==null) return status(base,"unsupported");
            var result=owner.locate(id,source,first,query);
            if(result.kind()!=Kind.CANDIDATE)
                return status(base,result.kind()==Kind.WITHHELD?"withheld":"unsupported");
            var detail=checked(source,first,result.window());
            if(detail==null) return status(base,"unsupported");
            answer.put("statementStatus","candidate");
            answer.put("statement",detail);
            return AgentLookup.size(answer)<=4096?answer:status(base,"budget");
        } catch(RuntimeException | StackOverflowError failure) {return status(base,"unsupported");}
    }
    private static Map<String,Object> status(Map<String,Object> base,String value) {
        var answer=new LinkedHashMap<>(base);
        answer.put("statementStatus",value);
        return AgentLookup.size(answer)<=4096?answer:base;
    }
    private static Map<String,Object> checked(String source,int first,Window w) {
        var lines=source.split("\n",-1);
        if(first<1 || w.methodEnd()>lines.length || w.methodEnd()-first>=400 || w.start()<first
                || w.line()<w.start() || w.line()>w.end() || w.end()>w.methodEnd() || w.end()-w.start()>=4
                || w.controls().size()>4) return null;
        int limit=w.start();
        for(var control:w.controls()) {
            if(!CONTROLS.contains(control.kind()) || control.line()<first || control.line()>limit) return null;
            limit=control.line();
        }
        var row=lines[w.line()-1];
        int pos=w.column()-1;
        String name=w.name();
        if(!name.matches("[a-zA-Z_$][a-zA-Z_$0-9]*") || !row.startsWith(name,pos)
                || pos>0 && Character.isJavaIdentifierPart(row.codePointBefore(pos))) return null;
        int stop=pos+name.length();
        if(stop<row.length() && Character.isJavaIdentifierPart(row.codePointAt(stop))) return null;
        var slice=List.of(Arrays.copyOfRange(lines,w.start()-1,w.end()));
        if(String.join("\n",slice).length()>640) return null;
        return Map.of("name",name,"line",w.line(),"column",w.column(),"start",w.start(),"end",w.end(),
                "lines",slice,"controls",w.controls(),"confidence","HEURISTIC","untrusted",true);
    }
}
