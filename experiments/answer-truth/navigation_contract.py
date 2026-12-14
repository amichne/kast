"""The fixed shapes that the navigation providers give Promptfoo and that the report reads back from an export.

Each shape is a frozen dataclass. `encode` is the only way to make the JSON form, and `decode` is the only way to read
it. The encoded form is flat and matches the exports recorded on 12 December 2026, so those exports still decode.
"""

import math
from dataclasses import dataclass
from enum import StrEnum
from typing import Any

Json = dict[str, Any]  # A decoded JSON object before `decode` admits it.


class Arm(StrEnum):
    SOURCE = "source"
    KAST = "kast"
    # The decision arm that receives the Kast list and, for a complete compiler reply, the completion statement.
    KAST_VERDICT = "kast-verdict"
    # A language server's references on the same declaration, such as JetBrains' Kotlin LSP. Retrieval only.
    LSP = "lsp"

    @property
    def uses_kast(self) -> bool:
        return self in (Arm.KAST, Arm.KAST_VERDICT)


class Evidence(StrEnum):
    """Where a presented list came from. Every value except SOURCE and COMPILER is a Kast arm's source fallback."""

    SOURCE = "source"
    COMPILER = "compiler"
    QUALIFIED = "qualified"
    COMPLETION_UNPROVEN = "kast:COMPLETION_UNPROVEN"
    NO_DECLARATION = "recipe:NO_DECLARATION"
    # Language-server references with excluded kinds removed. The protocol never states completion.
    LSP = "lsp"
    # The server gave no references reply in time. The list is empty and the case is never exact.
    LSP_NO_REPLY = "lsp:NO_REPLY"

    @property
    def fallback(self) -> bool:
        return self not in (Evidence.SOURCE, Evidence.COMPILER, Evidence.LSP, Evidence.LSP_NO_REPLY)

    @property
    def answered(self) -> bool:
        return self is not Evidence.LSP_NO_REPLY


class Mode(StrEnum):
    RETRIEVAL = "retrieval"
    AGENT = "agent"


@dataclass(frozen=True)
class Answer:
    """A provider's output: repository-relative `file:line` locations. The grader checks each location."""

    sites: list[str]

    def encode(self) -> Json:
        return {"sites": list(self.sites)}

    @staticmethod
    def decode(value: object) -> "Answer":
        record = _exact(value, {"sites"}, "answer")
        sites = record["sites"]
        if not isinstance(sites, list) or not all(isinstance(site, str) for site in sites):
            raise ValueError("An answer holds one array of location strings")
        return Answer(list(sites))


@dataclass(frozen=True, kw_only=True)
class Retrieval:
    """How one arm's list was retrieved, in the run that retrieved it."""

    arm: Arm
    run: str
    revision: str
    scope: str
    catalog: str
    evidence: Evidence
    retrieval_ms: float
    # Only an arm that uses Kast records its version; the source arm has no such field.
    kast_version: str | None
    # Only the language-server arm records the server's name and version.
    lsp_version: str | None = None

    def __post_init__(self) -> None:
        if self.arm.uses_kast != (self.kast_version is not None) or self.kast_version == "":
            raise ValueError(f"The {self.arm} arm needs a Kast version exactly when it uses Kast")
        if (self.arm is Arm.LSP) != (self.lsp_version is not None) or self.lsp_version == "":
            raise ValueError(f"The {self.arm} arm needs a server version exactly when it is the lsp arm")
        if self.arm is Arm.SOURCE:
            allowed = self.evidence is Evidence.SOURCE
        elif self.arm is Arm.LSP:
            allowed = self.evidence in (Evidence.LSP, Evidence.LSP_NO_REPLY)
        else:
            allowed = self.evidence not in (Evidence.SOURCE, Evidence.LSP, Evidence.LSP_NO_REPLY)
        if not allowed:
            raise ValueError(f"Evidence {self.evidence} does not belong to the {self.arm} arm")
        _duration(self.retrieval_ms, "retrieval")

    def encode(self) -> Json:
        return {
            "arm": self.arm.value,
            "run": self.run,
            "revision": self.revision,
            "scope": self.scope,
            "catalog": self.catalog,
            "evidence": self.evidence.value,
            "retrieval_ms": self.retrieval_ms,
            **({} if self.kast_version is None else {"kast_version": self.kast_version}),
            **({} if self.lsp_version is None else {"lsp_version": self.lsp_version}),
        }


@dataclass(frozen=True, kw_only=True)
class Usage:
    """One model turn's settings and aggregate counters. Cached input is part of input."""

    model: str
    effort: str
    cli: str
    decision_ms: float
    commands: int
    input_tokens: int
    cached_input_tokens: int
    output_tokens: int

    def __post_init__(self) -> None:
        if not (self.model and self.effort and self.cli):
            raise ValueError("A usage receipt names its model, effort and CLI")
        counters = (self.commands, self.input_tokens, self.cached_input_tokens, self.output_tokens)
        if any(type(n) is not int or n < 0 for n in counters) or self.input_tokens == 0:
            raise ValueError("Usage counters are non-negative integers, with some input")
        if self.cached_input_tokens > self.input_tokens:
            raise ValueError("Cached input cannot exceed input")
        _duration(self.decision_ms, "decision")

    def encode(self) -> Json:
        return {
            "model": self.model,
            "effort": self.effort,
            "cli": self.cli,
            "decision_ms": self.decision_ms,
            "commands": self.commands,
            "input_tokens": self.input_tokens,
            "cached_input_tokens": self.cached_input_tokens,
            "output_tokens": self.output_tokens,
        }


