package com.example.gt;

/**
 * LAMBDA_PARAMETER_RECEIVER (feature 304): the receiver is a lambda parameter, whose type is declared
 * nowhere at the call site — it comes only from the target functional interface's method signature,
 * {@code BatteryAction#apply(Battery)}.
 *
 * <p>The method body is the lambda and nothing else, so the labeled site carries exactly one call.
 */
public class LambdaParameterUser {

    /** Ideal target of the call inside the lambda: {@code Battery#charge()}. */
    public BatteryAction viaLambdaParameter() {
        return battery -> battery.charge();
    }
}
