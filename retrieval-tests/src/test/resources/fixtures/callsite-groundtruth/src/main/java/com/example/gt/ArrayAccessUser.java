package com.example.gt;

/**
 * ARRAY_ACCESS_RECEIVER (feature 304): the receiver is an array element. Typing it requires stripping
 * one array dimension from the field's declared type — a step a resolver that only handles plain
 * declared types skips.
 */
public class ArrayAccessUser {

    private final Battery[] cells = {new Battery()};

    /** Ideal target: {@code Battery#charge()}. */
    public int viaArrayAccess() {
        return cells[0].charge();
    }
}
