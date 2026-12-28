package io.effective.retrieval.core.api.plugin;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Link;
import java.util.List;

/** Optional local proof on checked source. A request may retain syntax only until the read returns. */
public interface InvocationProvider {
    record Token(int evidenceIndex,int line,int column) {}
    /** Independent source observations have no graph proof or evidence index. */
    record Observation(Artifact caller,Artifact callee,Token token) {}
    default List<Observation> recover(java.util.Map<Artifact,String> callers,java.util.Map<Artifact,String> targets,
                                      java.util.function.Predicate<String> indexed) {
        throw new IllegalArgumentException("evidence_unavailable");
    }
    enum TestRole {
        STUB("stub","mockito_when"), INTERACTION("interaction","mockito_verify"),
        ANNOTATION("mock","mock_annotation"), FACTORY("mock","mock_factory"),
        SETUP("fixture","setup"), HELPER("fixture","helper"),
        EXERCISE("exercise_candidate","direct_construction"), UNKNOWN("unknown","uncertain");
        private final String role,reason;
        TestRole(String role,String reason) { this.role=role; this.reason=reason; }
        public String role() { return role; }
        public String reason() { return reason; }
    }
    /** Optional static intent for one verified token. Identity is independently checked by the caller. */
    default TestRole testRole(Artifact caller,String source,Artifact target,Token token,boolean checkedTest) {
        return TestRole.UNKNOWN;
    }
    default InvocationProvider forRequest() { return this; }
    /** Explicit annotation names on this method, fully spelled or from unique single-type imports. */
    default java.util.Set<String> annotationNames(Artifact method,String source) { return java.util.Set.of(); }
    int methodLine(Artifact method,String source);
    List<Token> invocations(Artifact caller,String source,Artifact target,Link edge);
}
