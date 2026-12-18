package io.effective.retrieval.core.api.plugin;

import io.effective.retrieval.core.api.model.Artifact;
import java.util.*;
import java.util.function.Predicate;

/** Ephemeral facts on checked source. Implementations never read the filesystem. */
public interface ServiceSyntax {
    record Marker(String name,int line) {}
    record Use(String field,String type,int declaration,String operation,int line,int column,boolean ambiguous) {}
    record Member(List<String> signature,boolean concrete,List<Marker> annotations,List<Use> uses) {
        public Member {
            signature=List.copyOf(signature);
            annotations=List.copyOf(annotations);
            uses=List.copyOf(uses);
        }
    }
    Optional<Member> inspect(Artifact method,String source,Predicate<String> exists);
    record TypeSource(String name,String source) {}
    record Binding(String repository,String marker,String key,String entity,boolean override,int forward,
                   int assignment,String field,int declaration,String operation,int invocation,int contractLine,int methodLine) {}
    interface Generic {
        Optional<Binding> bind(String method,TypeSource port,TypeSource contract,TypeSource impl,TypeSource base,Optional<TypeSource> parent,Predicate<String> exists);
        boolean accepts(Binding binding,TypeSource repository,Predicate<String> exists);
        boolean unary(Artifact method,String source,Use site);
    }
    interface Wiring {
        Optional<String> marker(String qualifiedName);
    }
    interface Tables {
        record Location(int entityLine,int tableLine) {}
        Optional<Location> explicitTable(Artifact entity,String source,String tableId);
        default Optional<Location> explicitTable(Artifact entity,String source,String tableId,Predicate<String> indexed) {
            return explicitTable(entity,source,tableId);
        }
    }
}
