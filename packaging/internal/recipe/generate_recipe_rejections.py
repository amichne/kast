#!/usr/bin/env python3
"""Generate the shell function that prints each kast-recipe rejection from its JSON Schema.

`recipe-rejections.schema.json` is the one definition of every `RECIPE_REJECTED` document. This
generator writes `agent-tools/skills/kast/scripts/recipe-rejections.sh`, which `kast-recipe`
sources. Its `refuse FAILURE [VALUE...]` prints one rejection and exits with the status that the
definition's `x-recipe-exit` names: `usage` exits 2 for invalid arguments, and `refusal` exits 64 for
a valid request that the recipe cannot answer.

Each schema property is a constant, which the generator encodes here, or a value that `refuse`
takes in property order. Text and enumerated tokens are escaped as JSON strings at run time. A
count must be a JSON integer. A fragment is a JSON array or object that Kast's encoder or a recipe
projection already wrote. The generator accepts only this subset of JSON Schema and refuses any
other shape.

Run it through `mise run generated --write recipe-rejections`.
"""

from __future__ import annotations

import json
import sys
from dataclasses import dataclass
from enum import StrEnum
from pathlib import Path
from typing import assert_never, cast

ROOT = Path(__file__).resolve().parents[3]
SCHEMA = Path("packaging/internal/recipe/recipe-rejections.schema.json")
OUTPUT = Path("agent-tools/skills/kast/scripts/recipe-rejections.sh")
DOCUMENT_TYPE = "RECIPE_REJECTED"
# The recipe's exit status for a call that breaks this contract.
MISUSED = 70


class Exit(StrEnum):
    """What a rejection rejects, as each definition's `x-recipe-exit` names it."""

    # The arguments are invalid: the status of every Kast usage error.
    USAGE = "usage"
    # The arguments are valid, but the recipe cannot answer them.
    REFUSAL = "refusal"


def status(exit_class: Exit) -> int:
    match exit_class:
        case Exit.USAGE:
            return 2
        case Exit.REFUSAL:
            return 64
        case _:
            assert_never(exit_class)


class Refusal(StrEnum):
    SCHEMA_UNREADABLE = "SCHEMA_UNREADABLE"
    # oneOf does not name each definition once, in definition order.
    VARIANTS_MISMATCHED = "VARIANTS_MISMATCHED"
    # Not an object with additionalProperties false and every property required.
    VARIANT_NOT_CLOSED = "VARIANT_NOT_CLOSED"
    # type and failure are not the first two properties, or type is not the document type.
    ENVELOPE_INVALID = "ENVELOPE_INVALID"
    # Not an upper-case token, or not equal to the name of its definition.
    FAILURE_INVALID = "FAILURE_INVALID"
    # A property shape outside the generator's subset.
    PROPERTY_UNSUPPORTED = "PROPERTY_UNSUPPORTED"
    # x-recipe-exit is absent or names no Exit.
    EXIT_INVALID = "EXIT_INVALID"


@dataclass(frozen=True, slots=True)
class Refused:
    refusal: Refusal
    subject: str


@dataclass(frozen=True, slots=True)
class Constant:
    name: str
    value: str


@dataclass(frozen=True, slots=True)
class Text:
    name: str


@dataclass(frozen=True, slots=True)
class Token:
    name: str
    values: tuple[str, ...]


@dataclass(frozen=True, slots=True)
class Count:
    name: str


class Container(StrEnum):
    ARRAY = "array"
    OBJECT = "object"


@dataclass(frozen=True, slots=True)
class Fragment:
    name: str
    container: Container


type Value = Text | Token | Count | Fragment
type Property = Constant | Value


@dataclass(frozen=True, slots=True)
class Rejection:
    failure: str
    exit: Exit
    properties: tuple[Property, ...]  # after type and failure, in document order


# --- Schema ingress -------------------------------------------------------------------------------

type JsonObject = dict[str, object]


def json_object(value: object) -> JsonObject | None:
    """VALUE as a JSON object, or None for any other JSON value."""
    if isinstance(value, dict):
        entries = cast(dict[object, object], value)
        if all(isinstance(key, str) for key in entries):
            return cast(JsonObject, entries)
    return None


def strings(value: object) -> tuple[str, ...] | None:
    """VALUE as a list of non-empty strings, or None for any other JSON value."""
    if isinstance(value, list):
        items = cast(list[object], value)
        if all(isinstance(item, str) and item != "" for item in items):
            return tuple(cast(list[str], items))
    return None


def is_token(value: str) -> bool:
    return value != "" and all(c in "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_" for c in value)


