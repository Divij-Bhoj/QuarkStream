package com.example.demo;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.GZIPInputStream;

/** 1,000 LHC-data-pipeline events (seed 99) that were not used for training. */
final class TestEvents {

    private TestEvents() {}

    static List<String> ordinary() throws IOException {
        try (InputStream in = new GZIPInputStream(open("/ordinary_events.jsonl.gz"))) {
            return lines(in);
        }
    }

    /** Features and label per ordinary event, as computed by scripts/train_model.py. */
    static List<String> expectedPredictions() throws IOException {
        try (InputStream in = open("/expected_predictions.csv")) {
            return lines(in);
        }
    }

    private static InputStream open(String name) {
        return TestEvents.class.getResourceAsStream(name);
    }

    private static List<String> lines(InputStream in) {
        return new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8)).lines().toList();
    }
}
