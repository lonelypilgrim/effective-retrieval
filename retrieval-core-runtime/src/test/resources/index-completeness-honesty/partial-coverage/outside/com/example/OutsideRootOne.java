package com.example;

/**
 * Feature 345 partial-coverage fixture: OUTSIDE the declared source root.
 *
 * <p>Walked and matched by the *.java type domain (so it counts toward the denominator) but never
 * read, so it contributes no artifact and never counts toward the numerator.
 */
public class OutsideRootOne {

    public String id() {
        return "outside-one";
    }
}
