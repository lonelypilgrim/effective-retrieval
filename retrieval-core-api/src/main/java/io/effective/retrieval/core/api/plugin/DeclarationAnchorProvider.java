package io.effective.retrieval.core.api.plugin;

/** Optional, local, syntax-backed anchor on already checked text. Zero means no unique confirmation. */
public interface DeclarationAnchorProvider {
    int declarationLine(String artifactId, String source, int storedStart);
}
