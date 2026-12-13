package com.example.gt;

/**
 * TERNARY_RECEIVER (feature 304): the receiver is a conditional expression. Both branches have the
 * same type, so the ideal target is unambiguous under Java's own rules — the only question is whether
 * the resolver types a ternary at all, or treats it as an untypeable expression and gives up.
 */
public class TernaryUser {

    private final Battery primary = new Battery();
    private final Battery backup = new Battery();

    /** Ideal target: {@code Battery#charge()}. */
    public int viaTernary(boolean useBackup) {
        return (useBackup ? backup : primary).charge();
    }
}
