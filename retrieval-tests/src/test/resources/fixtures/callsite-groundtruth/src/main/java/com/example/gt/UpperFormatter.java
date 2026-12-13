package com.example.gt;

/** One of two implementors of {@link Formatter}. */
public class UpperFormatter implements Formatter {

    @Override
    public String format(String input) {
        return input.toUpperCase();
    }
}
