package com.example.demo;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.nio.FloatBuffer;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Scores LHC-data-pipeline events with an Isolation Forest served by ONNX Runtime.
 */
@Service
public class AiInferenceEngine {

    private static final Logger logger = LoggerFactory.getLogger(AiInferenceEngine.class);

    private final AtomicLong processedCount = new AtomicLong();
    private final AtomicLong anomalyCount = new AtomicLong();
    private final AtomicLong rejectedCount = new AtomicLong();
    private final AtomicLong inferenceCount = new AtomicLong();
    private final AtomicLong inferenceNanos = new AtomicLong();
    private volatile double latestAnomalyPt = 0.0;

    private final JsonMapper mapper = JsonMapper.builder().build();
    private final ResourceLoader resourceLoader;
    private OrtEnvironment env;
    private OrtSession session;

    public AiInferenceEngine(ResourceLoader resourceLoader) {
        this.resourceLoader = resourceLoader;
    }

    /** Loads the model. Startup fails if it is missing or was trained on other features. */
    @PostConstruct
    public void init() throws IOException, OrtException {
        env = OrtEnvironment.getEnvironment();
        Resource resource = resourceLoader.getResource("classpath:model.onnx");
        try (InputStream is = resource.getInputStream();
             OrtSession.SessionOptions options = new OrtSession.SessionOptions()) {
            // Scoring one event takes microseconds, so sharing it between threads costs more than it saves.
            options.setIntraOpNumThreads(1);
            session = env.createSession(is.readAllBytes(), options);
        }
        checkFeatureOrder(modelFeatures());
        logger.info("Isolation Forest loaded, features: {}", EventFeatures.NAMES);
    }

    @PreDestroy
    public void cleanup() throws OrtException {
        if (session != null) session.close();
        if (env != null) env.close();
    }

    /**
     * Scores one raw JSON event from the Kafka stream and updates the counters.
     * Events that cannot be read are counted as rejected, never as anomalies.
     */
    public void analyzeEvent(String eventPayload) {
        processedCount.incrementAndGet();
        try {
            EventFeatures features = parse(eventPayload);
            long start = System.nanoTime();
            boolean anomaly = isAnomaly(features);
            inferenceNanos.addAndGet(System.nanoTime() - start);
            inferenceCount.incrementAndGet();

            if (anomaly) {
                latestAnomalyPt = features.maxPt();
                anomalyCount.incrementAndGet();
                logger.warn("🚨 AI_ANOMALY: {}", features);
            }
        } catch (JacksonException | IllegalArgumentException e) {
            rejectedCount.incrementAndGet();
            logger.warn("Rejected unreadable event: {}", e.getMessage());
        } catch (OrtException e) {
            logger.error("Inference error", e);
        }
    }

    EventFeatures parse(String eventPayload) {
        return EventFeatures.from(mapper.readTree(eventPayload));
    }

    boolean isAnomaly(EventFeatures features) throws OrtException {
        long[] shape = { 1, EventFeatures.NAMES.size() };
        try (OnnxTensor tensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(features.toArray()), shape);
             OrtSession.Result result = session.run(Map.of("float_input", tensor))) {
            // The label is -1 for an anomaly and 1 for an ordinary event.
            long[][] labels = (long[][]) result.get(0).getValue();
            return labels[0][0] == -1;
        }
    }

    /** The feature names that train_model.py wrote into the model file. */
    List<String> modelFeatures() throws OrtException {
        String names = session.getMetadata().getCustomMetadata().getOrDefault("features", "");
        return List.of(names.split(","));
    }

    static void checkFeatureOrder(List<String> modelFeatures) {
        if (!EventFeatures.NAMES.equals(modelFeatures)) {
            throw new IllegalStateException("model.onnx expects features " + modelFeatures
                    + " but the service sends " + EventFeatures.NAMES);
        }
    }

    public long getProcessedCount() { return processedCount.get(); }
    public long getAnomalyCount() { return anomalyCount.get(); }
    public long getRejectedCount() { return rejectedCount.get(); }
    public double getLatestAnomalyPt() { return latestAnomalyPt; }

    /** Mean model time per event since startup, in microseconds. Excludes JSON parsing. */
    public double getMeanInferenceMicros() {
        long count = inferenceCount.get();
        return count == 0 ? 0.0 : inferenceNanos.get() / 1000.0 / count;
    }
}
