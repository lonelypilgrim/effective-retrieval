package com.example.scorecard;

/**
 * Feature 121 scorecard fixture — the NAMING-ONLY covered subject (T007).
 *
 * <p>{@code WidgetServiceTest} is a BDD-named JUnit test ({@code shouldRenderWidget}) that resolves
 * to THIS class by naming convention (a {@code tests} link to the {@code java.class}) but issues NO
 * call to any production method, so its coverage evidence is {@code naming-only}, never call-evidence.
 */
public class WidgetService {

    public String render() {
        return "widget";
    }
}
