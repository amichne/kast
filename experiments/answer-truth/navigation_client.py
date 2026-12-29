#!/usr/bin/python3 -I
"""The only executable from this study mounted in the optional agent shell."""

import json
import socket
import sys


def main() -> int:
    with socket.socket(socket.AF_UNIX) as sock:
        sock.connect("/opt/kast/query")
        sock.sendall((json.dumps(sys.argv[1:]) + "\n").encode())
        with sock.makefile("rb") as reply:
            status, size = map(int, reply.readline().split())
            sys.stdout.buffer.write(reply.read(size))
            sys.stdout.buffer.flush()
            sys.stderr.buffer.write(reply.read())
            return status


if __name__ == "__main__":
    sys.exit(main())