@dataclass(frozen=True, kw_only=True)
class RetrievalMeta:
    retrieval: Retrieval
    mode: Mode = Mode.RETRIEVAL

    def __post_init__(self) -> None:
        if self.retrieval.arm is Arm.KAST_VERDICT:
            raise ValueError("The verdict arm exists only in a decision run")

    def encode(self) -> Json:
        return self.retrieval.encode() | {"mode": self.mode.value}


@dataclass(frozen=True, kw_only=True)
class DecisionMeta:
    """A decision repeats the held retrieval, except its arm and run, and names the run that held it."""

    retrieval: Retrieval
    evidence_run: str
    input_sha256: str
    usage: Usage
    mode: Mode = Mode.AGENT

    def __post_init__(self) -> None:
        if self.retrieval.arm is Arm.LSP:
            raise ValueError("The lsp arm exists only in a retrieval run")

    def encode(self) -> Json:
        return (
            self.retrieval.encode()
            | self.usage.encode()
            | {"mode": self.mode.value, "evidence_run": self.evidence_run, "input_sha256": self.input_sha256}
        )


Metadata = RetrievalMeta | DecisionMeta

_RETRIEVAL = {"arm", "run", "revision", "scope", "catalog", "evidence", "retrieval_ms", "mode"}
_USAGE = {"model", "effort", "cli", "decision_ms", "commands", "input_tokens", "cached_input_tokens", "output_tokens"}
_DECISION = _RETRIEVAL | _USAGE | {"evidence_run", "input_sha256"}


def decode_metadata(value: object) -> Metadata:
    """Admit one exact metadata shape. Unknown, missing or mistyped fields and unknown values are errors."""
    if not isinstance(value, dict):
        raise ValueError("Metadata is a JSON object")
    mode = Mode(_text(value, "mode"))
    optional = {"kast_version", "lsp_version"}
    record = _exact(value, (_RETRIEVAL if mode is Mode.RETRIEVAL else _DECISION), "metadata", optional)
    retrieval = Retrieval(
        arm=Arm(_text(record, "arm")),
        run=_text(record, "run"),
        revision=_text(record, "revision"),
        scope=_text(record, "scope"),
        catalog=_text(record, "catalog"),
        evidence=Evidence(_text(record, "evidence")),
        retrieval_ms=_number(record, "retrieval_ms"),
        kast_version=_text(record, "kast_version") if "kast_version" in record else None,
        lsp_version=_text(record, "lsp_version") if "lsp_version" in record else None,
    )
    if mode is Mode.RETRIEVAL:
        return RetrievalMeta(retrieval=retrieval)
    usage = Usage(
        model=_text(record, "model"),
        effort=_text(record, "effort"),
        cli=_text(record, "cli"),
        decision_ms=_number(record, "decision_ms"),
        commands=record["commands"],
        input_tokens=record["input_tokens"],
        cached_input_tokens=record["cached_input_tokens"],
        output_tokens=record["output_tokens"],
    )
    return DecisionMeta(
        retrieval=retrieval,
        evidence_run=_text(record, "evidence_run"),
        input_sha256=_text(record, "input_sha256"),
        usage=usage,
    )


@dataclass(frozen=True)
class ProviderResponse:
    output: Answer
    metadata: Metadata

    def encode(self) -> Json:
        return {"output": self.output.encode(), "metadata": self.metadata.encode()}


@dataclass(frozen=True)
class GradingResult:
    """Promptfoo's assertion result: the exact-set outcome and the counts behind it, never prose about quality."""

    passed: bool
    missed: int
    extra: int

    def encode(self) -> Json:
        return {"pass": self.passed, "score": int(self.passed), "reason": f"{self.missed} missed, {self.extra} extra"}


def _exact(value: object, required: set[str], shape: str, optional: frozenset[str] | set[str] = frozenset()) -> Json:
    if not isinstance(value, dict):
        raise ValueError(f"The {shape} is a JSON object")
    keys = set(value)
    if not required <= keys or not keys <= required | optional:
        missing, unknown = sorted(required - keys), sorted(keys - required - optional)
        raise ValueError(f"The {shape} must hold exactly its fields: missing {missing}, unknown {unknown}")
    return value


def _text(record: Json, key: str) -> str:
    value = record[key]
    if not isinstance(value, str):
        raise ValueError(f"{key} is a string")
    return value


def _number(record: Json, key: str) -> float:
    value = record[key]
    if type(value) not in (int, float):
        raise ValueError(f"{key} is a number")
    return value


def _duration(ms: float, name: str) -> None:
    if not math.isfinite(ms) or ms < 0:
        raise ValueError(f"The {name} time is a finite, non-negative number of milliseconds")
