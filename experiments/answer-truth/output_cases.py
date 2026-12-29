"""Fixed questions on the source trees in output_workspaces. Expected sites come from source and class files."""

from __future__ import annotations

from dataclasses import dataclass


@dataclass(frozen=True)
class Edit:
    file: str
    line: int
    old: str
    new: str


@dataclass(frozen=True)
class Rule:
    key: str
    directory: str
    baseline: bool = False


@dataclass(frozen=True)
class Case:
    project: str
    id: str
    command: tuple[str, ...]
    expected: tuple[str, ...]
    state: str = "COMPLETE"
    edit: Edit | None = None
    rule: Rule | None = None
    prerequisite: tuple[str, ...] = ()


def subject(name: str, file: str, line: int) -> tuple[str, ...]:
    return ("--name", name, "--file", file, "--line", str(line))


def sites(path: str, *lines: int) -> tuple[str, ...]:
    return tuple(f"{path}:{line}" for line in lines)


def uses(project: str, label: str, target: tuple[str, ...], *rows: str) -> Case:
    return Case(project, label, ("uses", *target), rows)


def walk(project: str, label: str, target: tuple[str, ...], depth: int, *edges: str) -> Case:
    return Case(project, label, ("walk", *target, "--relation", "callers", "--depth", str(depth)), edges)


def review(project: str, label: str, edit: Edit, name: str, *rows: str) -> Case:
    return Case(project, label, ("affected", "--base", "HEAD"), (name, *rows), edit=edit)


def forbid(project: str, label: str, key: str, state: str, *rows: str,
           baseline: bool = False, edit: Edit | None = None) -> Case:
    rule = Rule(key, "app" if project == "jvm" else ".", baseline)
    return Case(project, label, ("rule", "check"), rows, state, edit=edit, rule=rule)


APP = "app/src/main/kotlin/app/"
LEGACY = "legacy/src/main/kotlin/legacy/"
MONEY = LEGACY + "Money.kt"
ACCESS = LEGACY + "Accessors.kt"
SHAPES = APP + "Shapes.kt"
FLOW = APP + "Flow.kt"
SETTLE = APP + "Settlement.kt"
TEST = "app/src/test/kotlin/app/TransferTest.kt"
STORED = ("ref:app/src/main/java/app/JavaClient.java:13", f"ref:{SHAPES}:36")
REFUND = "v1:function:legacy.refund:(legacy.Order)"
PROPERTY = "v1:library:java_method:java.lang.System.getProperty:(java.lang.String)"
PRODUCER = ("--seed", "1", "--relation-sources=production", "--accepted-completeness=partial")
CHECKOUT = ("recipe", "collect", *subject("checkoutStep", FLOW, 27), "--relation", "callers")
REFUND_STEP = ("recipe", "collect", *subject("refundStep", FLOW, 29), "--relation", "callers")

GRID = "src/main/kotlin/com/ginsberg/advent2024/Day10.kt"
DISK = "src/main/kotlin/com/ginsberg/advent2024/Day09.kt"
COUNTS = "src/main/kotlin/com/jakewharton/picnic/IntCounts.kt"
TABLE = "src/main/kotlin/com/jakewharton/picnic/model.kt"
JSON = "src/main/java/com/eclipsesource/json/"
PARSER = JSON + "JsonParser.java"
VALUE = (*sites(JSON + "JsonArray.java", 225, 348), *sites(JSON + "JsonObject.java", 305, 468),
         *sites(JSON + "JsonValue.java", 190))
HTTP = "src/main/java/org/nanohttpd/protocols/http/"
RESPONSE = HTTP + "response/Response.java"
TEXT = (*sites(RESPONSE, 432), *sites(HTTP + "NanoHTTPD.java", 550), *sites(HTTP + "HTTPSession.java", 446, 450, 454))
CLI = "src/main/java/com/beust/jcommander/"
COMMANDER = CLI + "JCommander.java"
PARAMETER = CLI + "ParameterDescription.java"
METHOD = CLI + "Parameterized.java"

