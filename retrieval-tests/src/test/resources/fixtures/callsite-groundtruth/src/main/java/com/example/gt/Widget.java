package com.example.gt;

/** Subclass that inherits {@link BaseEntity#describe()} without overriding it. */
public class Widget extends BaseEntity {

    public int size() {
        return 1;
    }
}
