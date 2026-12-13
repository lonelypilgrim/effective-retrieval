package com.example.gt;

/**
 * Overload categories. {@code add} has three arities (OVERLOAD_DIFF_ARITY can pick a unique candidate
 * by arity). {@code combine} has two SAME-arity overloads differing only by parameter type
 * (OVERLOAD_SAME_ARITY — the current resolver cannot disambiguate by type).
 */
public class Calculator {

    public int add(int a) {
        return a;
    }

    public int add(int a, int b) {
        return a + b;
    }

    public int add(int a, int b, int c) {
        return a + b + c;
    }

    public String combine(int value) {
        return Integer.toString(value);
    }

    public String combine(String value) {
        return value;
    }
}
