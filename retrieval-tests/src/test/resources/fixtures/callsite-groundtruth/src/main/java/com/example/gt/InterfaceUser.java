package com.example.gt;

/** Calls through interface receivers: single-implementor (redirects) and multi-implementor. */
public class InterfaceUser {

    private final Greeter greeter;
    private final Formatter formatter;

    public InterfaceUser(Greeter greeter, Formatter formatter) {
        this.greeter = greeter;
        this.formatter = formatter;
    }

    /** SINGLE_IMPL_INTERFACE: greeter.greet() — 064 redirects to EnglishGreeter#greet. */
    public String singleImplCall() {
        return greeter.greet();
    }

    /** MULTI_IMPL_INTERFACE: formatter.format(..) — resolves to the interface method (no redirect). */
    public String multiImplCall() {
        return formatter.format("x");
    }
}
