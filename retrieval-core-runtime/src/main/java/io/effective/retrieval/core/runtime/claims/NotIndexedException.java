package io.effective.retrieval.core.runtime.claims;

/**
 * Feature 321 (research D7): there is no snapshot at all.
 *
 * <p>Deliberately distinct from a LOADED BUT EMPTY index, which is NOT an error: an empty index
 * evaluates normally and every reference honestly yields {@code SUBJECT_NOT_FOUND}, carrying a
 * batch-level {@code check_facts.empty_index} diagnostic so fifty honest not-founds do not read as
 * "your claims are wrong" when the truth is "there is nothing indexed". Conflating the two is what
 * the plan gate flagged as Critical.
 */
public final class NotIndexedException extends RuntimeException {

    public static final String CODE = "check_facts.not_indexed";

    public NotIndexedException() {
        super("no graph snapshot is loaded; index the project before checking facts");
    }
}
