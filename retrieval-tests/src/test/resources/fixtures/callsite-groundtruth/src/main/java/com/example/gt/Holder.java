package com.example.gt;

/**
 * GENERIC_TYPE_ARGUMENT_RECEIVER: a generic container exposing its payload as a PUBLIC FIELD rather
 * than via an accessor.
 *
 * <p>Deliberate: a {@code get()} accessor would add a second method call to the labeled source method
 * and turn the site into a two-hop chain, which is FLUENT_CHAIN's job. Field access is not a call, so
 * the labeled method contains exactly one — isolating "can the type ARGUMENT type the receiver".
 */
public class Holder<T> {

    public final T item;

    public Holder(T item) {
        this.item = item;
    }
}
