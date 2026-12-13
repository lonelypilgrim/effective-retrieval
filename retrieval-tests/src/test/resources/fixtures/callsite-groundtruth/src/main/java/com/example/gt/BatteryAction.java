package com.example.gt;

/**
 * LAMBDA_PARAMETER_RECEIVER: a PROJECT-LOCAL functional interface.
 *
 * <p>Deliberately not {@code java.util.function.Function}: a JDK interface would make the site depend
 * on external-type resolution and would move the committed {@code java.external_dependency_target}
 * count, conflating two different measurements.
 */
@FunctionalInterface
public interface BatteryAction {

    int apply(Battery battery);
}
