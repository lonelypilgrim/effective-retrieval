package io.effective.retrieval.core.api.plugin;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Link;

/** Optional proof of an exact test-to-method identity on a byte-checked local publication. */
public interface TestIdentityProvider {
    boolean matches(Artifact test,Artifact method,Link sibling,int declarationLine,java.util.Set<String> annotations);
}
