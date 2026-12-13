package com.example.gt;

/** INHERITED_METHOD: calls describe() inherited from BaseEntity on a Widget receiver. */
public class InheritanceUser {

    private final Widget widget = new Widget();

    public String inheritedCall() {
        // Ground-truth target: BaseEntity#describe (declared on the superclass).
        return widget.describe();
    }
}