# Walk rows are depth:file:caller-declaration-line@call-site-line. Repeated lines count repeatedly.
# A flow is one ordered path, including its seed, each edge and the frontier. Each stays in one file.
CASES = (
    Case("jvm", "overload-keys", ("query", "--name", "refund", "--in", "legacy", "--source-set", "main",
                                  "--fields", "key,signature"),
         (REFUND, "v1:function:legacy.refund:(legacy.Invoice)")),
    Case("jvm", "order-parameter", ("query", "--name", "refund", "--kind", "function", "--in", "legacy",
                                    "--parameters", "(legacy.Order)", "--fields", "key,signature"), (REFUND,)),
    Case("jvm", "order-by-key", ("query", "--key", REFUND, "--relation", "callers", "--fields", "key,signature"),
         ("v1:function:app.refundOrder:()",)),
    uses("jvm", "order", subject("refund", MONEY, 11), *sites(SHAPES, 28)),
    uses("jvm", "invoice", subject("refund", MONEY, 13), *sites(SHAPES, 30)),
    uses("jvm", "renamed", subject("aliased", MONEY, 21), *sites(SHAPES, 38)),
    uses("jvm", "references", subject("stored", MONEY, 19), *STORED),
    uses("jvm", "unused", subject("orphan", MONEY, 15)),
    uses("jvm", "mixed", subject("charge", MONEY, 9), *sites(SHAPES, 15, 18, 19, 22, 25),
         "legacy/src/main/java/legacy/JavaStore.java:8"),
    uses("jvm", "transfer", subject("transfer", APP + "Transfer.kt", 5), f"{SETTLE}:3", f"ref:{SETTLE}:5", f"{TEST}:3"),
    Case("jvm", "shared", (*REFUND_STEP, "--intersect"), (FLOW + ":chargeAndRefund",), prerequisite=CHECKOUT),
    Case("jvm", "only-checkout", (*CHECKOUT, "--minus"), (FLOW + ":chargeStepOnly",), prerequisite=REFUND_STEP),
    walk("jvm", "getter", subject("behindGetter", ACCESS, 3), 3, f"1:{ACCESS}:5@5", f"2:{ACCESS}:7@7"),
    Case("jvm", "customer", ("impact", *subject("loadCustomer", FLOW, 11), *PRODUCER),
         (f"{FLOW}:14 LOCAL_BINDING@14 LOCAL_READ@15 ARGUMENT@15 SOURCE_CALL_ENTRY@18 LOCAL_READ@19 "
          "FIELD_READ@19 LOCAL_BINDING@19 LOCAL_READ@20 ARGUMENT@20 SOURCE_CALL_ENTRY@6 LOCAL_READ@7 "
          "UNRESOLVED_FLOW:EXTERNAL_CALL@7",), "PARTIAL"),
    forbid("jvm", "forbid-order", REFUND, "VIOLATED", f"{SHAPES}:28"),
    forbid("jvm", "forbid-alias", "v1:function:legacy.aliased:()", "VIOLATED", f"{SHAPES}:38"),
    forbid("jvm", "forbid-unused", "v1:function:legacy.orphan:()", "PROVEN_ABSENT"),
    forbid("jvm", "forbid-stored", "v1:function:legacy.stored:()", "NOT_PROVEN", *STORED),
    forbid("jvm", "accepted", REFUND, "PROVEN_ABSENT", "accepted:1", baseline=True),
    forbid("jvm", "extra", REFUND, "VIOLATED", *sites(SHAPES, 28, 28), "accepted:0", "EXCEEDED:1->2",
           baseline=True, edit=Edit(SHAPES, 28, "refund(Order())", "refund(Order()) + refund(Order())")),
    forbid("jvm", "stale", REFUND, "VIOLATED", "accepted:0", "STALE:1->0",
           baseline=True, edit=Edit(SHAPES, 28, "refund(Order())", "refund(Invoice())")),
    review("jvm", "swap-accounts", Edit(APP + "Transfer.kt", 5, "from: Account, to: Account", "to: Account, from: Account"),
           "transfer", *sites(SETTLE, 3, 5), f"test:{TEST}:3"),
    uses("advent", "grid-get", subject("get", GRID, 44), *sites(GRID, 56, 61, 61)),
    walk("advent", "grid-walk", subject("get", GRID, 44), 3, f"1:{GRID}:47@56", f"1:{GRID}:47@61", f"1:{GRID}:47@61",
         f"2:{GRID}:34@37", f"3:{GRID}:30@30", f"3:{GRID}:32@32"),
    Case("advent", "blocks", ("impact", *subject("findAllBlocks", DISK, 70), *PRODUCER),
         (f"{DISK}:43 LOCAL_BINDING@43 LOCAL_READ@44 UNRESOLVED_FLOW:NESTED_EXECUTION@44",
          f"{DISK}:43 LOCAL_BINDING@43 LOCAL_READ@50 UNRESOLVED_FLOW:EXTERNAL_CALL@50"), "PARTIAL"),
    uses("picnic", "read-carry", subject("get", COUNTS, 9), *sites(TABLE, 49, 51, 75, 77)),
    uses("picnic", "write-carry", subject("set", COUNTS, 11), *sites(TABLE, 51, 67, 77)),
    review("picnic", "carry-default", Edit(COUNTS, 9, ">= size) 0", ">= size) 1"), "get", *sites(TABLE, 49, 51, 75, 77)),
    uses("json", "string-value", subject("value", JSON + "Json.java", 132), *VALUE),
    uses("json", "member-name", subject("readName", PARSER, 257), *sites(PARSER, 238)),
    uses("json", "read-string", subject("readStringInternal", PARSER, 303), *sites(PARSER, 261, 300)),
    walk("json", "parse-walk", subject("readStringInternal", PARSER, 303), 2,
         f"1:{PARSER}:257@261", f"1:{PARSER}:298@300", f"2:{PARSER}:223@238", f"2:{PARSER}:159@171"),
    forbid("json", "json-property", PROPERTY, "PROVEN_ABSENT"),
    review("json", "null-string", Edit(JSON + "Json.java", 133, "string == null ? NULL : ", ""), "value", *VALUE),
    uses("http", "text-response", subject("newFixedLengthResponse", RESPONSE, 408), *TEXT),
    uses("http", "stream-response", subject("newFixedLengthResponse", RESPONSE, 401), *sites(RESPONSE, 395, 411, 424)),
    forbid("http", "http-property", PROPERTY, "VIOLATED", HTTP + "tempfiles/DefaultTempFileManager.java:60"),
    review("http", "swap-strings", Edit(RESPONSE, 408, "String mimeType, String txt", "String txt, String mimeType"),
           "newFixedLengthResponse", *TEXT),
    uses("cli", "parse-flag", subject("parse", COMMANDER, 359), *sites(COMMANDER, 345, 356)),
    uses("cli", "method", subject("createParameterizedFromMethod", METHOD, 154), f"{METHOD}:130", f"ref:{METHOD}:145"),
    uses("cli", "add-value", subject("addValue", PARAMETER, 235), f"{PARAMETER}:232", f"{COMMANDER}:1010"),
    # Java declaration ranges include attached Javadoc. parseValues starts at the comment on 734.
    walk("cli", "validation", subject("validateOptions", COMMANDER, 385), 2,
         f"1:{COMMANDER}:363@370", f"2:{COMMANDER}:359@360", f"2:{COMMANDER}:734@887"),
    forbid("cli", "cli-property", PROPERTY, "VIOLATED", f"{COMMANDER}:1375", f"{PARAMETER}:432"),
    review("cli", "swap-flags", Edit(PARAMETER, 235, "boolean isDefault, boolean validate",
                                    "boolean validate, boolean isDefault"),
           "addValue", f"{PARAMETER}:232", f"{COMMANDER}:1010"),
    review("cli", "access", Edit(METHOD, 161, "m.setAccessible(true)", "m.setAccessible(false)"),
           "createParameterizedFromMethod", *sites(METHOD, 130, 145)),
)
