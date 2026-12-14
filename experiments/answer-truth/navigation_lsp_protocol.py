"""Typed JSON-RPC 2.0 and Language Server Protocol messages for the navigation LSP arm.

Every message that the client sends is a frozen dataclass with `encode`, so no fixed shape is built by hand.
`decode` reads each incoming frame at the boundary into a request, a notification or a reply. The `params` of an
incoming request or notification and the `result` of a reply stay opaque JSON, because the protocol defines them per
method. The typed readers below (`server_info`, `progress`, `location`) refine them where the client needs a value.
"""

from dataclasses import dataclass
from typing import Protocol

JSONRPC = "2.0"
INTERNAL_ERROR = -32603

type JsonValue = None | bool | int | float | str | list["JsonValue"] | dict[str, "JsonValue"]
type Id = int | str


class LspError(RuntimeError):
    """The server failed, replied with an error, stopped or sent an invalid message. Never read as an empty list."""


class Params(Protocol):
    def encode(self) -> JsonValue: ...


@dataclass(frozen=True, kw_only=True)
class InitializeParams:
    process_id: int
    root_uri: str
    folder_name: str

    def encode(self) -> JsonValue:
        return {
            "processId": self.process_id,
            "rootUri": self.root_uri,
            "workspaceFolders": [{"uri": self.root_uri, "name": self.folder_name}],
            "capabilities": {
                "window": {"workDoneProgress": True},
                "workspace": {"configuration": True, "workspaceFolders": True},
                "textDocument": {"references": {}, "synchronization": {}},
            },
        }


@dataclass(frozen=True)
class EmptyParams:
    """The `{}` params of `initialized`."""

    def encode(self) -> JsonValue:
        return {}


@dataclass(frozen=True, kw_only=True)
class DidOpenParams:
    uri: str
    language_id: str
    version: int
    text: str

    def encode(self) -> JsonValue:
        return {
            "textDocument": {
                "uri": self.uri,
                "languageId": self.language_id,
                "version": self.version,
                "text": self.text,
            }
        }


@dataclass(frozen=True, kw_only=True)
class ReferenceParams:
    uri: str
    line: int  # 0-based.
    character: int  # 0-based UTF-16.
    include_declaration: bool

    def encode(self) -> JsonValue:
        return {
            "textDocument": {"uri": self.uri},
            "position": {"line": self.line, "character": self.character},
            "context": {"includeDeclaration": self.include_declaration},
        }


@dataclass(frozen=True)
class CancelParams:
    id: int

    def encode(self) -> JsonValue:
        return {"id": self.id}


@dataclass(frozen=True, kw_only=True)
class Request:
    id: int
    method: str
    params: Params | None  # None omits `params`, as `shutdown` has none.

    def encode(self) -> JsonValue:
        params = {} if self.params is None else {"params": self.params.encode()}
        return {"jsonrpc": JSONRPC, "id": self.id, "method": self.method, **params}


@dataclass(frozen=True, kw_only=True)
class Notification:
    method: str
    params: Params | None

    def encode(self) -> JsonValue:
        params = {} if self.params is None else {"params": self.params.encode()}
        return {"jsonrpc": JSONRPC, "method": self.method, **params}


@dataclass(frozen=True)
class ConfigurationResult:
    """No setting for each requested item: the server keeps its defaults."""

    items: int

    def encode(self) -> JsonValue:
        return [None] * self.items


@dataclass(frozen=True)
class NullResult:
    def encode(self) -> JsonValue:
        return None


@dataclass(frozen=True, kw_only=True)
class Response:
    """The client's answer to a server request."""

    id: Id
    result: ConfigurationResult | NullResult

    def encode(self) -> JsonValue:
        return {"jsonrpc": JSONRPC, "id": self.id, "result": self.result.encode()}


@dataclass(frozen=True, kw_only=True)
class ErrorResponse:
    id: Id
    message: str
    code: int = INTERNAL_ERROR

    def encode(self) -> JsonValue:
        return {"jsonrpc": JSONRPC, "id": self.id, "error": {"code": self.code, "message": self.message}}


