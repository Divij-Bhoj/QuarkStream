package com.example.demo;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.DefaultResourceLoader;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

class AiInferenceEngineTests {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private AiInferenceEngine engine;

    @BeforeEach
    void loadModel() throws Exception {
        engine = new AiInferenceEngine(new DefaultResourceLoader());
        engine.init();
    }

    @AfterEach
    void closeModel() throws Exception {
        engine.cleanup();
    }

    @Test
    void ordinaryEventsAreMostlyNotFlagged() throws Exception {
        List<String> events = TestEvents.ordinary();
        events.forEach(engine::analyzeEvent);

        assertEquals(events.size(), engine.getProcessedCount());
        assertEquals(0, engine.getRejectedCount());
        assertTrue(flagRate() < 0.03, "flag rate on ordinary events was " + flagRate());
    }

    @Test
    void eventsWithExtremeMissingEnergyAreFlagged() throws Exception {
        analyzeAltered(event -> event.put("met", 800.0));

        assertTrue(flagRate() > 0.95, "flag rate was " + flagRate());
    }

    @Test
    void eventsWithAnExtremeJetAreFlagged() throws Exception {
        // The jet is added last, so this also fails if only the first particle is read.
        analyzeAltered(event -> {
            ((ArrayNode) event.get("particles")).addObject().put("pdg_id", 21).put("pt", 6500.0);
            event.put("num_jets", event.get("num_jets").intValue() + 1);
        });

        assertTrue(flagRate() > 0.95, "flag rate was " + flagRate());
    }

    @Test
    void featureOrderMatchesTheModelFile() throws Exception {
        assertEquals(EventFeatures.NAMES, engine.modelFeatures());
        assertThrows(IllegalStateException.class, () -> AiInferenceEngine.checkFeatureOrder(
                List.of("met", "max_pt", "num_jets", "num_leptons")));
    }

    @Test
    void featuresAndLabelsMatchThePythonTrainingCode() throws Exception {
        List<String> events = TestEvents.ordinary();
        List<String> expected = TestEvents.expectedPredictions();
        assertEquals(String.join(",", EventFeatures.NAMES) + ",label", expected.get(0));
        assertEquals(events.size(), expected.size() - 1);

        for (int i = 0; i < events.size(); i++) {
            String[] row = expected.get(i + 1).split(",");
            float[] features = new float[row.length - 1];
            for (int j = 0; j < features.length; j++) features[j] = Float.parseFloat(row[j]);

            EventFeatures actual = engine.parse(events.get(i));
            assertArrayEquals(features, actual.toArray(), "event " + i);
            assertEquals(row[row.length - 1].equals("-1"), engine.isAnomaly(actual), "event " + i);
        }
    }

    @Test
    void unreadableEventsAreRejectedNotFlagged() {
        engine.analyzeEvent("not json");
        engine.analyzeEvent("{\"test\": \"event\"}");
        engine.analyzeEvent("{\"pt\": 42.5, \"eta\": 0.1, \"phi\": 0.2, \"mass\": 91.0, \"met\": 10.0}");

        assertEquals(3, engine.getRejectedCount());
        assertEquals(0, engine.getAnomalyCount());
    }

    private void analyzeAltered(Consumer<ObjectNode> change) throws Exception {
        for (String line : TestEvents.ordinary()) {
            ObjectNode event = (ObjectNode) MAPPER.readTree(line);
            change.accept(event);
            engine.analyzeEvent(MAPPER.writeValueAsString(event));
        }
    }

    private double flagRate() {
        return (double) engine.getAnomalyCount() / engine.getProcessedCount();
    }
}
