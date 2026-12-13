package org.example.matrix;

import java.util.List;

/**
 * The matrix API surface. Each method exercises one param-type normalization row so the generated
 * Javadoc HTML drives the {@code documents}-link resolution matrix. See {@link Patient} and
 * {@link Outer}.
 */
public class Api {

    /**
     * Imported-simple-name row: a {@code String} param.
     *
     * @param name the name
     * @return the greeting
     */
    public String greet(String name) {
        return "hi " + name;
    }

    /**
     * Generic row: a {@code List&lt;Patient&gt;} param (anchor {@code java.util.List} → {@code List}).
     *
     * @param patients the patients
     */
    public void save(List<Patient> patients) {
    }

    /**
     * Varargs row: a {@code String...} param (anchor {@code java.lang.String...} → {@code String[]}).
     *
     * @param tags the tags
     */
    public void tag(String... tags) {
    }

    /**
     * Single-dim array row: an {@code int[]} param.
     *
     * @param values the values
     */
    public void sum(int[] values) {
    }

    /**
     * Multi-dim array row: an {@code int[][]} param (dimension count preserved).
     *
     * @param grid the grid
     */
    public void matrix(int[][] grid) {
    }

    /**
     * Inner-class param row: an {@link Outer.Inner} param (anchor enclosing path
     * {@code org.example.matrix.Outer.Inner} → {@code Inner}).
     *
     * @param inner the inner value
     */
    public void handle(Outer.Inner inner) {
    }

    /**
     * Primitive overload (distinct erased key from {@link #find(String)}).
     *
     * @param id the id
     * @return a result
     */
    public String find(int id) {
        return "n" + id;
    }

    /**
     * String overload (distinct erased key from {@link #find(int)}).
     *
     * @param id the id
     * @return a result
     */
    public String find(String id) {
        return id;
    }

    /**
     * Final-segment collision (a): {@code foo(Outer.Inner)} keys to {@code [Inner]}.
     *
     * @param inner the inner
     */
    public void foo(Outer.Inner inner) {
    }

    /**
     * Final-segment collision (b): {@code foo(Other.Inner)} ALSO keys to {@code [Inner]} — both
     * source overloads collapse, so a Javadoc anchor {@code foo(...Inner)} is ambiguous.
     *
     * @param inner the inner
     */
    public void foo(Other.Inner inner) {
    }

    /**
     * A method documenting a cross-reference to a same-root class {@link Patient} and to an external
     * type {@link java.lang.String}.
     *
     * @return nothing useful
     * @see Outer
     */
    public Patient describe() {
        return null;
    }
}
