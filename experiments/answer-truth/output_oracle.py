"""Cross-check the external projects' direct calls with the existing javap reader.

A callable reference is not an invoke of the target method. Source inspection
separately supplies the Java method reference and the expected walk and flow edges.
"""

from __future__ import annotations

from collections import Counter
from pathlib import Path

from answer_truth import javap, parse_javap_sets
from callsite_oracle import MethodId
from output_cases import CASES

STRING = "Ljava/lang/String;"
RESPONSE = "org/nanohttpd/protocols/http/response/"
COMMAND = "com/beust/jcommander/"
PARSER = "com/eclipsesource/json/JsonParser"
COUNTS = "com/jakewharton/picnic/IntCounts"
GET_PROPERTY = MethodId("java/lang/System", "getProperty", f"({STRING}){STRING}")
TARGETS = {
    "grid-get": MethodId("com/ginsberg/advent2024/Day10", "get", "(Ljava/util/List;Lcom/ginsberg/advent2024/Point2D;)I"),
    "read-carry": MethodId(COUNTS, "get", "(I)I"),
    "write-carry": MethodId(COUNTS, "set", "(II)V"),
    "string-value": MethodId("com/eclipsesource/json/Json", "value", f"({STRING})Lcom/eclipsesource/json/JsonValue;"),
    "member-name": MethodId(PARSER, "readName", f"(){STRING}"),
    "read-string": MethodId(PARSER, "readStringInternal", f"(){STRING}"),
    "text-response": MethodId(RESPONSE + "Response", "newFixedLengthResponse",
                              f"(L{RESPONSE}IStatus;{STRING}{STRING})L{RESPONSE}Response;"),
    "stream-response": MethodId(RESPONSE + "Response", "newFixedLengthResponse",
                                f"(L{RESPONSE}IStatus;{STRING}Ljava/io/InputStream;J)L{RESPONSE}Response;"),
    "parse-flag": MethodId(COMMAND + "JCommander", "parse", f"(Z[{STRING})V"),
    "add-value": MethodId(COMMAND + "ParameterDescription", "addValue", f"({STRING}{STRING}ZZI)Ljava/lang/Object;"),
    "method": MethodId(COMMAND + "Parameterized", "createParameterizedFromMethod",
                       f"(Ljava/lang/reflect/Method;)L{COMMAND}Parameterized;"),
    "json-property": GET_PROPERTY,
    "http-property": GET_PROPERTY,
    "cli-property": GET_PROPERTY,
}


def verify_calls(project: str, root: Path) -> None:
    """A mismatch is an input failure, before any Kast question."""
    outputs = [(javap(root / "build/classes" / language / "main"), f"src/main/{language}")
               for language in ("kotlin", "java")]

    def lines(file: str) -> int:
        # Inlined standard-library classes can name a source outside this module.
        path = root / file
        return len(path.read_text(encoding="utf-8").splitlines()) if path.is_file() else 0

    methods = parse_javap_sets(outputs, lines)
    if not methods:
        raise ValueError(f"NO_COMPILED_METHODS: {project}")
    calls = Counter((target, f"{method.path}:{line}") for method in methods for target, line in method.calls)
    for case in CASES:
        if case.project != project or case.command[0] not in ("uses", "rule"):
            continue
        target = TARGETS[case.id]
        expected = Counter(row for row in case.expected if not row.startswith("ref:"))
        found = Counter({site: count for (called, site), count in calls.items() if called == target})
        if expected != found:
            raise ValueError(f"BYTECODE_DIFFERS: {case.id} missing={expected - found} extra={found - expected}")
