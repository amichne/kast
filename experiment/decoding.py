"""Read JSON into typed values. Each mismatch names its location; no reader returns a default."""

from __future__ import annotations

import json
from collections.abc import Mapping
from typing import cast


class ContractError(Exception):
    """A JSON document that this tool reads does not have its declared shape."""


def decode(text: str, location: str) -> object:
    try:
        return cast(object, json.loads(text))
    except json.JSONDecodeError as error:
        raise ContractError(f"{location}: this is not JSON: {error}") from error


def as_object(value: object, location: str) -> Mapping[str, object]:
    if not isinstance(value, dict):
        raise ContractError(f"{location}: an object is required")
    return cast(Mapping[str, object], value)


def as_list(value: object, location: str) -> list[object]:
    if not isinstance(value, list):
        raise ContractError(f"{location}: a list is required")
    return cast(list[object], value)


def closed_object(value: object, keys: frozenset[str], location: str) -> Mapping[str, object]:
    """An object of a document that this tool owns: each key is required and no other key is accepted."""
    fields = as_object(value, location)
    if frozenset(fields) != keys:
        raise ContractError(f"{location}: missing {sorted(keys - fields.keys())}, unknown {sorted(fields.keys() - keys)}")
    return fields


def field(value: Mapping[str, object], key: str, location: str) -> object:
    if key not in value:
        raise ContractError(f"{location}.{key}: the field is missing")
    return value[key]


def text(value: Mapping[str, object], key: str, location: str) -> str:
    found = field(value, key, location)
    if not isinstance(found, str) or not found:
        raise ContractError(f"{location}.{key}: a string that is not empty is required")
    return found


def natural(value: Mapping[str, object], key: str, location: str) -> int:
    found = field(value, key, location)
    if not isinstance(found, int) or isinstance(found, bool) or found < 0:
        raise ContractError(f"{location}.{key}: an integer of 0 or more is required")
    return found


def positive(value: Mapping[str, object], key: str, location: str) -> int:
    found = natural(value, key, location)
    if found == 0:
        raise ContractError(f"{location}.{key}: an integer of 1 or more is required")
    return found
