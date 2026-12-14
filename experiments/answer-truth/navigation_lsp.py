"""A language-server arm for paired navigation: `textDocument/references` on the same pinned declarations.

The arm asks any stdio language server, such as JetBrains' Kotlin LSP, for the references of each case's
declaration. A language server returns references, not call sites, and it never states that a list is complete.
`call_sites` therefore removes the reference kinds that the prompt excludes and that the Kast recipe leaves out:
imports, comments and documentation, strings, and callable references such as `::name`. The removal lexes the file
for comments and strings and reads the reference's own line for the rest, so it cannot add a location or separate
overloads. A request that gets no reply in time gives a typed no-reply result, never an empty list. Every list
that this arm presents has evidence `lsp`: never `compiler`, because nothing in the protocol proves completion.

Settings, read from the environment:

- `KAST_NAV_LSP_COMMAND`: the server command line, split by shell rules, for example `kotlin-lsp --stdio`.
- `KAST_NAV_LSP_SETTLE_S`: seconds without open work-done progress before the first request. Default 15.
- `KAST_NAV_LSP_READY_TIMEOUT_S`: the most seconds to wait for that quiet period. Default 1800.
- `KAST_NAV_LSP_REQUEST_TIMEOUT_S`: the most seconds to wait for one references reply. Default 120.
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
from typing import IO
from urllib.parse import unquote, urlparse

import answer_truth as truth
import navigation_lsp_protocol as rpc
from navigation_lsp_protocol import LspError

STARTUP_REQUEST_TIMEOUT_S = 900.0
LANGUAGES = {".kt": "kotlin", ".kts": "kotlin", ".java": "java"}


class NoReply(LspError):
    """The server did not answer one request in time. The request is cancelled and the server keeps running."""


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


class SourceFile:
    """One file's text with a mask of the characters that are code: not a comment, a string or a character literal.

    The lexer follows Kotlin and Java: line comments, block comments (nested in Kotlin), escaped strings, raw strings
    and Java text blocks, and character literals. Code inside a Kotlin `${...}` template is code again, so a call in a
    template stays a call. A `//` inside a string is not a comment.
    """

    def __init__(self, text: str, kotlin: bool) -> None:
        self.text = text
        self.code = _code_mask(text, kotlin)
        self._starts = [0] + [index + 1 for index, char in enumerate(text) if char == "\n"]

    def line(self, number: int) -> tuple[int, str]:
        """The offset and text of a 1-based line, without its line break."""
        start = self._starts[number - 1]
        end = self._starts[number] - 1 if number < len(self._starts) else len(self.text)
        return start, self.text[start:end].rstrip("\r")

    def is_call_reference(self, line: int, column: int) -> bool:
        """False for a reference that the prompt excludes: an import, comment, KDoc, string or callable reference."""
        start, text = self.line(line)
        if text.lstrip().startswith(("import ", "package ")):
            return False
        index = _utf16_to_index(text, column)
        if index >= len(text) or not self.code[start + index]:
            return False
        before = text[:index].rstrip("`").rstrip()
        return not before.endswith("::")


def _skip_block_comment(text: str, index: int, nested: bool) -> int:
    depth, index = 1, index + 2
    while index < len(text) and depth:
        if nested and text.startswith("/*", index):
            depth, index = depth + 1, index + 2
        elif text.startswith("*/", index):
            depth, index = depth - 1, index + 2
        else:
            index += 1
    return index


def _skip_char_literal(text: str, index: int) -> int:
    index += 2 if text.startswith("\\", index + 1) else 1
    while index < len(text) and text[index] not in "'\n":
        index += 1
    return index + 1


def _code_mask(text: str, kotlin: bool) -> bytearray:
    """1 for each character that is code. A frame is code (`{` depth of a template, or -1 for the file) or a string."""
    mask = bytearray(len(text))
    frames: list[str | int] = [-1]
    index = 0
    while index < len(text):
        frame, char = frames[-1], text[index]
        if isinstance(frame, int):
            if text.startswith("//", index):
                end = text.find("\n", index)
                index = len(text) if end < 0 else end
            elif text.startswith("/*", index):
                index = _skip_block_comment(text, index, nested=kotlin)
            elif text.startswith('"""', index):
                frames.append('"""')
                index += 3
            elif char == '"':
                frames.append('"')
                index += 1
            elif char == "'":
                index = _skip_char_literal(text, index)
            elif frame >= 0 and char == "}" and frame == 0:
                frames.pop()
                index += 1
            else:
                if frame >= 0 and char in "{}":
                    frames[-1] = frame + (1 if char == "{" else -1)
                mask[index] = 1
                index += 1
        elif char == "\\" and (frame == '"' or not kotlin):
            index += 2  # Kotlin raw strings have no escapes. Java text blocks do.
        elif kotlin and text.startswith("${", index):
            frames.append(0)
            index += 2
        elif frame == '"""' and text.startswith('"""', index):
            index += 3
            while index < len(text) and text[index] == '"':
                index += 1  # The last three quotes of a run close a raw string.
            frames.pop()
        elif frame == '"' and char in '"\n':
            frames.pop()
            index += 1
        else:
            index += 1
    return mask


