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
    /** Receiver facts only. Never use these as proof of an override signature. */
    default List<Use> receiverUses(Artifact method,String source,Predicate<String> exists) {
        return inspect(method,source,exists).filter(Member::concrete).map(Member::uses).orElse(List.of());
    }
    /** Confirm a previously extracted field use against a single graph observation. */
    default boolean qualifiedObservation(Artifact method,String source,Use use,
                                         io.effective.retrieval.core.api.model.Evidence evidence) {
        return false;
    }
    default Optional<Dispatch> dispatch() { return Optional.empty(); }
    interface Dispatch {
        /** Empty port checks an interface declaration. Otherwise require a direct implementation. */
        boolean matches(Artifact method,String source,String port,Predicate<String> indexed);
        Optional<Receiver> receiver(Artifact caller,String source,String port,String operation,int line,int column,
                                    Predicate<String> indexed);
    }
    record Domain(String entity,String parent,int line) {}
    interface Repository {
        Optional<Domain> domain(String qualified,String source);
    }
    record TypeSource(String name,String source) {}
    record Binding(String repository,String marker,String key,String entity,boolean override,int forward,
                   int assignment,String field,int declaration,String operation,int invocation,int contractLine,int methodLine) {}
    interface Generic {
        Optional<Binding> bind(String method,TypeSource port,TypeSource contract,TypeSource impl,TypeSource base,Optional<TypeSource> parent,Predicate<String> exists);
        boolean accepts(Binding binding,TypeSource repository,Predicate<String> exists);
        boolean unary(Artifact method,String source,Use site);
    }
    /** Recognize a method mapping from a resolved annotation name. */
    interface Mapping {
        boolean supports(String qualifiedName);
    }
    record Receiver(String field,int line,String marker,String annotation,String qualifier) {}
    interface Wiring {
        /** Recognize the resolved marker and literal annotation, in that order. */
        default Optional<java.util.function.BiPredicate<String,String>> injection() { return Optional.empty(); }
        Optional<String> marker(String qualifiedName);
    }
    interface Tables {
        /** Only return a table line when the name literal itself was verified. */
        default Optional<Location> explicitTableLiteral(Artifact entity,String source,String id,Predicate<String> indexed) {
            return Optional.empty();
        }
        record Location(int entityLine,int tableLine) {}
        record Spelling(Location location,String name) {}
        /** Exact original table name and its source literal, only after verifying the indexed ID. */
        default Optional<Spelling> spelling(Artifact entity,String source,String id,Predicate<String> indexed) {
            return Optional.empty();
        }
        Optional<Location> explicitTable(Artifact entity,String source,String tableId);
        default Optional<Location> explicitTable(Artifact entity,String source,String tableId,Predicate<String> indexed) {
            return explicitTable(entity,source,tableId);
        }
    }
}
