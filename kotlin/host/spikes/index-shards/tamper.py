#!/usr/bin/env python3
"""tamper.py SHARD_IN SHARD_OUT OLD NEW [--rotate]

Copies one .shard file and replaces OLD by NEW in its version text. --rotate also moves each value to the next key, which
stands for an indexer that gives other values for the same content.
"""
import struct
import sys

source, target, old, new, *options = sys.argv[1:]
data = open(source, "rb").read()
magic, length = struct.unpack_from(">ii", data)
version = data[8:8 + length].decode()
if old not in version:
    sys.exit(f"{old!r} is not in the version {version!r}")
at = 8 + length
count, key = struct.unpack_from(">ii", data, at)
at += 8
slots = [(data[at + i * (key + 8):][:key], data[at + i * (key + 8) + key:][:8]) for i in range(count)]
if "--rotate" in options:
    slots = [(slots[i][0], slots[(i + 1) % count][1]) for i in range(count)]
text = version.replace(old, new).encode()
with open(target, "wb") as out:
    out.write(struct.pack(">ii", magic, len(text)) + text + struct.pack(">ii", count, key))
    out.writelines(k + v for k, v in slots)
    out.write(data[at + count * (key + 8):])