def parse_property(failure: str, name: str, shape: JsonObject) -> Property | Refused:
    keys = set(shape) - {"description"}
    constant = shape.get("const")
    values = strings(shape.get("enum"))
    match shape.get("type"):
        case None if keys == {"const"} and isinstance(constant, str):
            return Constant(name, constant)
        case "string" if keys == {"type", "enum"} and values:
            return Token(name, values)
        case "string" if keys == {"type", "minLength"} and shape["minLength"] == 1:
            return Text(name)
        case "integer" if keys == {"type", "minimum"} and shape["minimum"] == 0:
            return Count(name)
        case "array" if "items" in keys:
            return Fragment(name, Container.ARRAY)
        case "object" if keys & {"properties", "additionalProperties"}:
            return Fragment(name, Container.OBJECT)
        case _:
            return Refused(Refusal.PROPERTY_UNSUPPORTED, f"{failure}.{name}")


def parse_rejection(failure: str, variant: JsonObject) -> Rejection | Refused:
    if not is_token(failure):
        return Refused(Refusal.FAILURE_INVALID, failure)
    shapes = json_object(variant.get("properties"))
    if (
        shapes is None
        or variant.get("type") != "object"
        or variant.get("additionalProperties") is not False
        or variant.get("required") != list(shapes)
    ):
        return Refused(Refusal.VARIANT_NOT_CLOSED, failure)
    names = list(shapes)
    if names[:2] != ["type", "failure"] or shapes["type"] != {"const": DOCUMENT_TYPE}:
        return Refused(Refusal.ENVELOPE_INVALID, failure)
    if shapes["failure"] != {"const": failure}:
        return Refused(Refusal.FAILURE_INVALID, failure)
    exit_value = variant.get("x-recipe-exit")
    if exit_value not in {member.value for member in Exit}:
        return Refused(Refusal.EXIT_INVALID, failure)
    exit_class = Exit(cast(str, exit_value))
    properties: list[Property] = []
    for name in names[2:]:
        shape = json_object(shapes[name])
        if shape is None:
            return Refused(Refusal.PROPERTY_UNSUPPORTED, f"{failure}.{name}")
        match parse_property(failure, name, shape):
            case Refused() as refused:
                return refused
            case Constant() | Text() | Token() | Count() | Fragment() as parsed:
                properties.append(parsed)
    return Rejection(failure, exit_class, tuple(properties))


def parse_schema(text: str) -> tuple[Rejection, ...] | Refused:
    try:
        document = json_object(json.loads(text))
    except json.JSONDecodeError as error:
        return Refused(Refusal.SCHEMA_UNREADABLE, str(error))
    definitions = json_object(document.get("$defs")) if document is not None else None
    if document is None or definitions is None:
        return Refused(Refusal.SCHEMA_UNREADABLE, "$defs")
    if document.get("oneOf") != [{"$ref": f"#/$defs/{failure}"} for failure in definitions]:
        return Refused(Refusal.VARIANTS_MISMATCHED, "oneOf")
    rejections: list[Rejection] = []
    for failure, definition in definitions.items():
        variant = json_object(definition)
        if variant is None:
            return Refused(Refusal.VARIANT_NOT_CLOSED, failure)
        match parse_rejection(failure, variant):
            case Refused() as refused:
                return refused
            case Rejection() as rejection:
                rejections.append(rejection)
    return tuple(rejections)


# --- Shell egress ---------------------------------------------------------------------------------


def quoted(text: str) -> str:
    """One shell word that holds TEXT exactly."""
    return "'" + text.replace("'", "'\\''") + "'"


def encoded(text: str) -> str:
    """TEXT as a JSON string, as Python's encoder writes it. The shell escaper matches it."""
    return json.dumps(text, ensure_ascii=False)


def guard(value: Value, word: str) -> str:
    """The shell test that admits WORD, the value's positional parameter, or reports a misuse."""
    misuse = "rejection_misuse"
    match value:
        case Text():
            return f'[ -n "{word}" ] || {misuse}'
        case Token(values=values):
            admitted = "|".join(quoted(v) for v in values)
            return f'case "{word}" in {admitted}) ;; *) {misuse} ;; esac'
        case Count():
            return (
                f'case "{word}" in 0|[1-9]|[1-9]*[0-9]) ;; *) {misuse} ;; esac; '
                f'case "{word}" in *[!0-9]*) {misuse} ;; esac'
            )
        case Fragment(container=container):
            match container:
                case Container.ARRAY:
                    return f"case \"{word}\" in '['*']') ;; *) {misuse} ;; esac"
                case Container.OBJECT:
                    return f"case \"{word}\" in '{{'*'}}') ;; *) {misuse} ;; esac"
        case _:
            assert_never(value)


def emitted(value: Value, word: str) -> str:
    """The shell word that prints WORD as the value's JSON."""
    match value:
        case Text() | Token():
            return f'"$(rejection_text "{word}")"'
        case Count() | Fragment():
            return f'"{word}"'
        case _:
            assert_never(value)


