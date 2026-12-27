# QuarkStream: Distributed AI Anomaly Detection Service

![Java CI](https://github.com/Divij-Bhoj/QuarkStream/actions/workflows/ci.yml/badge.svg)
![License](https://img.shields.io/github/license/Divij-Bhoj/QuarkStream)
![Java](https://img.shields.io/badge/Java-17-orange)
![Spring Boot](https://img.shields.io/badge/Spring_Boot-4.0-green)

A Java service that reads simulated collision events from Kafka and flags unusual ones with an Isolation Forest served by ONNX Runtime.

## Overview

QuarkStream is a distributed MLOps backend that consumes live physics telemetry from the [LHC-data-pipeline](https://github.com/Divij-Bhoj/LHC-data-pipeline) (the Event Generator). It scores each event with an **Isolation Forest** running on **ONNX Runtime**, trained on events from the same generator.

This project represents the **"Filtering Brain"** in a larger experimental software ecosystem, mimicking how real LHC experiments (like CMS or ATLAS) use High-Level Triggers (HLT) to filter millions of collisions.

## Architecture

```mermaid
graph TD
    subgraph "LHC Data Pipeline"
        EG[C++ Event Generator] --> KP[Kafka Producer]
    end
    
    subgraph "Internal Infrastructure"
        K[(Apache Kafka)]
    end
    
    subgraph "QuarkStream (Java/MLOps)"
        KC[Kafka Consumer] --> AE[AiInferenceEngine]
        AE --> OR[ONNX Runtime]
        OR --> MD[Isolation Forest Model]
    end
    
    KP --> K
    K --> KC
```

1. **Ingestion:** Consumes `lhc-raw-events` from a Kafka topic.
2. **Features:** Parses the JSON with Jackson and computes four event-level features.
3. **Inference:** Scores the features with the Isolation Forest.
4. **Alerting:** Logs flagged events and counts them on the dashboard. Events that cannot be read are counted as rejected, not as anomalies.

## The Model

The model sees four numbers per event, in this order:

| Feature | Meaning |
|---|---|
| `max_pt` | Highest transverse momentum of any particle or jet in the event, in GeV |
| `met` | Missing transverse energy, in GeV |
| `num_jets` | Number of jets |
| `num_leptons` | Number of muons plus electrons |

They are defined in [`scripts/features.py`](scripts/features.py) for training and in [`EventFeatures.java`](src/main/java/com/example/demo/EventFeatures.java) for the service. The names are stored inside `model.onnx`, and the service refuses to start if its own list differs. A test also checks that both languages compute the same features and labels on 1,000 events.

It is trained on 50,000 generator events, with the threshold set so that 1% of them are flagged.

### Results

Flag rates on 20,000 ordinary events that were not used for training (generator seed 2026):

| Events | Original model | Current model |
|---|---|---|
| All | 97.6% (19,521) | 0.9% (188) |
| QCD (13,046) | 100% | 0.3% |
| Z→μμ (4,996) | 92.7% | 0.4% |
| tt̄ (1,958) | 94.1% | 6.8% |

The original model was trained on random numbers rather than on events.

The tests take 1,000 other ordinary events and require that over 95% are flagged after either change: missing energy set to 800 GeV, or a 6,500 GeV jet added.

### Limits

- The events are simulated by a simplified generator. These rates say nothing about real detector data.
- The model finds events with extreme energies. It is weak on unusual counts alone: in validation it flagged about 16% of events given 10 extra jets and 15% of events given 4 extra leptons.
- Being flagged means "rare in the generator's output", not "new physics". The rarer, more energetic tt̄ events are flagged most often.

### Latency

Measured with `./gradlew benchmark`, one event at a time, 20,000 events after warm-up. Each row is from the slowest of three runs:

| Step | Mean | p50 | p95 | p99 |
|---|---|---|---|---|
| Model only | 7.9 µs | 7.7 µs | 9.7 µs | 11.8 µs |
| JSON parsing and model | 19.4 µs | 19.2 µs | 22.9 µs | 24.6 µs |

Hardware and software: AMD Ryzen 5 9600X (6 cores, 12 threads), Linux 7.3, Temurin JDK 17.0.21, ONNX Runtime 1.15.1. Kafka is not included.

`train_model.py` writes the forest as a single ONNX tree-ensemble node, and the service runs it on one thread. An earlier forest of the same size, exported with `skl2onnx`, had 2,710 nodes and took 0.51 ms per event on the same machine. The current model gives the same labels as scikit-learn on 100,000 generator events not used for training (seeds 7001 to 7004).

### Retraining

Build `event_generator` from [LHC-data-pipeline](https://github.com/Divij-Bhoj/LHC-data-pipeline) (the current model used commit `1fdec4d`), then:

```bash
pip install -r requirements.txt
event_generator -n 50000 -s 1 > train.jsonl
event_generator -n 20000 -s 2026 > heldout.jsonl
python scripts/train_model.py --events train.jsonl --eval-events heldout.jsonl
```

This writes `model.onnx` and the expected values used by the Java tests, and prints the flag rates.

## CI/CD Pipeline

The project includes a robust GitHub Actions workflow (`.github/workflows/ci.yml`) that:
- Automatically builds the project with Gradle.
- Runs the tests, including the flag-rate and feature-order checks on the model.

## Sample Execution Logs

Flagged events are logged with the features the model saw:

```text
2026-12-25T02:11:47.068+05:30  WARN 47397 --- [QuarkStream] [ntainer#0-0-C-1] com.example.demo.AiInferenceEngine       : 🚨 AI_ANOMALY: EventFeatures[maxPt=6500.0, met=50.743, numJets=6.0, numLeptons=1.0]
```

## MLOps Control Room [Dashboard]

The project includes a premium real-time visualization dashboard. Once the service is running, open:

- **`http://localhost:8085`** when started with Docker Compose, which maps port 8085 to the service
- **`http://localhost:8080`** when you run the jar directly

It shows how many events were scored and flagged, and the mean model time per event measured by the running service.

## Containerization & Orchestration

- **Docker:** `Dockerfile` provided for standard OCI containerization.
- **Docker Compose:** Orchestrates the full stack (Zookeeper + Kafka + QuarkStream).
- **Kubernetes:** `k8s/deployment.yaml` included for resilient, scalable deployment.

## Getting Started

### Prerequisites
- Java 17+
- Docker & Docker Compose
- A running Kafka instance (port 9092)

### Running Pure Infrastructure (Docker)

The recommended way to run the full stack is via Docker Compose. It works on a fresh clone and needs only Docker, because the image builds the jar itself:

```bash
sudo docker compose up --build
```

### Manual Development

If you wish to run the Java application manually:

```bash
./gradlew build
java -jar build/libs/QuarkStream-0.0.1-SNAPSHOT.jar
```

The dashboard is then at `http://localhost:8080`.

### Sending Events

The LHC-data-pipeline producer publishes to the topic this service reads. To mix in some unusual events, use the injector instead:

```bash
event_generator -n 0 --rate 10 | python scripts/inject_event.py --anomaly-rate 0.05
```

---
