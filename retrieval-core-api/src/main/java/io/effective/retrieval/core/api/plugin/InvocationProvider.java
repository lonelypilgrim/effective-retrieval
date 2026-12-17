package io.effective.retrieval.core.api.plugin;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Link;
import java.util.List;

/** Optional local proof on checked source. A request may retain syntax only until the read returns. */
public interface InvocationProvider {
    record Token(int evidenceIndex,int line,int column) {}
    default InvocationProvider forRequest() { return this; }
    /** Explicit annotation names on this method, fully spelled or from unique single-type imports. */
    default java.util.Set<String> annotationNames(Artifact method,String source) { return java.util.Set.of(); }
    int methodLine(Artifact method,String source);
    List<Token> invocations(Artifact caller,String source,Artifact target,Link edge);
}