type Outgoing = Request | Notification | Response | ErrorResponse


@dataclass(frozen=True, kw_only=True)
class ServerRequest:
    id: Id
    method: str
    params: JsonValue  # Defined by the method.


@dataclass(frozen=True, kw_only=True)
class ServerNotification:
    method: str
    params: JsonValue  # Defined by the method.


@dataclass(frozen=True, kw_only=True)
class ReplyError:
    code: int
    message: str


@dataclass(frozen=True, kw_only=True)
class Reply:
    id: Id | None  # None only for an error about a request that the server could not read.
    result: JsonValue  # Defined by the request's method.
    error: ReplyError | None


type Incoming = ServerRequest | ServerNotification | Reply


def _is_id(value: object) -> bool:
    return (type(value) is int) or isinstance(value, str)


def decode(message: object) -> Incoming:
    """One incoming JSON-RPC 2.0 message. Anything else is an `LspError`."""
    if not isinstance(message, dict) or message.get("jsonrpc") != JSONRPC:
        raise LspError("A message is not JSON-RPC 2.0")
    method = message.get("method")
    if method is not None:
        if not isinstance(method, str):
            raise LspError("A message has a method that is not text")
        if "id" not in message:
            return ServerNotification(method=method, params=message.get("params"))
        if not _is_id(message["id"]):
            raise LspError(f"The server request {method} has an invalid id")
        return ServerRequest(id=message["id"], method=method, params=message.get("params"))
    ident = message.get("id")
    if ident is not None and not _is_id(ident):
        raise LspError("A reply has an invalid id")
    if ("result" in message) == ("error" in message):
        raise LspError("A reply needs exactly one of result and error")
    if "error" not in message:
        return Reply(id=ident, result=message["result"], error=None)
    error = message["error"]
    if not isinstance(error, dict) or type(error.get("code")) is not int or not isinstance(error.get("message"), str):
        raise LspError("A reply error has no code or message")
    return Reply(id=ident, result=None, error=ReplyError(code=error["code"], message=error["message"]))


@dataclass(frozen=True, kw_only=True)
class ServerInfo:
    name: str
    version: str | None  # Optional in the protocol.


def server_info(result: JsonValue) -> ServerInfo | None:
    """The `serverInfo` of an `initialize` result, or None when the server sends none."""
    if not isinstance(result, dict):
        raise LspError("initialize returned something other than an object")
    info = result.get("serverInfo")
    if info is None:
        return None
    if not isinstance(info, dict) or not isinstance(info.get("name"), str) or not info["name"]:
        raise LspError("serverInfo has no name")
    version = info.get("version")
    if version is not None and not isinstance(version, str):
        raise LspError("serverInfo has a version that is not text")
    return ServerInfo(name=info["name"], version=version or None)


@dataclass(frozen=True, kw_only=True)
class Progress:
    token: Id
    kind: str  # begin, report or end.


def progress(params: JsonValue) -> Progress:
    if not isinstance(params, dict) or not _is_id(params.get("token")):
        raise LspError("$/progress has no token")
    value = params.get("value")
    if not isinstance(value, dict) or value.get("kind") not in ("begin", "report", "end"):
        raise LspError("$/progress has no work-done kind")
    return Progress(token=params["token"], kind=value["kind"])


@dataclass(frozen=True, kw_only=True)
class Location:
    uri: str
    line: int  # 0-based.
    character: int  # 0-based UTF-16.


def locations(result: JsonValue) -> list[Location]:
    """The `Location[] | null` result of `textDocument/references`."""
    if result is None:
        return []
    if not isinstance(result, list):
        raise LspError("references returned something other than a list")
    found = []
    for item in result:
        if not isinstance(item, dict) or not isinstance(item.get("uri"), str):
            raise LspError("A reference has no URI")
        start = item.get("range", {}).get("start", {}) if isinstance(item.get("range"), dict) else {}
        if not isinstance(start, dict) or type(start.get("line")) is not int or type(start.get("character")) is not int:
            raise LspError("A reference has no start position")
        found.append(Location(uri=item["uri"], line=start["line"], character=start["character"]))
    return found
