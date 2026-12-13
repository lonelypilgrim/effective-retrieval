package com.example.gt;

/** Calls overloaded methods on a Calculator receiver. */
public class OverloadUser {

    private final Calculator calculator = new Calculator();

    /** OVERLOAD_DIFF_ARITY: add(1, 2) — unique by arity (2 args), ground truth add(int,int). */
    public int diffArity() {
        return calculator.add(1, 2);
    }

    /** OVERLOAD_SAME_ARITY: combine("x") — ground truth combine(String); same arity as combine(int). */
    public String sameArity() {
        return calculator.combine("x");
    }
}
