package com.example.gt;

/**
 * Exercises receiver-typing routes for resolver ground-truth:
 * field, parameter, explicitly-typed local, {@code var} local, and {@code new Type()}.
 */
public class EngineUser {

    private final Battery battery = new Battery();

    /** FIELD_RECEIVER: battery.charge() — receiver typed via the field declaration. */
    public int viaField() {
        return battery.charge();
    }

    /** PARAMETER_RECEIVER: b.charge() — receiver typed via the method parameter. */
    public int viaParameter(Battery b) {
        return b.charge();
    }

    /** LOCAL_VAR_RECEIVER: local.charge() — receiver typed via an explicitly-typed local. */
    public int viaLocal() {
        Battery local = new Battery();
        return local.charge();
    }

    /** VAR_RECEIVER: inferred.charge() — receiver typed via a {@code var} local (declared type "var"). */
    public int viaVar() {
        var inferred = new Battery();
        return inferred.charge();
    }

    /** NEW_CONSTRUCTOR: new Engine() — constructor call. */
    public Engine viaConstructor() {
        return new Engine();
    }
}
