package com.example.gt;

/**
 * OVERLOAD_SAME_ARITY_DISCRIMINATING (feature 304): the ARGUMENT's declared type is what selects the
 * overload. A new category rather than a second site on OVERLOAD_SAME_ARITY, because FR-013 freezes
 * all 14 pre-existing categories exactly (research.md D1).
 */
public class DiscriminatingOverloadUser {

    private final Router router = new Router();
    private final Engine engine = new Engine();

    /** Ideal target: {@code Router#route(Engine)} — NOT the same-arity {@code route(Battery)}. */
    public String viaDiscriminatingOverload() {
        return router.route(engine);
    }
}
