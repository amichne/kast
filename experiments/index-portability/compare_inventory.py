"""Compare two file inventories (path, size, mtime) from the Gradle home and the shared JDKs.

Usage: python3 -I compare_inventory.py PRODUCER_TSV CONSUMER_TSV

It separates files that kept their path and size but got a new mtime from files whose path changed, so a negative
index result can be attributed.
"""

import sys
from collections import Counter


def read(path: str) -> dict:
    rows = {}
    with open(path) as source:
        for line in source:
            name, size, mtime = line.rstrip("\n").split("\t")
            rows[name] = (int(size), float(mtime))
    return rows


def main() -> int:
    if len(sys.argv) != 3:
        print("usage: compare_inventory.py PRODUCER_TSV CONSUMER_TSV", file=sys.stderr)
        return 2
    producer, consumer = read(sys.argv[1]), read(sys.argv[2])
    outcome = Counter()
    examples = {}
    for name in producer.keys() | consumer.keys():
        if name not in consumer:
            kind = "only-producer"
        elif name not in producer:
            kind = "only-consumer"
        elif producer[name][0] != consumer[name][0]:
            kind = "size-changed"
        elif producer[name][1] != consumer[name][1]:
            kind = "same-size-new-mtime"
        else:
            kind = "identical"
        outcome[kind] += 1
        examples.setdefault(kind, name)
    print("## inventory comparison")
    for kind, count in sorted(outcome.items()):
        print(f"- {kind}: {count} (e.g. {examples[kind]})")
    return 0


if __name__ == "__main__":
    sys.exit(main())
