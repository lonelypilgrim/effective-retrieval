package org.example.matrix;

/**
 * A second outer type whose nested {@code Inner} shares the final simple segment {@code Inner} with
 * {@link Outer.Inner} — the final-segment collision row ({@code foo(Outer.Inner)} vs
 * {@code foo(Other.Inner)} both key to {@code [Inner]}).
 */
public class Other {

    /** A nested type whose final simple segment collides with {@link Outer.Inner}. */
    public static class Inner {
    }
}
