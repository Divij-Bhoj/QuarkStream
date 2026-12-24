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
import onnx
import onnxruntime as ort
from onnx import TensorProto, helper, numpy_helper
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


def path_lengths(tree):
    """Path length of each node: its depth plus the average path length for its sample count."""
    depth = np.zeros(tree.node_count)
    for node in range(tree.node_count):  # parents come before their children
        if tree.children_left[node] != -1:
            depth[[tree.children_left[node], tree.children_right[node]]] = depth[node] + 1
    return depth + average_path_length(tree.n_node_samples)


def average_path_length(n):
    """Average path length of an isolation tree on n samples, as scikit-learn computes it."""
    n = np.asarray(n, dtype=np.float64)
    many = np.maximum(n, 3)
    length = 2 * (np.log(many - 1) + np.euler_gamma) - 2 * (many - 1) / many
    return np.select([n <= 1, n == 2], [0.0, 1.0], length)


def export(model):
    """
    Write the forest as one TreeEnsembleRegressor node and a sign test.

    convert_sklearn builds the same forest from thousands of small nodes, which
    makes scoring one event many times slower. scikit-learn flags an event if
    -2 ** (-total / scale) < offset, where total is the sum of its path lengths
    over all trees. That is the same as total < -scale * log2(-offset), so the
    ensemble returns the difference of the two sides.

    Thresholds and path lengths are kept in double precision, as scikit-learn
    does, because float32 thresholds can send an event down the other branch.
    """
    nodes = defaultdict(list)
    leaves = defaultdict(list)
    for tree_id, (estimator, features) in enumerate(
        zip(model.estimators_, model.estimators_features_)
    ):
        tree = estimator.tree_
        lengths = path_lengths(tree)
        for node in range(tree.node_count):
            is_leaf = tree.children_left[node] == -1
            nodes["treeids"].append(tree_id)
            nodes["nodeids"].append(node)
            nodes["modes"].append("LEAF" if is_leaf else "BRANCH_LEQ")
            nodes["featureids"].append(0 if is_leaf else int(features[tree.feature[node]]))
            nodes["values"].append(0.0 if is_leaf else tree.threshold[node])
            nodes["truenodeids"].append(0 if is_leaf else int(tree.children_left[node]))
            nodes["falsenodeids"].append(0 if is_leaf else int(tree.children_right[node]))
            if is_leaf:
                leaves["treeids"].append(tree_id)
                leaves["nodeids"].append(node)
                leaves["ids"].append(0)
                leaves["weights"].append(lengths[node])

    scale = len(model.estimators_) * average_path_length(model.max_samples_)
    # An event exactly on scikit-learn's offset is ordinary. The small shift keeps
    # it so despite rounding in log2.
    threshold = -scale * np.log2(-model.offset_) - 1e-9

    def doubles(name, values):
        return numpy_helper.from_array(np.array(values, dtype=np.float64), name)

    graph = helper.make_graph(
        [
            helper.make_node("Cast", ["float_input"], ["input"], to=TensorProto.DOUBLE),
            helper.make_node(
                "TreeEnsembleRegressor",
                ["input"],
                ["margin"],
                domain="ai.onnx.ml",
                n_targets=1,
                aggregate_function="SUM",
                base_values_as_tensor=doubles("base_values", [-threshold]),
                nodes_values_as_tensor=doubles("nodes_values", nodes.pop("values")),
                target_weights_as_tensor=doubles("target_weights", leaves.pop("weights")),
                **{f"nodes_{key}": values for key, values in nodes.items()},
                **{f"target_{key}": values for key, values in leaves.items()},
            ),
            helper.make_node("Less", ["margin", "zero"], ["is_anomaly"]),
            helper.make_node("Where", ["is_anomaly", "anomaly", "ordinary"], ["label"]),
        ],
        "isolation_forest",
        [helper.make_tensor_value_info("float_input", TensorProto.FLOAT, [None, len(FEATURES)])],
        [helper.make_tensor_value_info("label", TensorProto.INT64, [None, 1])],
        [
            numpy_helper.from_array(np.float32([0]), "zero"),
            numpy_helper.from_array(np.int64([-1]), "anomaly"),
            numpy_helper.from_array(np.int64([1]), "ordinary"),
        ],
    )
    onnx_model = helper.make_model(
        graph,
        opset_imports=[helper.make_opsetid("", 14), helper.make_opsetid("ai.onnx.ml", 3)],
        ir_version=8,  # the service's ONNX Runtime 1.15 rejects newer versions than 9
    )
    helper.set_model_props(onnx_model, {"features": ",".join(FEATURES)})
    onnx.checker.check_model(onnx_model)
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
