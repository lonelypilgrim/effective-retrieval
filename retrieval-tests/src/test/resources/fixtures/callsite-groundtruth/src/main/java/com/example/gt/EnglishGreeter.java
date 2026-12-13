package com.example.gt;

/** The sole implementor of {@link Greeter} (drives the feature-064 redirect). */
public class EnglishGreeter implements Greeter {

    @Override
    public String greet() {
        return "hello";
    }
}
