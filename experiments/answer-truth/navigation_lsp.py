"""A language-server arm for paired navigation: `textDocument/references` on the same pinned declarations.

The arm asks any stdio language server, such as JetBrains' Kotlin LSP, for the references of each case's
declaration. A language server returns references, not call sites, and it never states that a list is complete.
`call_sites` therefore removes the reference kinds that the prompt excludes and that the Kast recipe leaves out:
imports, comments and documentation, and callable references such as `::name`. The removal reads only the reference's
own line text, so it cannot add a location or separate overloads. Every list that this arm presents has evidence
`lsp`: never `compiler`, because nothing in the protocol proves completion.

Settings, read from the environment:

- `KAST_NAV_LSP_COMMAND`: the server command line, split by shell rules, for example `kotlin-lsp --stdio`.
- `KAST_NAV_LSP_SETTLE_S`: seconds without open work-done progress before the first request. Default 15.
- `KAST_NAV_LSP_READY_TIMEOUT_S`: the most seconds to wait for that quiet period. Default 1800.
- `KAST_NAV_LSP_VERSION`: the server version, required only when the server's `initialize` reply has no `serverInfo`.
"""

import functools
import json
import os
import re
import shlex
import subprocess
import threading
import time
from collections.abc import Callable
from dataclasses import dataclass
from pathlib import Path
from queue import Empty, Queue
from typing import IO, Any
from urllib.parse import unquote, urlparse

import answer_truth as truth

Json = dict[str, Any]  # A decoded JSON-RPC message.
ReadLine = Callable[[str, int], str]

REQUEST_TIMEOUT_S = 900.0
LANGUAGES = {".kt": "kotlin", ".kts": "kotlin", ".java": "java"}


class LspError(RuntimeError):
    """The server failed, replied with an error or stopped. Never read as an empty list."""


def declaration_column(text: str, name: str) -> int:
    """The 0-based UTF-16 column of the declared name in a function header line."""
    header = truth.header_pattern(name).search(text)
    if header is None:
        raise ValueError(f"No declaration of {name} on this line")
    named = re.compile(rf"[\s.](`?){re.escape(name)}`?\s*\($").search(text, header.start(), header.end())
    if named is None:
        raise ValueError(f"No declared name {name} in its header")
    start = named.start() + 1 + len(named[1])
    return len(text[:start].encode("utf-16-le")) // 2


def _utf16_to_index(text: str, column: int) -> int:
    units = 0
    for index, char in enumerate(text):
        if units >= column:
            return index
        units += 2 if ord(char) > 0xFFFF else 1
    return len(text)


def is_call_reference(text: str, column: int, name: str) -> bool:
    """False for a reference that the prompt excludes: an import, a comment or KDoc, or a callable reference."""
    stripped = text.lstrip()
    if stripped.startswith(("import ", "package ", "//", "/*", "*")):
        return False
    index = _utf16_to_index(text, column)
    before = text[:index].rstrip("`").rstrip()
    if before.endswith("::"):
        return False
    comment = text.find("//")
    return comment < 0 or index < comment


