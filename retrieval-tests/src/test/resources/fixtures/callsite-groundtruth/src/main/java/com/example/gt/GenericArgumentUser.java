package com.example.gt;

/**
 * GENERIC_TYPE_ARGUMENT_RECEIVER (feature 304): the receiver's type is known only from the
 * container's type ARGUMENT, {@code Holder<RedLabel>}.
 *
 * <p>{@link BlueLabel} declares an identical {@code label()} and exists solely as the wrong-but-plausible
 * competitor, so a name-only resolver cannot land on the ideal target by default.
 */
public class GenericArgumentUser {

    private final Holder<RedLabel> holder = new Holder<>(new RedLabel());

    /** Ideal target: {@code RedLabel#label()} — NOT {@code BlueLabel#label()}. */
    public String viaTypeArgument() {
        return holder.item.label();
    }
}
