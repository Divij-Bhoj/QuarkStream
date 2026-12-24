package com.example.demo;

import org.springframework.core.io.DefaultResourceLoader;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

/**
 * Single-event latency on the test events, one event at a time on one calling thread.
 * Run with: ./gradlew benchmark
 */
public class InferenceBenchmark {

    private static final int WARMUP = 10_000;
    private static final int SAMPLES = 20_000;

    interface Step {
        Object run(int i) throws Exception;
    }

    private static int sink;

    public static void main(String[] args) throws Exception {
        AiInferenceEngine engine = new AiInferenceEngine(new DefaultResourceLoader());
        engine.init();
        List<String> events = TestEvents.ordinary();
        List<EventFeatures> features = events.stream().map(engine::parse).toList();
        int n = events.size();

        System.out.printf("CPU: %s, %d logical cores%n", cpu(), Runtime.getRuntime().availableProcessors());
        System.out.printf("OS: %s %s%n", System.getProperty("os.name"), System.getProperty("os.version"));
        System.out.printf("JVM: %s %s%n", System.getProperty("java.vm.name"), System.getProperty("java.vm.version"));
        System.out.printf("%d events per row after %d warm-up events, in microseconds%n", SAMPLES, WARMUP);
        System.out.printf("%-22s %8s %8s %8s %8s%n", "", "mean", "p50", "p95", "p99");
        measure("model only", i -> engine.isAnomaly(features.get(i % n)));
        measure("JSON parsing + model", i -> engine.isAnomaly(engine.parse(events.get(i % n))));
        engine.cleanup();
        if (sink == 42) System.out.println();  // keeps the results from being optimised away
    }

    private static void measure(String name, Step step) throws Exception {
        for (int i = 0; i < WARMUP; i++) sink += step.run(i).hashCode();
        long[] nanos = new long[SAMPLES];
        for (int i = 0; i < SAMPLES; i++) {
            long start = System.nanoTime();
            Object result = step.run(i);
            nanos[i] = System.nanoTime() - start;
            sink += result.hashCode();
        }
        Arrays.sort(nanos);
        System.out.printf("%-22s %8.1f %8.1f %8.1f %8.1f%n", name,
                Arrays.stream(nanos).average().orElse(0) / 1000,
                nanos[SAMPLES / 2] / 1000.0, nanos[SAMPLES * 95 / 100] / 1000.0, nanos[SAMPLES * 99 / 100] / 1000.0);
    }

    private static String cpu() {
        try {
            return Files.readAllLines(Path.of("/proc/cpuinfo")).stream()
                    .filter(line -> line.startsWith("model name"))
                    .map(line -> line.substring(line.indexOf(':') + 2))
                    .findFirst().orElse(System.getProperty("os.arch"));
        } catch (Exception e) {
            return System.getProperty("os.arch");
        }
    }
}
