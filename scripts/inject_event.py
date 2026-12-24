"""
Publish LHC-data-pipeline events to Kafka, turning some into unusual ones.

    event_generator -n 0 --rate 10 | python scripts/inject_event.py --anomaly-rate 0.05
"""
import argparse
import json
import random
import sys


def make_unusual(event):
    """Push one event far outside what the generator produces."""
    if random.random() < 0.5:
        event["met"] = 800.0
    else:
        jet = {"pdg_id": 21, "pt": 6500.0, "eta": 0.1, "phi": 0.0,
               "energy": 6532.6, "mass": 20.0, "is_isolated": False}
        event["particles"].append(jet)
        event["num_particles"] += 1
        event["num_jets"] += 1
        event["sum_et"] += jet["pt"]
    return event


def main():
    parser = argparse.ArgumentParser(description=__doc__.strip().splitlines()[0])
    parser.add_argument("--anomaly-rate", type=float, default=0.05)
    parser.add_argument("--bootstrap-servers", default="localhost:9092")
    parser.add_argument("--topic", default="lhc-raw-events")
    args = parser.parse_args()

    from kafka import KafkaProducer
    producer = KafkaProducer(
        bootstrap_servers=args.bootstrap_servers,
        value_serializer=lambda v: json.dumps(v).encode("utf-8"),
    )
    sent = unusual = 0
    try:
        for line in sys.stdin:
            if not line.strip():
                continue
            event = json.loads(line)
            if random.random() < args.anomaly_rate:
                event = make_unusual(event)
                unusual += 1
            producer.send(args.topic, event)
            sent += 1
    except KeyboardInterrupt:
        pass
    finally:
        producer.flush()
        producer.close()
        print(f"Sent {sent} events, {unusual} of them made unusual")


if __name__ == "__main__":
    main()
