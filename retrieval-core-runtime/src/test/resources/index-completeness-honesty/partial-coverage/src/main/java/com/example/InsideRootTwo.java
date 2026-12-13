package com.example;

/** Feature 345 partial-coverage fixture: INSIDE the declared source root — contributes artifacts. */
public class InsideRootTwo {

    public String describe(InsideRootOne one) {
        return one == null ? "none" : one.id();
    }
}