def branch(rejection: Rejection) -> str:
    """The case branch that checks and prints one rejection.

    Constant text alternates with each value in the printed words.
    """
    literal = '{"type":' + encoded(DOCUMENT_TYPE) + ',"failure":' + encoded(rejection.failure)
    words: list[str] = []
    checks: list[str] = []
    for prop in rejection.properties:
        match prop:
            case Constant(name=name, value=value):
                literal += "," + encoded(name) + ":" + encoded(value)
            case Text(name=name) | Token(name=name) | Count(name=name) | Fragment(name=name):
                position = len(checks) + 2
                word = f"${{{position}}}" if position > 9 else f"${position}"
                checks.append(guard(prop, word))
                words.extend((quoted(literal + "," + encoded(name) + ":"), emitted(prop, word)))
                literal = ""
            case _:
                assert_never(prop)
    words.append(quoted(literal + "}"))
    lines = [
        f"        {rejection.failure})",
        f'            [ "$#" -eq {len(checks) + 1} ] || rejection_misuse',
        *(f"            {check}" for check in checks),
        f"            printf '{'%s' * len(words)}\\n' {' '.join(words)}",
        f"            exit {status(rejection.exit)} ;;",
    ]
    return "\n".join(lines)


def usage_line(rejection: Rejection) -> str:
    names = "".join(
        " " + p.name.upper() for p in rejection.properties if not isinstance(p, Constant)
    )
    return f"#   refuse {rejection.failure}{names}  (exit {status(rejection.exit)})"


TEMPLATE = r"""# shellcheck shell=sh
# Generated from @SCHEMA@ by @GENERATOR@. Do not edit.
# Change the schema, then run `mise run generated --write recipe-rejections`.
#
# refuse FAILURE [VALUE...] prints the rejection that the schema defines for FAILURE and exits 2
# for invalid arguments or 64 for a valid request that the recipe cannot answer, as each line
# below states. It takes one VALUE for each property that is not a constant, in document order:
@USAGES@
# A call with an unknown failure, or with a value that its property does not admit, is a defect
# in the recipe. It prints nothing on stdout, names the call on stderr and exits @MISUSED@.

# VALUE as a JSON string. A quote, a backslash and each control character are escaped as
# Python's JSON encoder escapes them. Every other byte stays as it is, so VALUE must be UTF-8.
rejection_text() {
    REJECTION_TEXT=$1 LC_ALL=C awk 'BEGIN {
        for (i = 1; i < 32; i++) code[sprintf("%c", i)] = sprintf("\\u%04x", i)
        code["\b"] = "\\b"; code["\f"] = "\\f"; code["\n"] = "\\n"
        code["\r"] = "\\r"; code["\t"] = "\\t"; code["\""] = "\\\""; code["\\"] = "\\\\"
        text = ENVIRON["REJECTION_TEXT"]; out = "\""
        for (i = 1; i <= length(text); i++) {
            c = substr(text, i, 1); out = out ((c in code) ? code[c] : c)
        }
        printf "%s\"", out
    }'
}

rejection_misuse() {
    printf 'kast-recipe: defect: refuse %s does not match recipe-rejections.schema.json\n' \
        "$rejection_call" >&2
    exit @MISUSED@
}

refuse() {
    rejection_call="$*"
    case "${1:-}" in
@BRANCHES@
        *) rejection_misuse ;;
    esac
}
"""


def render(rejections: tuple[Rejection, ...]) -> str:
    replacements = {
        "@SCHEMA@": SCHEMA.as_posix(),
        "@GENERATOR@": Path(__file__).resolve().relative_to(ROOT).as_posix(),
        "@USAGES@": "\n".join(usage_line(rejection) for rejection in rejections),
        "@BRANCHES@": "\n".join(branch(rejection) for rejection in rejections),
        "@MISUSED@": str(MISUSED),
    }
    text = TEMPLATE
    for marker, value in replacements.items():
        text = text.replace(marker, value)
    return text


def main(arguments: list[str]) -> int:
    if arguments:
        print("usage: generate_recipe_rejections.py", file=sys.stderr)
        return 2
    try:
        text = (ROOT / SCHEMA).read_text(encoding="utf-8")
    except OSError as error:
        print(f"{Refusal.SCHEMA_UNREADABLE}: {SCHEMA}: {error}", file=sys.stderr)
        return 1
    match parse_schema(text):
        case Refused(refusal=refusal, subject=subject):
            print(f"{refusal}: {subject}", file=sys.stderr)
            return 1
        case tuple() as rejections:
            _ = (ROOT / OUTPUT).write_text(render(rejections), encoding="utf-8")
            return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
