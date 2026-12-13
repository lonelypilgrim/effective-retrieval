package io.effective.retrieval.core.api.model;

public enum Confidence {
    EXACT(1.0),
    MANUAL(1.0),
    INFERRED(0.85),
    HEURISTIC(0.55);

    private final double weight;

    Confidence(double weight) {
        this.weight = weight;
    }

    public double weight() {
        return weight;
    }
}
