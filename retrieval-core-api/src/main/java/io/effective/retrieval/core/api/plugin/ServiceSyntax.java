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
    interface Wiring {
        Optional<String> marker(String qualifiedName);
    }
    interface Tables {
        record Location(int entityLine,int tableLine) {}
        Optional<Location> explicitTable(Artifact entity,String source,String tableId);
    }
}
