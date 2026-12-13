package com.example.gt;

/** FLUENT_CHAIN, hop 1 of 3. Returns a DIFFERENT type, so the chain cannot be walked by assuming
 *  a builder returns {@code this}. */
public class ChainStart {

    public ChainMiddle begin() {
        return new ChainMiddle();
    }
}