def source_reader(root: Path) -> Callable[[str], SourceFile]:
    """Read and lex each checkout file once."""

    @functools.cache
    def read(path: str) -> SourceFile:
        return SourceFile((root / path).read_text(), kotlin=Path(path).suffix != ".java")

    return read


class Connection:
    """Content-Length framed JSON-RPC 2.0 over a pair of byte streams, with one reader thread.

    It sends only typed `rpc` messages and decodes every frame with `rpc.decode`. An invalid frame stops the reader,
    so every open request ends as `LspError`.
    """

    def __init__(self, reader: IO[bytes], writer: IO[bytes]) -> None:
        self._writer = writer
        self._lock = threading.Lock()
        self._next = 0
        self._replies: dict[int, Queue[rpc.Reply | None]] = {}  # None: the stream ended.
        self.notifications: Queue[rpc.ServerNotification] = Queue()
        self._server_requests: Callable[[rpc.ServerRequest], rpc.ConfigurationResult | rpc.NullResult] = (
            lambda message: rpc.NullResult()
        )
        self._closed = threading.Event()
        threading.Thread(target=self._read, args=(reader,), daemon=True).start()

    def on_request(self, handler: Callable[[rpc.ServerRequest], rpc.ConfigurationResult | rpc.NullResult]) -> None:
        self._server_requests = handler

    def send(self, message: rpc.Outgoing) -> None:
        body = json.dumps(message.encode(), separators=(",", ":")).encode()
        with self._lock:
            self._writer.write(f"Content-Length: {len(body)}\r\n\r\n".encode() + body)
            self._writer.flush()

    def notify(self, method: str, params: rpc.Params | None) -> None:
        self.send(rpc.Notification(method=method, params=params))

    def request(
        self, method: str, params: rpc.Params | None, timeout: float = STARTUP_REQUEST_TIMEOUT_S
    ) -> rpc.JsonValue:
        with self._lock:
            self._next += 1
            ident = self._next
            self._replies[ident] = Queue()
        self.send(rpc.Request(id=ident, method=method, params=params))
        try:
            reply = self._replies[ident].get(timeout=timeout)
        except Empty as missing:
            self.notify("$/cancelRequest", rpc.CancelParams(ident))  # A late reply has no queue and is dropped.
            raise NoReply(f"No reply to {method} in {timeout:.0f} s") from missing
        finally:
            del self._replies[ident]
        if reply is None:
            raise LspError(f"The server stopped before it answered {method}")
        if reply.error is not None:
            raise LspError(f"{method} failed: {reply.error.code} {reply.error.message}")
        return reply.result

    def _answer(self, request: rpc.ServerRequest) -> rpc.Response | rpc.ErrorResponse:
        try:
            return rpc.Response(id=request.id, result=self._server_requests(request))
        except (LspError, ValueError) as failure:  # Still answer, so the server never waits.
            return rpc.ErrorResponse(id=request.id, message=str(failure))

    def _read(self, reader: IO[bytes]) -> None:
        try:
            while (frame := read_message(reader)) is not None:
                match rpc.decode(frame):
                    case rpc.ServerRequest() as request:
                        self.send(self._answer(request))
                    case rpc.ServerNotification() as notification:
                        self.notifications.put(notification)
                    case rpc.Reply(id=int() as ident) as reply if ident in self._replies:
                        self._replies[ident].put(reply)
                    case rpc.Reply():
                        pass  # A late reply to a cancelled request, or to none of ours.
        finally:
            self._closed.set()
            for queue in list(self._replies.values()):
                queue.put(None)

    @property
    def closed(self) -> bool:
        return self._closed.is_set()


