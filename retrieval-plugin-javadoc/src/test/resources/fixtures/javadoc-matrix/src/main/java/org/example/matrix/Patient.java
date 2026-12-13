package org.example.matrix;

/**
 * A patient model. Used as a parameter type to exercise the imported-simple-name and generic
 * param-matrix rows.
 */
public class Patient {

    private final String name;

    /**
     * Creates a patient.
     *
     * @param name the patient name
     */
    public Patient(String name) {
        this.name = name;
    }

    /**
     * Returns the patient name.
     *
     * @return the name
     */
    public String getName() {
        return name;
    }
}
