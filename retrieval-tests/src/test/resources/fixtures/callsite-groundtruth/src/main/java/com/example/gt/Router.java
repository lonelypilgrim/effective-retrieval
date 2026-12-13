package com.example.gt;

/**
 * OVERLOAD_SAME_ARITY_DISCRIMINATING: two same-arity overloads separated ONLY by a project-local
 * reference parameter type.
 *
 * <p>Distinct from the pre-existing OVERLOAD_SAME_ARITY ({@code Calculator#combine(int|String)}),
 * which discriminates on a primitive against a JDK type. Here BOTH candidates are project-local
 * classes, so picking correctly needs the fixture's own type graph rather than knowledge of the JDK.
 *
 * <p>{@code route(Battery)} is the WRONG-BUT-PLAUSIBLE COMPETITOR (research.md D1): same name, same
 * arity, and the target a type-blind resolver may land on. Do not delete it as "unused".
 */
public class Router {

    public String route(Battery battery) {
        return "battery";
    }

    public String route(Engine engine) {
        return "engine";
    }
}
