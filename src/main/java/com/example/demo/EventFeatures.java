package com.example.demo;

import tools.jackson.databind.JsonNode;

import java.util.List;

/**
 * The event-level inputs of the anomaly model.
 * This is the Java half of the definition in scripts/features.py.
 */
public record EventFeatures(float maxPt, float met, float numJets, float numLeptons) {

    /** Feature names in model input order. Checked against model.onnx at startup. */
    public static final List<String> NAMES = List.of("max_pt", "met", "num_jets", "num_leptons");

    /**
     * Reads the features from one LHC-data-pipeline event.
     *
     * @throws IllegalArgumentException if a needed field is missing or not a number
     */
    public static EventFeatures from(JsonNode event) {
        JsonNode particles = event.path("particles");
        if (!particles.isArray() || particles.isEmpty()) {
            throw new IllegalArgumentException("event has no particles");
        }
        double maxPt = Double.NEGATIVE_INFINITY;
        for (JsonNode particle : particles) {
            maxPt = Math.max(maxPt, number(particle, "pt"));
        }
        return new EventFeatures(
                (float) maxPt,
                (float) number(event, "met"),
                (float) number(event, "num_jets"),
                (float) (number(event, "num_muons") + number(event, "num_electrons")));
    }

    /** The feature vector, in the order given by {@link #NAMES}. */
    public float[] toArray() {
        return new float[] { maxPt, met, numJets, numLeptons };
    }

    private static double number(JsonNode node, String field) {
        JsonNode value = node.path(field);
        if (!value.isNumber()) {
            throw new IllegalArgumentException("missing or non-numeric field '" + field + "'");
        }
        return value.doubleValue();
    }
}
