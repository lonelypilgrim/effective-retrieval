package io.effective.retrieval.index.lucene;

import org.apache.lucene.util.automaton.TooComplexToDeterminizeException;

/** The bounded Lucene compiler could not honor a structured search filter. */
public final class SearchFilterComplexityException extends RuntimeException {
    private final String control;

    SearchFilterComplexityException(String control, TooComplexToDeterminizeException cause) {
        super("Search filter exceeds the compiler work limit for " + control, cause);
        this.control = control;
    }

    /** The rejected control name, independent of the supplied filter value. */
    public String control() {
        return control;
    }
}