def read_message(reader: IO[bytes]) -> object | None:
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
    return message  # Decoded by rpc.decode.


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
        self._progress: set[rpc.Id] = set()
        self._opened: set[str] = set()
        self.version = ""
        self.ready_ms = 0.0

    @staticmethod
    def _answer(request: rpc.ServerRequest) -> rpc.ConfigurationResult | rpc.NullResult:
        """No settings for each configuration item, and null for any other server request."""
        if request.method == "workspace/configuration":
            items = request.params.get("items") if isinstance(request.params, dict) else None
            if not isinstance(items, list):
                raise LspError("workspace/configuration has no items")
            return rpc.ConfigurationResult(len(items))
        return rpc.NullResult()

    def start(self, settle_s: float, timeout_s: float, fallback_version: str | None) -> None:
        began = time.monotonic()
        uri = self.root.as_uri()
        result = self.connection.request(
            "initialize",
            rpc.InitializeParams(process_id=os.getpid(), root_uri=uri, folder_name=self.root.name),
            timeout=timeout_s,
        )
        info = rpc.server_info(result)
        if info is not None and info.version is not None:
            self.version = f"{info.name} {info.version}"
        elif fallback_version:
            self.version = fallback_version  # A name alone cannot separate releases.
        else:
            raise LspError("The server names no version. Set KAST_NAV_LSP_VERSION.")
        self.connection.notify("initialized", rpc.EmptyParams())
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
            if message.method == "$/progress":
                work = rpc.progress(message.params)
                if work.kind == "begin":
                    self._progress.add(work.token)
                elif work.kind == "end":
                    self._progress.discard(work.token)
                quiet_since = time.monotonic()

    def _open(self, path: str) -> str:
        uri = (self.root / path).as_uri()
        if path not in self._opened:
            language = LANGUAGES.get(Path(path).suffix)
            if language is None:
                raise ValueError(f"No language for {path}")
            text = (self.root / path).read_text()
            self.connection.notify(
                "textDocument/didOpen", rpc.DidOpenParams(uri=uri, language_id=language, version=1, text=text)
            )
            self._opened.add(path)
        return uri

    def references(self, path: str, line: int, column: int, timeout_s: float) -> list[Reference]:
        """The references, or `NoReply` when the server does not answer within `timeout_s`."""
        uri = self._open(path)
        result = self.connection.request(
            "textDocument/references",
            rpc.ReferenceParams(uri=uri, line=line - 1, character=column, include_declaration=False),
            timeout=timeout_s,
        )
        return [self._reference(location) for location in rpc.locations(result)]

    def _reference(self, location: rpc.Location) -> Reference:
        parsed = urlparse(location.uri)
        path = Path(unquote(parsed.path)) if parsed.scheme == "file" else None
        try:
            relative = path.resolve().relative_to(self.root).as_posix() if path is not None else location.uri
        except ValueError:
            relative = location.uri  # Outside the checkout: a library or generated source.
        return Reference(relative, location.line + 1, location.character)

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
    references: list[Reference], source: Callable[[str], SourceFile], in_scope: Callable[[str], bool]
) -> frozenset[str]:
    """Distinct `file:line` locations of the references that can be calls, inside the graded scope."""
    sites: set[str] = set()
    for reference in references:
        site = f"{reference.file}:{reference.line}"
        if in_scope(site) and source(reference.file).is_call_reference(reference.line, reference.column):
            sites.add(site)
    return frozenset(sites)


@functools.cache
def session(root: Path) -> Session:
    """One server per Promptfoo worker process. Run the suite with one worker, so that one server runs."""
    command = shlex.split(os.environ["KAST_NAV_LSP_COMMAND"])
    started = Session(root, command)
    try:
        started.start(
            float(os.environ.get("KAST_NAV_LSP_SETTLE_S", "15")),
            float(os.environ.get("KAST_NAV_LSP_READY_TIMEOUT_S", "1800")),
            os.environ.get("KAST_NAV_LSP_VERSION"),
        )
    except BaseException:
        started.process.kill()  # A failed start must not leave a server behind.
        raise
    return started


def request_timeout_s() -> float:
    """Seconds to wait for one references reply. Keep it below the Promptfoo provider timeout."""
    return float(os.environ.get("KAST_NAV_LSP_REQUEST_TIMEOUT_S", "120"))
