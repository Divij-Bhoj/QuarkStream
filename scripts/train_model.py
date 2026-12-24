"""
Train the Isolation Forest on LHC-data-pipeline events and export it to ONNX.

    event_generator -n 50000 -s 1    > train.jsonl
    event_generator -n 20000 -s 2026 > heldout.jsonl
    python scripts/train_model.py --events train.jsonl --eval-events heldout.jsonl

Also rewrites src/test/resources/expected_predictions.csv, which the Java tests
use to check that both languages compute the same features and labels.
"""
import argparse
import csv
from collections import defaultdict
from pathlib import Path

import numpy as np
import onnxruntime as ort
from skl2onnx import convert_sklearn
from skl2onnx.common.data_types import FloatTensorType
from sklearn.ensemble import IsolationForest

from features import FEATURES, feature_matrix, load_events

ROOT = Path(__file__).resolve().parent.parent
MODEL_PATH = ROOT / "src/main/resources/model.onnx"
TEST_EVENTS = ROOT / "src/test/resources/ordinary_events.jsonl.gz"
EXPECTED = ROOT / "src/test/resources/expected_predictions.csv"


def train(X):
    # contamination sets the threshold so that 1% of the training events are flagged.
    model = IsolationForest(
        n_estimators=100, max_samples=1024, contamination=0.01, random_state=42
    )
    return model.fit(X)


def export(model):
    onnx_model = convert_sklearn(
        model,
        initial_types=[("float_input", FloatTensorType([None, len(FEATURES)]))],
        target_opset={"": 14, "ai.onnx.ml": 3},
    )
    entry = onnx_model.metadata_props.add()
    entry.key, entry.value = "features", ",".join(FEATURES)
    MODEL_PATH.write_bytes(onnx_model.SerializeToString())


def predict_onnx(X):
    session = ort.InferenceSession(str(MODEL_PATH), providers=["CPUExecutionProvider"])
    return session.run(["label"], {"float_input": X})[0].ravel()


def report(name, events, labels):
    by_type = defaultdict(list)
    for event, label in zip(events, labels):
        by_type[event["event_type"]].append(label == -1)
    flagged = int(np.sum(labels == -1))
    print(f"{name}: {flagged} of {len(labels)} flagged ({flagged / len(labels):.2%})")
    for event_type, flags in sorted(by_type.items()):
        print(f"  {event_type:8s} {sum(flags)} of {len(flags)} ({np.mean(flags):.2%})")


def write_expected():
    X = feature_matrix(load_events(TEST_EVENTS))
    with open(EXPECTED, "w", newline="", encoding="utf-8") as f:
        writer = csv.writer(f, lineterminator="\n")
        writer.writerow([*FEATURES, "label"])
        for row, label in zip(X, predict_onnx(X)):
            writer.writerow([*(str(v) for v in row), int(label)])


def main():
    parser = argparse.ArgumentParser(description=__doc__.strip().splitlines()[0])
    parser.add_argument("--events", required=True, help="training events, one JSON per line")
    parser.add_argument("--eval-events", help="held-out events to report flag rates on")
    args = parser.parse_args()

    train_events = load_events(args.events)
    model = train(feature_matrix(train_events))
    export(model)
    print(f"Trained on {len(train_events)} events, features: {', '.join(FEATURES)}")

    eval_path = args.eval_events or args.events
    eval_events = load_events(eval_path)
    X = feature_matrix(eval_events)
    labels = predict_onnx(X)
    report("held-out" if args.eval_events else "training", eval_events, labels)
    print(f"ONNX and scikit-learn labels differ on {np.sum(labels != model.predict(X))} events")

    write_expected()
    print(f"Wrote {MODEL_PATH.relative_to(ROOT)} and {EXPECTED.relative_to(ROOT)}")


if __name__ == "__main__":
    main()
