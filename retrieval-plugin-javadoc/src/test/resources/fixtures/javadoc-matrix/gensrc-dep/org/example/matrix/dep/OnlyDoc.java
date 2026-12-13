package org.example.matrix.dep;

/**
 * A type that is DOCUMENTED but whose source is deliberately kept OUT of the {@code src/} root the
 * java-source test extractor indexes (it lives under {@code gensrc-dep/} and is fed to javadoc only).
 * It exercises {@code javadoc.documents_unresolved} ("no java.* match") for real.
 */
public class OnlyDoc {

    /**
     * A documented method with no indexed {@code java.method} counterpart.
     *
     * @return nothing
     */
    public String orphan() {
        return "";
    }
}