class Connection:
    """Content-Length framed JSON-RPC 2.0 over a pair of byte streams, with one reader thread."""

    def __init__(self, reader: IO[bytes], writer: IO[bytes]) -> None:
        self._writer = writer
        self._lock = threading.Lock()
        self._next = 0
        self._replies: dict[int, Queue[Json]] = {}
        self.notifications: Queue[Json] = Queue()
        self._server_requests: Callable[[Json], object] = lambda message: None
        self._closed = threading.Event()
        threading.Thread(target=self._read, args=(reader,), daemon=True).start()

    def on_request(self, handler: Callable[[Json], object]) -> None:
        self._server_requests = handler

    def _send(self, message: Json) -> None:
        body = json.dumps({"jsonrpc": "2.0", **message}, separators=(",", ":")).encode()
        with self._lock:
            self._writer.write(f"Content-Length: {len(body)}\r\n\r\n".encode() + body)
            self._writer.flush()

    def notify(self, method: str, params: object) -> None:
        self._send({"method": method, "params": params})

    def request(self, method: str, params: object, timeout: float = REQUEST_TIMEOUT_S) -> object:
        with self._lock:
            self._next += 1
            ident = self._next
            self._replies[ident] = Queue()
        self._send({"id": ident, "method": method, "params": params})
        try:
            reply = self._replies[ident].get(timeout=timeout)
        except Empty as missing:
            raise LspError(f"No reply to {method} in {timeout:.0f} s") from missing
        finally:
            del self._replies[ident]
        if "error" in reply:
            raise LspError(f"{method} failed: {reply['error']}")
        if reply.get("closed"):
            raise LspError(f"The server stopped before it answered {method}")
        return reply.get("result")

    def _read(self, reader: IO[bytes]) -> None:
        try:
            while (message := read_message(reader)) is not None:
                if "method" in message and "id" in message:
                    try:
                        self._send({"id": message["id"], "result": self._server_requests(message)})
                    except (
                        AttributeError,
                        KeyError,
                        TypeError,
                        ValueError,
                    ) as failure:  # Still answer, so the server never waits.
                        self._send({"id": message["id"], "error": {"code": -32603, "message": str(failure)}})
                elif "method" in message:
                    self.notifications.put(message)
                elif isinstance(message.get("id"), int) and message["id"] in self._replies:
                    self._replies[message["id"]].put(message)
        finally:
            self._closed.set()
            for queue in list(self._replies.values()):
                queue.put({"closed": True})

    @property
    def closed(self) -> bool:
        return self._closed.is_set()


def read_message(reader: IO[bytes]) -> Json | None:
    """One framed message, or None at the end of the stream. A malformed frame is an error, never a skip."""
    length = None
    while True:
        line = reader.readline()
        if not line:
            return None
        if line in (b"\r\n", b"\n"):
            break
        key, _, value = line.decode("ascii").partition(":")
        if key.strip().lower() == "content-length":
            length = int(value.strip())
    if length is None:
        raise LspError("A frame has no Content-Length")
    body = reader.read(length)
    if len(body) != length:
        return None
    message = json.loads(body)
    if not isinstance(message, dict):
        raise LspError("A frame is not a JSON object")
    return message


@dataclass(frozen=True)
class Reference:
    file: str  # Repository-relative path.
    line: int  # 1-based.
    column: int  # 0-based UTF-16.


