package com.example.gt;

/** The second implementor of {@link Formatter} (so the 064 single-implementor redirect does NOT fire). */
public class LowerFormatter implements Formatter {

    @Override
    public String format(String input) {
        return input.toLowerCase();
    }
}
