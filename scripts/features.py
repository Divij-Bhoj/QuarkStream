"""
Event-level features used by the anomaly model.

This is the Python half of the definition; the Java half is EventFeatures.java.
The names below are written into model.onnx in this order, and the Java service
refuses to start if they differ from its own list.
"""
import gzip
import json

import numpy as np

FEATURES = ("max_pt", "met", "num_jets", "num_leptons")


def extract(event):
    """Turn one LHC-data-pipeline event (a dict) into a feature row."""
    return (
        max(p["pt"] for p in event["particles"]),    # hardest particle or jet [GeV]
        event["met"],                                # missing transverse energy [GeV]
        event["num_jets"],
        event["num_muons"] + event["num_electrons"],
    )


def load_events(path):
    """Read one JSON event per line, from a plain or .gz file."""
    opener = gzip.open if str(path).endswith(".gz") else open
    with opener(path, "rt", encoding="utf-8") as f:
        return [json.loads(line) for line in f if line.strip()]


def feature_matrix(events):
    return np.array([extract(e) for e in events], dtype=np.float32)