class Session:
    """One server for one checkout. It answers server requests with empty settings and tracks progress."""

    def __init__(self, root: Path, command: list[str]) -> None:
        self.root = root
        self.process = subprocess.Popen(
            command, cwd=root, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL
        )
        assert self.process.stdin is not None and self.process.stdout is not None
        self.connection = Connection(self.process.stdout, self.process.stdin)
        self.connection.on_request(self._answer)
        self._progress: set[object] = set()
        self._opened: set[str] = set()
        self.version = ""
        self.ready_ms = 0.0

    @staticmethod
    def _answer(message: Json) -> object:
        if message["method"] == "workspace/configuration":
            return [None for _ in message.get("params", {}).get("items", [])]
        if message["method"] == "workspace/workspaceFolders":
            return None
        return None

    def start(self, settle_s: float, timeout_s: float, fallback_version: str | None) -> None:
        began = time.monotonic()
        uri = self.root.as_uri()
        result = self.connection.request(
            "initialize",
            {
                "processId": os.getpid(),
                "rootUri": uri,
                "workspaceFolders": [{"uri": uri, "name": self.root.name}],
                "capabilities": {
                    "window": {"workDoneProgress": True},
                    "workspace": {"configuration": True, "workspaceFolders": True},
                    "textDocument": {"references": {}, "synchronization": {}},
                },
            },
            timeout=timeout_s,
        )
        info = result.get("serverInfo") if isinstance(result, dict) else None
        if isinstance(info, dict) and info.get("name"):
            self.version = f"{info['name']} {info.get('version', '')}".strip()
        elif fallback_version:
            self.version = fallback_version
        else:
            raise LspError("The server names no version. Set KAST_NAV_LSP_VERSION.")
        self.connection.notify("initialized", {})
        self.settle(settle_s, timeout_s - (time.monotonic() - began))
        self.ready_ms = round((time.monotonic() - began) * 1000, 3)

    def settle(self, quiet_s: float, timeout_s: float) -> None:
        """Wait until no work-done progress is open for `quiet_s`. Indexing servers report import and indexing so."""
        deadline = time.monotonic() + timeout_s
        quiet_since = time.monotonic()
        while True:
            now = time.monotonic()
            if not self._progress and now - quiet_since >= quiet_s:
                return
            if now >= deadline:
                raise LspError(f"The server was still busy after {timeout_s:.0f} s: {sorted(map(str, self._progress))}")
            if self.connection.closed:
                raise LspError("The server stopped during startup")
            try:
                message = self.connection.notifications.get(timeout=min(1.0, max(0.01, deadline - now)))
            except Empty:
                continue
            if message.get("method") == "$/progress":
                params = message.get("params", {})
                kind = params.get("value", {}).get("kind")
                if kind == "begin":
                    self._progress.add(params.get("token"))
                elif kind == "end":
                    self._progress.discard(params.get("token"))
                quiet_since = time.monotonic()

    def _open(self, path: str) -> str:
        uri = (self.root / path).as_uri()
        if path not in self._opened:
            language = LANGUAGES.get(Path(path).suffix)
            if language is None:
                raise ValueError(f"No language for {path}")
            text = (self.root / path).read_text()
            self.connection.notify(
                "textDocument/didOpen",
                {"textDocument": {"uri": uri, "languageId": language, "version": 1, "text": text}},
            )
            self._opened.add(path)
        return uri

    def references(self, path: str, line: int, column: int) -> list[Reference]:
        uri = self._open(path)
        result = self.connection.request(
            "textDocument/references",
            {
                "textDocument": {"uri": uri},
                "position": {"line": line - 1, "character": column},
                "context": {"includeDeclaration": False},
            },
        )
        if result is None:
            return []
        if not isinstance(result, list):
            raise LspError("references returned something other than a list")
        return [self._reference(location) for location in result]

    def _reference(self, location: object) -> Reference:
        if not isinstance(location, dict) or not isinstance(location.get("uri"), str):
            raise LspError("A reference has no URI")
        start = location.get("range", {}).get("start", {})
        if type(start.get("line")) is not int or type(start.get("character")) is not int:
            raise LspError("A reference has no start position")
        parsed = urlparse(location["uri"])
        path = Path(unquote(parsed.path)) if parsed.scheme == "file" else None
        try:
            relative = path.resolve().relative_to(self.root).as_posix() if path is not None else location["uri"]
        except ValueError:
            relative = location["uri"]  # Outside the checkout: a library or generated source.
        return Reference(relative, start["line"] + 1, start["character"])

    def close(self) -> None:
        try:
            if not self.connection.closed:
                self.connection.request("shutdown", None, timeout=30)
                self.connection.notify("exit", None)
        except (LspError, OSError):
            pass
        try:
            self.process.wait(timeout=30)
        except subprocess.TimeoutExpired:
            self.process.kill()


def call_sites(
    references: list[Reference], name: str, line_text: ReadLine, in_scope: Callable[[str], bool]
) -> frozenset[str]:
    """Distinct `file:line` locations of the references that can be calls, inside the graded scope."""
    sites: set[str] = set()
    for reference in references:
        site = f"{reference.file}:{reference.line}"
        if in_scope(site) and is_call_reference(line_text(reference.file, reference.line), reference.column, name):
            sites.add(site)
    return frozenset(sites)


@functools.cache
def session(root: Path) -> Session:
    """One server per Promptfoo worker process. Run the suite with one worker, so that one server runs."""
    command = shlex.split(os.environ["KAST_NAV_LSP_COMMAND"])
    started = Session(root, command)
    started.start(
        float(os.environ.get("KAST_NAV_LSP_SETTLE_S", "15")),
        float(os.environ.get("KAST_NAV_LSP_READY_TIMEOUT_S", "1800")),
        os.environ.get("KAST_NAV_LSP_VERSION"),
    )
    return started
