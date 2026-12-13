package com.example.gt;

/** FLUENT_CHAIN, hop 2 of 3. */
public class ChainMiddle {

    public ChainTail next() {
        return new ChainTail();
    }
}
