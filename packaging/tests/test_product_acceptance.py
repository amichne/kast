"""Scripted contract tests only; these fixtures never establish native qualification."""

from __future__ import annotations

import contextlib
import hashlib
import json
import os
import sys
import tempfile
import unittest
from collections.abc import Callable, Iterator, Mapping
from dataclasses import asdict, dataclass, replace
from pathlib import Path
from types import SimpleNamespace
from typing import cast
from unittest.mock import patch

import composed_host_probe as host_probe
import local_product_inputs as local
import managed_release as product
import product_acceptance as acceptance
import product_lifecycle_probe as probe


@dataclass(frozen=True)
class Location:
    file: str


@dataclass(frozen=True)
class Target:
    qualified_identity: str = "fixture.staticcallbacks.invocation.invokeCallback"


@dataclass(frozen=True)
class Edge:
    target: Target = Target()
    coverage: str = "EXACT_COMPILER_CONFIRMED"
    provenance: str = "K2_AUTHORED_SOURCE"


@dataclass(frozen=True)
class Row:
    name: str
    location: Location
    connections: tuple[Edge, ...] = ()


@dataclass(frozen=True)
class Range:
    start_inclusive: int
    end_exclusive: int


@dataclass(frozen=True)
class Span:
    file: str
    range: Range


@dataclass(frozen=True)
class Occurrence:
    occurrence: Span
    context: str
    target: Target = Target("fixture.reference.target.ReferenceOuter.Nested")
    coverage: str = "EXACT_COMPILER_CONFIRMED"
    provenance: str = "K2_AUTHORED_SOURCE"


@dataclass(frozen=True)
class ReferenceRow:
    occurrence: Occurrence


@dataclass(frozen=True)
class Coverage:
    exhaustive: bool = True


@dataclass(frozen=True)
class Summary:
    failure_count: int = 0
    omission_count: int = 0


@dataclass(frozen=True)
class Live:
    host: str = "compiler-workspace-one"
    root: str = "/owned/workspace"


@dataclass(frozen=True)
class Semantic:
    items: tuple[Row | ReferenceRow, ...]
    status: str = "COMPLETE"
    coverage: Coverage = Coverage()
    original_evidence_summary: Summary = Summary()
    live: Live = Live()


@dataclass(frozen=True)
class Reply:
    document: Semantic
    type: str = "COMPLETE"


@dataclass(frozen=True)
class CatalogTool:
    name: str


@dataclass(frozen=True)
class Catalog:
    tools: tuple[CatalogTool, ...]


@dataclass(frozen=True)
class CatalogReply:
    catalog: Catalog
    type: str = "CATALOG"


@dataclass(frozen=True)
class RejectedReply:
    failure: str = "CATALOG_UNAVAILABLE"
    type: str = "REJECTED"


@dataclass(frozen=True)
class Rejection:
    reason: str = "UNKNOWN_REFERENCE"


@dataclass(frozen=True)
class RejectedDocument:
    document: Rejection = Rejection()
    type: str = "REJECTED_DOCUMENT"


@dataclass(frozen=True)
class ReadRecovery:
    kind: str = "RESTART_READ"


@dataclass(frozen=True)
class MovedRead:
    """A moved hosted read as contract 24 Control prints it."""

    detail: str = "MOVED"
    stage: str = "CONTENT_REVALIDATION"
    recovery: ReadRecovery = ReadRecovery()
    schema_version: int = 1
    outcome: str = "REJECTED"
    failure: str = "FRESHNESS_REJECTED"


@dataclass(frozen=True)
class HostMovedRead:
    """A moved hosted read as Control printed it before contract 24, in the host transport spelling."""

    detail: str = "MOVED"
    stage: str = "CONTENT_REVALIDATION"
    recovery: ReadRecovery = ReadRecovery("restart_read")
    schemaVersion: int = 1
    outcome: str = "rejected"
    failure: str = "FRESHNESS_REJECTED"


@dataclass(frozen=True)
class MovedReply:
    document: MovedRead | HostMovedRead = MovedRead()
    type: str = "REJECTED_DOCUMENT"


@dataclass(frozen=True)
class ComponentBindings:
    runtimeSha256: str
    controlSha256: str


@dataclass(frozen=True)
class ComponentReceiptFixture:
    bundleSha256: str
    containers: ComponentBindings
    probe: Coverage = Coverage()
    qualification: str = "COMPLETE"
    qualificationStage: str = "COMPONENT_NATIVE"
    sourceRevision: str = "a" * 40
    harnessSha256: str = "9" * 64


@dataclass(frozen=True)
class WorkspaceRecord:
    id: str
    workspace: str
    gradleHome: str
    name: str = "acceptance"
    schemaVersion: int = 2


@dataclass(frozen=True)
class Generation:
    runtime: str
    archiveSha256: str
    schemaVersion: int = 1
    generation: str | None = None


@dataclass(frozen=True)
class RuntimeReference:
    """Only the installed-reference projection consumed by Host observation."""

    runtimeRoot: str
    runtimeArchiveSha256: str


def record() -> product.ProductRecord:
    targets = tuple(
        product.ProductTarget(
            target,
            product.ProductInputs("1" * 64, "2" * 64, "3" * 64, "4" * 64),
            product.ProductAsset("bundle-" + target, "5" * 64, 10),
            product.ProductAsset("runtime-" + target, "6" * 64, 20),
            product.NativeQualification(
                product.ProductAsset("receipt-" + target, "7" * 64, 30),
                product.ProductProducer(56, 2, ".github/workflows/composed-linux.yml"),
                "5" * 64,
                "6" * 64,
                "8" * 64,
            ),
        )
        for target in product.PRODUCT_TARGETS
    )
    return product.ProductRecord(
        2,
        "amichne/kast",
        "a" * 40,
        "b" * 40,
        "0.0.123",
        product.ProductProducer(123, 2, ".github/workflows/ci.yml"),
        targets,
    )


@dataclass(frozen=True)
class ControlStage:
    stage: str
    outcome: str
    pid: int
    generation: str | None = None
    elapsedNanos: int = 1
    bytes: int | None = None
    event: str = "kast_control_stage"


def trace(*events: ControlStage) -> bytes:
    return b"".join(json.dumps(asdict(event)).encode() + b"\n" for event in events)


@dataclass(frozen=True)
class FrontendTrace:
    callerProcessId: int
    processId: int
    serviceGeneration: str
    type: str = "frontend_trace"


class AcceptanceTest(unittest.TestCase):
    def test_restart_reads_issue_only_one_fresh_command_and_keep_both_responses(self) -> None:
        moved = json.dumps(asdict(MovedReply())).encode()
        complete = json.dumps(asdict(Reply(Semantic(())))).encode()
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            runner = probe.Probe(root, root, root, {})
            for read in probe.RestartRead:
                for status, raw in ((0, complete), (10, moved)):
                    with self.subTest(read=read, status=status):
                        replies = (
                            probe.CapturedRun(10, moved, b"first", (), False),
                            probe.CapturedRun(status, raw, b"second", (), False),
                        )
                        with patch.object(probe, "run_captured", side_effect=replies) as invoke:
                            if status == 0:
                                self.assertEqual(
                                    raw,
                                    runner.read_after_restart(
                                        read, root, probe.AnswerContract.CONTRACT_24
                                    ),
                                )
                            else:
                                with self.assertRaisesRegex(ValueError, "fresh-read"):
                                    _ = runner.read_after_restart(
                                        read, root, probe.AnswerContract.CONTRACT_24
                                    )
                        self.assertEqual(2, invoke.call_count)
                        # The same command, environment and input; only the start time differs.
                        first, fresh = (call.args for call in invoke.call_args_list)
                        self.assertEqual(first[:-1], fresh[:-1])
                        self.assertEqual(moved, (root / f"{read.value}.stdout").read_bytes())
                        self.assertEqual(
                            raw, (root / f"{read.value}-fresh-read.stdout").read_bytes()
                        )
                        self.assertEqual(b"first", (root / f"{read.value}.stderr").read_bytes())
                        self.assertEqual(
                            b"second", (root / f"{read.value}-fresh-read.stderr").read_bytes()
                        )

    def test_restart_read_rejects_other_exits_stages_and_recovery(self) -> None:
        moved = MovedRead()
        for status, document in (
            (6, moved),
            (124, moved),
            (10, replace(moved, failure="CANCELLED")),
            (10, replace(moved, detail="UNAVAILABLE")),
            (10, replace(moved, stage="SEMANTIC_READ")),
            (10, replace(moved, recovery=ReadRecovery("save_source"))),
            (10, replace(moved, recovery=ReadRecovery("SAVE_SOURCE"))),
            (10, replace(moved, schema_version=2)),
        ):
            response = json.dumps(asdict(MovedReply(document))).encode()
            self.assertFalse(
                probe.NativeCaseResult(status, response).requests_fresh_read(
                    probe.AnswerContract.CONTRACT_24
                )
            )
        for stage in ("EPOCH_OBSERVATION", "MODEL_CAPTURE"):
            capture = json.dumps(asdict(MovedReply(replace(moved, stage=stage)))).encode()
            self.assertTrue(
                probe.NativeCaseResult(10, capture).requests_fresh_read(
                    probe.AnswerContract.CONTRACT_24
                )
            )

    def test_restart_read_takes_each_spelling_only_under_its_own_contract(self) -> None:
        public = json.dumps(asdict(MovedReply(MovedRead()))).encode()
        host = json.dumps(asdict(MovedReply(HostMovedRead()))).encode()
        for contract, accepted, refused in (
            (probe.AnswerContract.CONTRACT_24, public, host),
            (probe.AnswerContract.BEFORE_24, host, public),
        ):
            with self.subTest(contract=contract):
                self.assertTrue(probe.NativeCaseResult(10, accepted).requests_fresh_read(contract))
                self.assertFalse(probe.NativeCaseResult(10, refused).requests_fresh_read(contract))

    def test_go_and_jvm_callers_must_identify_the_same_serving_process(self) -> None:
        generation = "19785c96-1977-4cb6-8388-592dc0c36bf5"
        jvm = trace(
            ControlStage("PROCESS_START", "CREATED", 11),
            ControlStage("COORDINATED_INVOCATION", "COMPLETED", 7, generation),
        )
        event = FrontendTrace(13, 7, generation)
        frontend = json.dumps(asdict(event)).encode() + b"\n"
        probe.require_warm_coordinator_reuse(jvm, frontend)
        probe.require_warm_coordinator_reuse(frontend, jvm)
        for stale in (
            frontend + frontend,
            frontend + jvm,
            frontend + trace(ControlStage("WORKSPACE_PREPARATION", "COMPLETED", 7)),
            *(
                json.dumps(asdict(changed)).encode()
                for changed in (
                    replace(event, callerProcessId=7),
                    replace(event, callerProcessId=0),
                    replace(event, processId=-1),
                    replace(event, serviceGeneration="invalid"),
                )
            ),
        ):
            with self.assertRaises(ValueError):
                _ = probe.warm_coordinator_call(stale)

    def test_warm_coordinator_reuse_rejects_competing_owner_and_setup(self) -> None:
        generation = "19785c96-1977-4cb6-8388-592dc0c36bf5"
        coordinated = ControlStage("COORDINATED_INVOCATION", "COMPLETED", 7, generation)
        first = trace(ControlStage("PROCESS_START", "CREATED", 11), coordinated)
        second = ControlStage("PROCESS_START", "CREATED", 13)
        probe.require_warm_coordinator_reuse(first, trace(second, coordinated))
        for stale in (
            trace(second),
            trace(second, replace(coordinated, pid=8)),
            trace(second, replace(coordinated, generation="e6eaf2a8-d0c1-4b08-869a-6562cdcd875f")),
            trace(replace(second, pid=11), coordinated),
            trace(second, coordinated, ControlStage("PAYLOAD_VERIFICATION", "COMPLETED", 13)),
            trace(second, coordinated, ControlStage("QUERY_CHILD_LAUNCH", "CREATED", 13)),
            trace(second, coordinated, ControlStage("WORKSPACE_PREPARATION", "COMPLETED", 13)),
        ):
            with self.assertRaises(ValueError):
                probe.require_warm_coordinator_reuse(first, stale)

    def test_compiler_cases_reanalyse_the_existing_source_without_replacing_host(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            forwarding = root / (
                "forwarding/src/main/kotlin/fixture/staticcallbacks/forwarding/Forwarding.kt"
            )
            java = root / "invocation/src/main/java/fixture/reference/usage/ReadJavaReferences.java"
            for path in (forwarding, java):
                path.parent.mkdir(parents=True)
            source = (
                "import fixture.reference.target.ReferenceOuter.Nested;\n"
                "class ReadJavaReferences { Nested reference() { return new Nested(); } }\n"
            )
            _ = java.write_text(source)
            names = ("forwardOnce", "mutualSecond", "aliasWrapper", "mutableAliasWrapper")
            live = Live(root=str(root))
            original_rows = tuple(
                Row(name, Location(str(forwarding.relative_to(root))), (Edge(),)) for name in names
            )
            edited_rows = (
                *original_rows,
                Row("freshExternalCaller", Location(str(forwarding)), (Edge(),)),
            )
            first = source.index("Nested")
            second = source.index("Nested", first + 6)
            third = source.index("Nested", second + 6)
            references = tuple(
                ReferenceRow(
                    Occurrence(
                        Span(str(java.relative_to(root)), Range(offset, offset + 6)), context
                    )
                )
                for offset, context in zip(
                    (first, second, third), ("IMPORT", "TYPE", "CODE"), strict=True
                )
            )
            host = probe.HostIdentity(
                1, 2, "app", str(root), "compiler-workspace-one", "runtime", "profile", "idea", ()
            )
            for stale in (False, True):
                _ = forwarding.write_text("// original fixture\n")
                runner = probe.Probe(root / "kast", root / "home", root, {})
                replies = iter(
                    (
                        Reply(Semantic(original_rows, live=live)),
                        Reply(Semantic(references, live=live)),
                        RejectedDocument(),
                        Reply(Semantic(original_rows if stale else edited_rows, live=live)),
                    )
                )
                calls: list[str] = []

                def run(
                    case: str,
                    workspace: Path,
                    arguments: tuple[str, ...],
                    *,
                    rejected: bool = False,
                    calls: list[str] = calls,
                    replies: Iterator[Reply | RejectedDocument] = replies,
                ) -> bytes:
                    self.assertEqual(root, workspace)
                    self.assertEqual(case == "unknown-result", rejected)
                    if case == "external-edit":
                        self.assertEqual(
                            "// original fixture\n\nfun freshExternalCaller(block: () -> String): "
                            "String = invokeCallback(block)\n",
                            forwarding.read_text(),
                        )
                    calls.append(case)
                    return json.dumps(asdict(next(replies))).encode()

                with (
                    self.subTest(stale=stale),
                    patch.object(probe.Probe, "run", side_effect=run),
                    patch.object(probe.Probe, "observe_host", return_value=host) as observe,
                ):
                    if stale:
                        with self.assertRaisesRegex(ValueError, "expected edges"):
                            _ = runner.compiler_cases(root, "compiler-workspace-one", "6" * 64)
                        self.assertNotIn(acceptance.Case.REANALYSIS, runner.completed)
                        self.assertEqual(1, observe.call_count)
                    else:
                        self.assertEqual(
                            host, runner.compiler_cases(root, "compiler-workspace-one", "6" * 64)
                        )
                        self.assertEqual(
                            {
                                acceptance.Case.CALLERS,
                                acceptance.Case.JAVA,
                                acceptance.Case.UNKNOWN,
                                acceptance.Case.HOST,
                                acceptance.Case.REANALYSIS,
                            },
                            runner.completed,
                        )
                        self.assertEqual(2, observe.call_count)
                self.assertEqual(
                    ["callers", "java-references", "unknown-result", "external-edit"], calls
                )
                with self.assertRaises(StopIteration):
                    _ = next(replies)

    def test_expected_rejection_requires_an_unsuccessful_installed_child(self) -> None:
        with tempfile.TemporaryDirectory(prefix="rejected probe ") as temporary:
            root = Path(temporary)
            runner = probe.Probe(root / "kast", root / "home", root, {})
            launcher = runner.home / ".local/bin/kast"
            launcher.parent.mkdir(parents=True)
            for status in (0, 7):
                _ = launcher.write_text(f"#!{sys.executable}\nraise SystemExit({status})\n")
                launcher.chmod(0o755)
                with self.subTest(status=status):
                    if status:
                        self.assertEqual(b"", runner.run("unknown-result", root, (), rejected=True))
                    else:
                        with self.assertRaisesRegex(ValueError, "unknown-result"):
                            _ = runner.run("unknown-result", root, (), rejected=True)
            self.assertEqual(set[acceptance.Case](), runner.completed)

    def test_stop_cleanup_rejects_remaining_or_dangling_endpoints_and_sockets(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            workspace, runtime = root / "workspace", root / "runtime"
            host = probe.HostIdentity(
                1,
                2,
                "application",
                str(workspace),
                "compiler",
                str(runtime),
                str(root / "state/home/.config/idea"),
                "idea",
                (),
            )
            lifecycle = root / "l/endpoint.json"
            hosted = root / "h/endpoint.json"
            for path in (lifecycle, hosted):
                path.parent.mkdir()

            def selected_endpoint(owner: Path, kind: str, identity: Path) -> Path:
                self.assertEqual(root, owner)
                self.assertEqual(runtime if kind == "ide-lifecycle" else workspace, identity)
                return lifecycle if kind == "ide-lifecycle" else hosted

            with patch.object(
                probe,
                "endpoint",
                side_effect=selected_endpoint,
            ) as endpoint:
                probe.Probe.stopped_endpoints(host)
                self.assertCountEqual(
                    [(root, "ide-lifecycle", runtime), (root, "ide-hosted", workspace)],
                    [call.args for call in endpoint.call_args_list],
                )
                for path in (
                    lifecycle,
                    hosted,
                    lifecycle.with_name("host.sock"),
                    hosted.with_name("host.sock"),
                ):
                    for dangling in (False, True):
                        with self.subTest(path=path, dangling=dangling):
                            if dangling:
                                path.symlink_to(root / "absent")
                            else:
                                _ = path.write_bytes(b"")
                            try:
                                with self.assertRaisesRegex(ValueError, "endpoint or socket"):
                                    probe.Probe.stopped_endpoints(host)
                            finally:
                                path.unlink()
                probe.Probe.stopped_endpoints(host)

    def test_callers_require_exact_edges_and_the_answering_compiler_lifetime(self) -> None:
        workspace = Path("/owned/workspace")
        forwarding = workspace / (
            "forwarding/src/main/kotlin/fixture/staticcallbacks/forwarding/Forwarding.kt"
        )
        expected = frozenset({"forwardOnce", "mutualSecond", "aliasWrapper", "mutableAliasWrapper"})
        rows = tuple(Row(name, Location(str(forwarding)), (Edge(),)) for name in sorted(expected))
        document = Semantic(rows)
        runner = probe.Probe(Path("/owned/kast"), Path("/owned/home"), workspace, {})
        for changed in (
            document,
            replace(document, live=Live("foreign-host")),
            replace(document, items=rows[:3]),
            replace(document, items=(*rows, rows[0])),
            replace(
                document, items=(replace(rows[0], location=Location("/foreign.kt")), *rows[1:])
            ),
            *(
                replace(document, items=(replace(rows[0], connections=(edge,)), *rows[1:]))
                for edge in (
                    Edge(coverage="approximate"),
                    Edge(provenance="text"),
                    Edge(target=Target("foreign.invokeCallback")),
                )
            ),
        ):
            with (
                self.subTest(changed=changed),
                patch.object(
                    probe.Probe, "run", return_value=json.dumps(asdict(Reply(changed))).encode()
                ) as run,
            ):
                if changed == document:
                    self.assertEqual(
                        tuple(sorted(expected)),
                        runner.callers("callers", workspace, expected, "compiler-workspace-one"),
                    )
                else:
                    with self.assertRaises((ValueError, AssertionError)):
                        _ = runner.callers("callers", workspace, expected, "compiler-workspace-one")
                run.assert_called_once_with("callers", workspace, probe.CALLERS_QUERY)
        self.assertEqual(set[acceptance.Case](), runner.completed)

    def test_host_observation_binds_installed_runtime_generation_and_answering_lifetime(
        self,
    ) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary).resolve()
            workspace = root / "workspace"
            gradle = root / "gradle"
            runner = probe.Probe(
                root / "kast", root / "home", root, {"GRADLE_USER_HOME": str(gradle)}
            )
            directory = (
                root
                / "kast-workspaces/containers"
                / hashlib.sha256(os.fsencode(workspace)).hexdigest()
            )
            directory.mkdir(parents=True)
            _ = (directory / "container.json").write_text(
                json.dumps(
                    asdict(
                        WorkspaceRecord(
                            directory.name, str(workspace), str(directory / "state/home/.gradle")
                        )
                    )
                )
            )
            selection = runner.root / "installation/share/kast/product-selection.json"
            selection.parent.mkdir(parents=True)
            digest = "6" * 64
            runtime = root / "kast-workspaces/runtimes" / digest
            reference = RuntimeReference(str(runtime), digest)
            home = runtime / "host"
            identity = probe.HostIdentity(
                123,
                456,
                "application-one",
                str(workspace),
                "compiler-workspace-one",
                str(home),
                str(directory / "state/home/.config/idea"),
                str(home / "bin/idea"),
                (str(home / "jbr/lib/server/libjvm.so"), "/usr/lib/x86_64-linux-gnu/libc.so.6"),
            )
            for generation in (
                Generation(digest, digest),
                Generation(digest, digest, 2, "00000000-0000-4000-8000-000000000001"),
            ):
                _ = (directory / "generation.json").write_text(json.dumps(asdict(generation)))
                profile = (
                    directory
                    if generation.generation is None
                    else (directory / "generations" / generation.generation)
                )
                for observed, installed, error in (
                    (identity, reference, None),
                    (replace(identity, workspaceLifetime="foreign-host"), reference, "lifetime"),
                    (
                        replace(
                            identity,
                            libraries=(
                                *identity.libraries,
                                str(gradle / "native/abc/linux-amd64/libnative-platform.so"),
                            ),
                        ),
                        reference,
                        None,
                    ),
                    (
                        replace(identity, libraries=("/usr/lib/libforeign.so",)),
                        reference,
                        "shared library",
                    ),
                    (
                        replace(identity, libraries=(str(gradle / "caches/libforeign.so"),)),
                        reference,
                        "shared library",
                    ),
                    (identity, replace(reference, runtimeArchiveSha256="f" * 64), "runtime"),
                    (identity, replace(reference, runtimeRoot="/foreign/runtime"), "runtime"),
                ):
                    _ = selection.write_text(json.dumps(asdict(installed)))
                    with (
                        self.subTest(generation=generation, error=error),
                        patch.object(
                            probe, "host_platform", return_value=probe.HostPlatform.LINUX_X86_64
                        ),
                        patch.object(probe, "live_host", return_value=observed) as live,
                    ):
                        if error is None:
                            self.assertEqual(
                                observed,
                                runner.observe_host(
                                    "host", workspace, "compiler-workspace-one", digest
                                ),
                            )
                            live.assert_called_once_with(
                                profile,
                                workspace,
                                probe.HostPlatform.LINUX_X86_64,
                                root,
                                "host",
                                runtime_home=home,
                                gradle_native=gradle / "native",
                            )
                        else:
                            with self.assertRaisesRegex(ValueError, error):
                                _ = runner.observe_host(
                                    "host", workspace, "compiler-workspace-one", digest
                                )
                            if error == "runtime":
                                live.assert_not_called()
            self.assertEqual(set[acceptance.Case](), runner.completed)

    def test_local_fixture_keeps_real_native_binding_but_has_no_other_target_payload(self) -> None:
        native = record().targets[1]
        receipt = ComponentReceiptFixture(
            native.bundle.sha256,
            ComponentBindings(native.runtime.sha256, native.qualification.controlSha256),
        )
        # Existing generic fixtures have noncanonical asset names; local setup must
        # produce the production record's canonical names, not weaken its decoder.
        native = replace(
            native,
            bundle=replace(native.bundle, name="kast-composed-setup-v0.0.123-macos-aarch64.tar.gz"),
            runtime=replace(native.runtime, name="kast-runtime-v0.0.123-macos-aarch64.zip"),
            qualification=replace(
                native.qualification,
                receipt=replace(
                    native.qualification.receipt, name="qualification-macos-aarch64.json"
                ),
            ),
        )
        fixture = local.fixture_record("0.0.123", "a" * 40, "b" * 40, native, asdict(receipt))
        self.assertEqual(native, fixture.targets[1])
        self.assertEqual(
            fixture, product.decode_product_record(json.dumps(asdict(fixture)).encode())
        )
        self.assertEqual("0" * 64, fixture.targets[0].runtime.sha256)
        with self.assertRaisesRegex(ValueError, "component qualification"):
            _ = local.fixture_record(
                "0.0.123",
                "a" * 40,
                "b" * 40,
                native,
                asdict(replace(receipt, qualificationStage="SCRIPTED")),
            )
        wrong = asdict(
            replace(receipt, containers=replace(receipt.containers, runtimeSha256="f" * 64))
        )
        with self.assertRaisesRegex(ValueError, "component qualification"):
            _ = local.fixture_record("0.0.123", "a" * 40, "b" * 40, native, wrong)

    def test_three_cold_queries_and_warm_control_use_the_public_shipped_command(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            workspace = root / "workspace"
            document = Semantic(
                (Row("invokeCallback", Location(str(workspace / probe.INVOCATION_FILE))),)
            )
            runner = probe.Probe(
                root / "kast/installation-owner",
                root / "home",
                root / "evidence",
                {},
            )
            runner.evidence.mkdir()
            coordinated = ControlStage(
                "COORDINATED_INVOCATION", "COMPLETED", 7, "19785c96-1977-4cb6-8388-592dc0c36bf5"
            )
            encode_trace = trace
            raw = json.dumps(asdict(Reply(document))).encode()

            def resulting_call(
                case: str,
                selected: Path,
                arguments: tuple[str, ...],
                *,
                trace: bool,
                disposable_caller: bool,
            ) -> bytes:
                self.assertTrue(trace)
                self.assertEqual(disposable_caller, case != "repeated")
                self.assertEqual(selected, workspace)
                self.assertEqual(arguments[0], "query")
                identity = 24 if case == "repeated" else 20 + int(case[-1])
                _ = (runner.evidence / f"{case}.stderr").write_bytes(
                    encode_trace(ControlStage("PROCESS_START", "CREATED", identity), coordinated)
                )
                return raw

            with patch.object(probe.Probe, "run", side_effect=resulting_call) as run:
                self.assertEqual("compiler-workspace-one", runner.parallel_first_queries(workspace))
                self.assertCountEqual(
                    ["parallel-first-0", "parallel-first-1", "parallel-first-2", "repeated"],
                    [call.args[0] for call in run.call_args_list],
                )
                for call in run.call_args_list:
                    self.assertEqual(
                        (
                            workspace,
                            ("query", "--name", "invokeCallback", "--kind", "function", "--json"),
                        ),
                        call.args[1:],
                    )
            self.assertEqual(set[acceptance.Case](), runner.completed)

    def test_parallel_first_query_case_rejects_warm_state_before_any_query(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            (root / "kast-workspaces/containers").mkdir(parents=True)
            runner = probe.Probe(root / "kast", root, root, {})
            with patch.object(probe.Probe, "query") as query:
                with self.assertRaisesRegex(ValueError, "cold"):
                    _ = runner.parallel_first_queries(root / "workspace")
                query.assert_not_called()
            self.assertEqual(set[acceptance.Case](), runner.completed)

    def test_parallel_first_query_case_rejects_mismatched_host_or_failed_caller(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            runner = probe.Probe(root / "kast", root, root, {})
            workspace = root / "workspace"

            def observed(
                case: str,
                selected: Path,
                *,
                contract: probe.AnswerContract,
                trace: bool,
                disposable_caller: bool = False,
            ) -> str:
                self.assertEqual(probe.AnswerContract.CONTRACT_24, contract)
                self.assertTrue(trace)
                self.assertEqual(disposable_caller, case != "repeated")
                self.assertEqual(workspace, selected)
                return "different-host" if case == "parallel-first-2" else "one-host"

            with patch.object(probe.Probe, "query", side_effect=observed):
                with self.assertRaisesRegex(ValueError, "compiler lifetime"):
                    _ = runner.parallel_first_queries(workspace)
            with patch.object(probe.Probe, "query", side_effect=ValueError("caller rejected")):
                with self.assertRaisesRegex(ValueError, "caller rejected"):
                    _ = runner.parallel_first_queries(workspace)
            self.assertEqual(set[acceptance.Case](), runner.completed)

    def test_public_dispatch_and_exact_semantic_root_are_required(self) -> None:
        workspace = Path("/owned/first")
        absolute = Semantic(
            (Row("invokeCallback", Location(str(workspace / probe.INVOCATION_FILE))),),
            live=Live(root=str(workspace)),
        )
        document = replace(
            absolute, items=(Row("invokeCallback", Location(str(probe.INVOCATION_FILE))),)
        )
        # The baseline prints the same file as an absolute path, in its pre-24 spelling.
        self.assertEqual(
            "compiler-workspace-one",
            probe.complete(
                json.dumps(
                    asdict(Reply(replace(absolute, status="complete"), type="complete"))
                ).encode(),
                "invokeCallback",
                workspace / probe.INVOCATION_FILE,
                probe.AnswerContract.BEFORE_24,
            ),
        )
        raw = json.dumps(asdict(Reply(document))).encode()
        runner = probe.Probe(
            Path("/owned/home/.local/share/kast"),
            Path("/owned/home"),
            Path("/owned/evidence"),
            {},
        )
        with patch.object(probe.Probe, "run", return_value=raw) as run:
            self.assertEqual(
                "compiler-workspace-one",
                runner.query("public", workspace, contract=probe.AnswerContract.CONTRACT_24),
            )
            run.assert_called_once_with(
                "public",
                workspace,
                ("query", "--name", "invokeCallback", "--kind", "function", "--json"),
                trace=False,
                disposable_caller=False,
            )
        self.assertEqual(
            "compiler-workspace-one",
            probe.semantic(
                product.document(json.dumps(asdict(document)).encode()),
                "invokeCallback",
                workspace / probe.INVOCATION_FILE,
                probe.AnswerContract.CONTRACT_24,
            ),
        )
        for changed in (
            replace(document, coverage=Coverage(False)),
            replace(document, status="PARTIAL"),
            replace(document, original_evidence_summary=Summary(1, 0)),
            replace(document, items=()),
            replace(document, items=(Row("invokeCallback", Location("/foreign/Invocation.kt")),)),
            replace(document, live=Live("")),
            replace(document, live=Live(root="/foreign")),
        ):
            with self.subTest(changed=changed), self.assertRaises(ValueError):
                _ = probe.complete(
                    json.dumps(asdict(Reply(changed))).encode(),
                    "invokeCallback",
                    workspace / probe.INVOCATION_FILE,
                    probe.AnswerContract.CONTRACT_24,
                )

    def test_each_answer_is_read_in_the_spelling_of_its_contract(self) -> None:
        """The pinned baseline prints pre-24 values; the candidate prints contract 24 values only."""
        workspace = Path("/owned/first")
        current = Semantic(
            (Row("invokeCallback", Location(str(probe.INVOCATION_FILE))),),
            live=Live(root=str(workspace)),
        )
        before = json.dumps(
            asdict(Reply(replace(current, status="complete"), type="complete"))
        ).encode()
        contract_24 = json.dumps(asdict(Reply(current))).encode()
        expected = workspace / probe.INVOCATION_FILE
        self.assertEqual("COMPLETE", probe.AnswerContract.CONTRACT_24.complete_reply())
        self.assertEqual(
            "compiler-workspace-one",
            probe.complete(before, "invokeCallback", expected, probe.AnswerContract.BEFORE_24),
        )
        self.assertEqual(
            "compiler-workspace-one",
            probe.complete(
                contract_24, "invokeCallback", expected, probe.AnswerContract.CONTRACT_24
            ),
        )
        for raw, contract in (
            (before, probe.AnswerContract.CONTRACT_24),
            (contract_24, probe.AnswerContract.BEFORE_24),
        ):
            with self.subTest(contract=contract), self.assertRaises(ValueError):
                _ = probe.complete(raw, "invokeCallback", expected, contract)

    def test_the_upgrade_reads_the_baseline_before_24_and_the_candidate_in_contract_24(
        self,
    ) -> None:
        with tempfile.TemporaryDirectory(prefix="upgrade contract ") as temporary:
            root = Path(temporary)
            runner = probe.Probe(root / "kast", root / "home", root, {})
            contracts: list[tuple[str, probe.AnswerContract]] = []

            def query(
                case: str,
                workspace: Path,
                name: str = "invokeCallback",
                *,
                contract: probe.AnswerContract,
            ) -> str:
                contracts.append((case, contract))
                return case + "-workspace"

            def observe(
                case: str, workspace: Path, lifetime: str, runtime_digest: str
            ) -> probe.HostIdentity:
                return probe.HostIdentity(
                    1, 2, case, str(workspace), lifetime, "runtime", "profile", "idea", ()
                )

            prior = cast(
                product.ProductTarget, SimpleNamespace(runtime=SimpleNamespace(sha256="b" * 64))
            )
            facts = cast(
                product.ProductTarget, SimpleNamespace(runtime=SimpleNamespace(sha256="c" * 64))
            )
            subject = probe.Subject(
                root / "candidate",
                cast(product.ProductRecord, None),
                facts,
                root / "baseline",
                cast(product.ProductRecord, None),
                prior,
                root / "kast",
                root / "home",
                root,
                (root / "first", root / "second"),
                (),
            )
            with (
                patch.object(probe.Probe, "install"),
                patch.object(probe.Subject, "install"),
                patch.object(probe.Probe, "query", side_effect=query),
                patch.object(probe.Probe, "observe_host", side_effect=observe),
                # The build-record check follows both reads; the record is absent here.
                self.assertRaises(FileNotFoundError),
            ):
                probe.upgrade_part(runner, subject)
            self.assertEqual(
                [
                    ("baseline", probe.AnswerContract.BEFORE_24),
                    ("upgrade", probe.AnswerContract.CONTRACT_24),
                ],
                contracts,
            )

    def test_independent_required_case_inventory_and_bindings(self) -> None:
        self.assertEqual(
            [
                "FRESH_INSTALL",
                "PASSIVE_DISCOVERY",
                "CLI_SEMANTICS",
                "STOP_RESTART",
                "SAME_ROOT_PARALLEL_FIRST_QUERIES",
                "TWO_ROOTS",
                "EDIT_QUERY",
                "DIFFERENT_BUILD_UPGRADE_QUERY",
                "UNINSTALL",
                "DELETION_SENTINELS",
                "EXACT_CALLER_PROVENANCE",
                "JAVA_REFERENCE_CONTEXTS_OFFSETS",
                "UNKNOWN_RESULT_REJECTION",
                "INSTALLED_HOST_RUNTIME_IDENTITY",
                "STOP_ENDPOINT_SOCKET_CLEANUP",
                "CALLER_REANALYSIS_AFTER_EDIT",
            ],
            [case.value for case in acceptance.Case],
        )
        selected = record()
        receipt = acceptance.Receipt(
            "c" * 64,
            "a" * 40,
            "linux-x86_64",
            "8" * 64,
            selected.producer,
            "d" * 64,
            selected.sourceRevision,
            "1" * 64,
            "2" * 64,
            "3" * 64,
            tuple(acceptance.Case),
        )
        self.assertEqual(
            receipt,
            acceptance.decode(acceptance.encode(receipt), selected, "c" * 64, "linux-x86_64"),
        )
        self.assertEqual(4, receipt.schemaVersion)
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary)
            (directory / "payload").mkdir()
            _ = (directory / "build-record.json").write_bytes(b"original record bytes\n")
            digest = product.file_digest(directory / "build-record.json")
            component = ComponentReceiptFixture("5" * 64, ComponentBindings("6" * 64, "8" * 64))
            for target in selected.targets:
                _ = (directory / "payload" / acceptance.filename(target.target)).write_bytes(
                    acceptance.encode(
                        replace(receipt, target=target.target, buildRecordSha256=digest)
                    )
                )
                _ = (directory / "payload" / target.qualification.receipt.name).write_text(
                    json.dumps(asdict(component))
                )
            self.assertEqual(2, len(acceptance.assets(directory, selected)))
        for changed in (
            replace(receipt, schemaVersion=2),
            replace(receipt, completedCases=receipt.completedCases[:12]),
            replace(receipt, qualificationStage="COMPONENT_NATIVE"),
            replace(receipt, qualification="NOT_RUN"),
            replace(receipt, completedCases=()),
            replace(receipt, baselineRecordSha256="c" * 64),
            replace(
                receipt,
                baselineBundleSha256="5" * 64,
                baselineRuntimeSha256="6" * 64,
                baselineControlSha256="8" * 64,
            ),
            replace(receipt, sourceRevision="e" * 40),
            replace(receipt, producer=replace(receipt.producer, runAttempt=3)),
        ):
            with self.subTest(changed=changed), self.assertRaises(ValueError):
                _ = acceptance.decode(
                    acceptance.encode(changed), selected, "c" * 64, "linux-x86_64"
                )

    def test_a_published_receipt_is_admitted_with_the_cases_of_its_own_version(self) -> None:
        # Version 3 proved MCP_SEMANTICS after CLI_SEMANTICS. The pinned acceptance baseline and
        # every developer release built before the MCP removal carry such a receipt.
        selected = record()
        current = acceptance.Receipt(
            "c" * 64,
            "a" * 40,
            "linux-x86_64",
            "8" * 64,
            selected.producer,
            "d" * 64,
            selected.sourceRevision,
            "1" * 64,
            "2" * 64,
            "3" * 64,
            tuple(acceptance.Case),
        )
        published_cases = [
            "FRESH_INSTALL",
            "PASSIVE_DISCOVERY",
            "CLI_SEMANTICS",
            "MCP_SEMANTICS",
            "STOP_RESTART",
            "SAME_ROOT_PARALLEL_FIRST_QUERIES",
            "TWO_ROOTS",
            "EDIT_QUERY",
            "DIFFERENT_BUILD_UPGRADE_QUERY",
            "UNINSTALL",
            "DELETION_SENTINELS",
            "EXACT_CALLER_PROVENANCE",
            "JAVA_REFERENCE_CONTEXTS_OFFSETS",
            "UNKNOWN_RESULT_REJECTION",
            "INSTALLED_HOST_RUNTIME_IDENTITY",
            "STOP_ENDPOINT_SOCKET_CLEANUP",
            "CALLER_REANALYSIS_AFTER_EDIT",
        ]
        published = {**asdict(current), "schemaVersion": 3, "completedCases": published_cases}

        def raw(document: Mapping[str, object]) -> bytes:
            return (json.dumps(document, separators=(",", ":")) + "\n").encode()

        decoded = acceptance.decode(raw(published), selected, "c" * 64, "linux-x86_64")
        self.assertEqual(
            (3, "d" * 64, selected.sourceRevision),
            (decoded.schemaVersion, decoded.baselineRecordSha256, decoded.baselineSourceRevision),
        )
        self.assertEqual(published_cases, [case.value for case in decoded.completedCases])
        self.assertEqual(4, current.schemaVersion)
        current_cases = [case.value for case in acceptance.Case]
        for changed in (
            # A current receipt never proves the retired case, and a published one always did.
            {**published, "schemaVersion": 4},
            {**published, "completedCases": current_cases},
            {
                **published,
                "completedCases": [*published_cases[:3], *published_cases[4:], "MCP_SEMANTICS"],
            },
            {**published, "schemaVersion": 5, "completedCases": current_cases},
        ):
            with self.subTest(changed=changed), self.assertRaises(ValueError):
                _ = acceptance.decode(raw(changed), selected, "c" * 64, "linux-x86_64")

    def test_parts_prove_each_case_once_and_join_only_on_one_product_and_baseline(self) -> None:
        # The independent inventory: the upgrade run proves only the upgrade case.
        self.assertEqual({"upgrade", "fresh"}, {part.value for part in acceptance.Part})
        self.assertEqual(set(acceptance.Part), set(acceptance.PART_CASES))
        self.assertEqual(set(acceptance.Part), set(probe.PARTS))
        self.assertEqual((acceptance.Case.UPGRADE,), acceptance.PART_CASES[acceptance.Part.UPGRADE])
        self.assertEqual(15, len(acceptance.PART_CASES[acceptance.Part.FRESH]))
        selected = record()

        def part(selection: acceptance.Part) -> acceptance.PartReceipt:
            return acceptance.PartReceipt(
                selection,
                "c" * 64,
                "a" * 40,
                "linux-x86_64",
                "8" * 64,
                selected.producer,
                "d" * 64,
                selected.sourceRevision,
                "1" * 64,
                "2" * 64,
                "3" * 64,
                acceptance.PART_CASES[selection],
            )

        upgrade, fresh = part(acceptance.Part.UPGRADE), part(acceptance.Part.FRESH)
        for item in (upgrade, fresh):
            self.assertEqual(
                item,
                acceptance.decode_part(
                    acceptance.encode(item), selected, "c" * 64, "linux-x86_64", item.part
                ),
            )
            # A part is never a complete receipt.
            with self.assertRaises(ValueError):
                _ = acceptance.decode(acceptance.encode(item), selected, "c" * 64, "linux-x86_64")
        joined = acceptance.join((fresh, upgrade))
        self.assertEqual(
            joined,
            acceptance.decode(acceptance.encode(joined), selected, "c" * 64, "linux-x86_64"),
        )
        self.assertEqual(
            {
                "part": "upgrade",
                "completedCases": ["DIFFERENT_BUILD_UPGRADE_QUERY"],
                "schemaVersion": 1,
                "qualificationStage": "INSTALLED_PRODUCT_NATIVE_PART",
                "qualification": "PARTIAL",
            },
            {
                key: value
                for key, value in json.loads(acceptance.encode(upgrade)).items()
                if key
                in (
                    "part",
                    "completedCases",
                    "schemaVersion",
                    "qualificationStage",
                    "qualification",
                )
            },
        )
        for rejected in (
            (),
            (upgrade,),
            (upgrade, upgrade),
            (upgrade, fresh, fresh),
            (upgrade, replace(fresh, baselineRecordSha256="4" * 64)),
            (upgrade, replace(fresh, buildRecordSha256="4" * 64)),
            (upgrade, replace(fresh, target="macos-aarch64")),
            (upgrade, replace(fresh, producer=replace(fresh.producer, runAttempt=3))),
            (upgrade, replace(fresh, completedCases=fresh.completedCases[:-1])),
            (upgrade, replace(fresh, completedCases=tuple(acceptance.Case))),
        ):
            with self.subTest(rejected=rejected), self.assertRaises(ValueError):
                _ = acceptance.join(rejected)
        for changed in (
            replace(fresh, part=acceptance.Part.UPGRADE),
            replace(fresh, schemaVersion=3),
            replace(fresh, qualification="COMPLETE"),
            replace(fresh, qualificationStage="INSTALLED_PRODUCT_NATIVE"),
            replace(fresh, completedCases=tuple(acceptance.Case)),
        ):
            with self.subTest(changed=changed), self.assertRaises(ValueError):
                _ = acceptance.decode_part(
                    acceptance.encode(changed),
                    selected,
                    "c" * 64,
                    "linux-x86_64",
                    acceptance.Part.FRESH,
                )

    def test_missing_baseline_and_same_build_repair_are_not_upgrade_evidence(self) -> None:
        selected = record()
        with tempfile.TemporaryDirectory() as temporary:
            with self.assertRaisesRegex(ValueError, "qualified baseline"):
                _ = probe.require_baseline(Path(temporary), selected)
        with patch.object(probe.candidate, "read_baseline", return_value=selected) as read:
            with self.assertRaisesRegex(ValueError, "repair is not upgrade"):
                _ = probe.require_baseline(Path("unused"), selected)
            read.assert_called_once_with(Path("unused"))
        changed = replace(
            selected,
            targets=tuple(
                replace(target, runtime=replace(target.runtime, sha256="9" * 64))
                for target in selected.targets
            ),
        )
        with patch.object(probe.candidate, "read_baseline", return_value=changed):
            self.assertEqual(changed, probe.require_baseline(Path("unused"), selected))

    def test_local_asset_source_never_substitutes_or_queries_network(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            selected = record()
            (root / "payload").mkdir()
            _ = (root / "build-record.json").write_bytes(b"original record bytes\n")
            source = probe.LocalSource(root, selected)
            base = product.RELEASE_URL + "/developer-v0.0.123/"
            self.assertEqual(
                b"original record bytes\n", source.read(base + "build-record.json", 100)
            )
            self.assertEqual(
                product.TransferFailure.LIMIT_EXCEEDED, source.read(base + "build-record.json", 1)
            )
            self.assertEqual(product.TransferFailure.NOT_FOUND, source.read(base + "latest", 100))
            self.assertEqual(
                product.TransferFailure.NOT_FOUND,
                source.download(base + "missing", root / "output", 100),
            )
            self.assertFalse((root / "output").exists())


class HostLogRetentionTest(unittest.TestCase):
    def setUp(self) -> None:
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.home = Path(temporary.name) / "home"
        self.evidence = Path(temporary.name) / "evidence"
        self.evidence.mkdir()

    def write(self, relative: str, content: bytes) -> None:
        path = self.home / relative
        path.parent.mkdir(parents=True, exist_ok=True)
        _ = path.write_bytes(content)

    def test_host_logs_are_retained_by_path_and_caches_are_skipped(self) -> None:
        self.write("lane/state/log/idea.log", b"host started\n")
        self.write("lane/state/launcher.log", b"launch\n")
        self.write("lane/state/system/log/idea.log", b"cache copy\n")
        self.write("lane/state/log/idea.1.log", b"rotated\n")
        retained = probe.retain_host_logs(self.home, self.evidence)
        self.assertEqual(
            {
                "00-lane-state-launcher.log": b"launch\n",
                "01-lane-state-log-idea.log": b"host started\n",
            },
            {path.name: path.read_bytes() for path in retained.iterdir()},
        )

    def test_a_long_log_keeps_only_its_bounded_tail(self) -> None:
        limit = probe.MAXIMUM_RETAINED_HOST_LOG_BYTES
        self.write("log/idea.log", b"h" * 10 + b"t" * limit)
        (retained,) = probe.retain_host_logs(self.home, self.evidence).iterdir()
        self.assertEqual(b"t" * limit, retained.read_bytes())

    def test_the_number_of_retained_logs_is_bounded(self) -> None:
        for index in range(probe.MAXIMUM_RETAINED_HOST_LOGS + 3):
            self.write(f"lane-{index:02d}/log/idea.log", b"x\n")
        retained = probe.retain_host_logs(self.home, self.evidence)
        self.assertEqual(probe.MAXIMUM_RETAINED_HOST_LOGS, len(list(retained.iterdir())))

    def test_the_first_retention_is_kept_after_uninstall_removes_the_logs(self) -> None:
        self.write("log/idea.log", b"before uninstall\n")
        first = probe.retain_host_logs(self.home, self.evidence)
        (self.home / "log/idea.log").unlink()
        second = probe.retain_host_logs(self.home, self.evidence)
        self.assertEqual(first, second)
        self.assertEqual([b"before uninstall\n"], [path.read_bytes() for path in second.iterdir()])


class StderrTimelineTest(unittest.TestCase):
    """A real child, so arrival times bind to the actual pipes; only the clock is scripted."""

    SCRIPT = "printf 'out'; printf 'one\\n' >&2; printf 'two\\n' >&2; printf 'tail' >&2"

    def setUp(self) -> None:
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name).resolve()

    @staticmethod
    def clock(*ticks: int) -> Callable[[], int]:
        values = iter(ticks)
        return lambda: next(values)

    def test_each_stderr_line_keeps_its_arrival_offset_and_the_output_is_exact(self) -> None:
        captured = probe.run_captured(
            ["/bin/sh", "-c", self.SCRIPT],
            self.root,
            {},
            None,
            60,
            self.clock(3_000_000, 7_500_000, 9_000_000),
            1_000_000,
        )
        self.assertEqual(
            probe.CapturedRun(0, b"out", b"one\ntwo\ntail", (2, 6, 8), False), captured
        )

    def test_stdin_reaches_the_child(self) -> None:
        captured = probe.run_captured(["/bin/cat"], self.root, {}, b"request", 60, self.clock(), 0)
        self.assertEqual((0, b"request", b""), (captured.code, captured.stdout, captured.stderr))

    def test_offsets_are_bounded_and_the_bound_is_reported(self) -> None:
        with patch.object(probe, "MAXIMUM_STDERR_LINE_OFFSETS", 2):
            captured = probe.run_captured(
                ["/bin/sh", "-c", self.SCRIPT], self.root, {}, None, 60, self.clock(1, 2, 3), 0
            )
        self.assertEqual(b"one\ntwo\ntail", captured.stderr)
        self.assertEqual(((0, 0), True), (captured.lineOffsetsMs, captured.truncated))

    def test_a_probe_case_writes_its_stderr_timeline_beside_its_stderr(self) -> None:
        runner = probe.Probe(
            self.root,
            self.root,
            self.root,
            {},
            clock=self.clock(0, 4_000_000, 5_000_000, 6_000_000, 9_000_000),
        )
        _ = runner.run("lines", self.root, ("-c", self.SCRIPT), launcher=Path("/bin/sh"))
        self.assertEqual(b"one\ntwo\ntail", (self.root / "lines.stderr").read_bytes())
        self.assertEqual(
            {"schemaVersion": 1, "lineOffsetsMs": [4, 5, 6], "truncated": False},
            json.loads((self.root / "lines.stderr-timeline.json").read_text()),
        )


class StageTimingTest(unittest.TestCase):
    def setUp(self) -> None:
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name).resolve()
        # Scripted monotonic nanoseconds: each stage reads the clock once at start and end.
        ticks = iter((1_000_000, 251_000_000, 300_000_000, 305_500_000))
        self.runner = probe.Probe(self.root, self.root, self.root, {}, clock=lambda: next(ticks))

    def test_a_command_records_its_duration_and_exit_code(self) -> None:
        # A real child, so the timing wraps the actual process boundary. A rejected case
        # still records its stage before the caller decides on the exit status.
        _ = self.runner.run(
            "exit-three", self.root, ("-c", "exit 3"), launcher=Path("/bin/sh"), rejected=True
        )
        self.assertEqual(
            [probe.StageTiming("exit-three", probe.StageKind.COMMAND, 250, 3)], self.runner.timings
        )

    def test_a_stage_that_raises_records_no_exit_code(self) -> None:
        with self.assertRaises(OSError):
            _ = self.runner.run(
                "missing", self.root / "absent", ("-c", "exit 0"), launcher=Path("/bin/sh")
            )
        self.assertEqual(
            [probe.StageTiming("missing", probe.StageKind.COMMAND, 250, None)], self.runner.timings
        )

    def test_timings_are_written_once_with_their_typed_shape(self) -> None:
        stages = [
            probe.StageTiming("install-1", probe.StageKind.INSTALLATION, 61_250, 0),
            probe.StageTiming("baseline", probe.StageKind.COMMAND, 75_000, None),
        ]
        path = probe.write_stage_timings(self.root, stages)
        self.assertEqual(
            {
                "schemaVersion": 1,
                "stages": [
                    {
                        "stage": "install-1",
                        "kind": "INSTALLATION",
                        "elapsedMs": 61250,
                        "exitCode": 0,
                    },
                    {"stage": "baseline", "kind": "COMMAND", "elapsedMs": 75000, "exitCode": None},
                ],
            },
            json.loads(path.read_text()),
        )
        # The first write wins, so a later failure path keeps the complete record.
        _ = probe.write_stage_timings(self.root, [])
        self.assertEqual(2, len(json.loads(path.read_text())["stages"]))

    def test_the_number_of_written_timings_is_bounded(self) -> None:
        stages = [
            probe.StageTiming(f"case-{index}", probe.StageKind.COMMAND, index, 0)
            for index in range(probe.MAXIMUM_STAGE_TIMINGS + 5)
        ]
        written = json.loads(probe.write_stage_timings(self.root, stages).read_text())["stages"]
        self.assertEqual(probe.MAXIMUM_STAGE_TIMINGS, len(written))


class LocalCandidateRunTest(unittest.TestCase):
    """Scripted boundaries only: no product is installed and no Host starts."""

    def setUp(self) -> None:
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name).resolve()
        self.repository = Path(probe.__file__).resolve().parents[3]

    def observation(self) -> acceptance.LocalPartObservation:
        return acceptance.LocalPartObservation(
            acceptance.Part.UPGRADE,
            "c" * 64,
            "a" * 40,
            "macos-aarch64",
            "8" * 64,
            "d" * 64,
            "e" * 40,
            "1" * 64,
            "2" * 64,
            "3" * 64,
            acceptance.PART_CASES[acceptance.Part.UPGRADE],
        )

    def test_a_local_observation_has_its_own_shape_and_no_release_reader_admits_it(self) -> None:
        raw = acceptance.encode(self.observation())
        self.assertEqual(
            {
                "part": "upgrade",
                "buildRecordSha256": "c" * 64,
                "sourceRevision": "a" * 40,
                "target": "macos-aarch64",
                "controlSha256": "8" * 64,
                "baselineRecordSha256": "d" * 64,
                "baselineSourceRevision": "e" * 40,
                "baselineBundleSha256": "1" * 64,
                "baselineRuntimeSha256": "2" * 64,
                "baselineControlSha256": "3" * 64,
                "completedCases": ["DIFFERENT_BUILD_UPGRADE_QUERY"],
                "producer": {"kind": "LOCAL"},
                "gradleUserHome": "CALLER_SHARED",
                "schemaVersion": 1,
                "qualificationStage": "LOCAL_SINGLE_TARGET_OBSERVATION",
                "qualification": "NOT_ESTABLISHED",
            },
            json.loads(raw),
        )
        selected = record()
        with self.assertRaises(ValueError):
            _ = acceptance.decode_part(
                raw, selected, "c" * 64, "macos-aarch64", acceptance.Part.UPGRADE
            )
        with self.assertRaises(ValueError):
            _ = acceptance.decode(raw, selected, "c" * 64, "macos-aarch64")

    def test_a_rejected_local_candidate_is_never_exercised(self) -> None:
        with (
            patch.object(probe, "require_native_target"),
            patch.object(
                probe.candidate,
                "read_local",
                return_value=probe.candidate.candidate.Failure.INVALID_RECORD,
            ) as read,
            patch.object(probe, "exercise", side_effect=AssertionError("exercised")),
            self.assertRaisesRegex(ValueError, "local single-target candidate rejected: INVALID"),
        ):
            _ = probe.execute_local(
                self.root / "candidate",
                self.root / "baseline",
                self.root / "evidence",
                "macos-aarch64",
                acceptance.Part.FRESH,
                self.root,
            )
        read.assert_called_once_with(self.root / "candidate", "macos-aarch64")

    def environment_seen_by_installer(self, run: probe.CandidateRun) -> tuple[str, Path]:
        """Stop the part at its first effect and report the HOME and Gradle home it was given."""
        work, evidence = self.root / "work", self.root / "evidence"
        work.mkdir()
        evidence.mkdir()
        seen: list[tuple[str, Path]] = []

        def stop(directory: Path, selected: object, destination: Path) -> Path:
            seen.append((os.environ["GRADLE_USER_HOME"], work))
            raise ValueError("installer not provided")

        before = dict(os.environ)
        with (
            patch.object(probe, "control_executable", side_effect=stop),
            self.assertRaisesRegex(ValueError, "installer not provided"),
        ):
            _ = probe.exercise_in(
                work,
                self.repository,
                self.root / "candidate",
                record(),
                self.root / "baseline",
                record(),
                evidence,
                "linux-x86_64",
                acceptance.Part.FRESH,
                run,
            )
        self.assertEqual(before, dict(os.environ))
        self.assertEqual(1, len(seen))
        return seen[0]

    def test_a_local_run_gives_the_host_the_caller_gradle_home_and_seeds_no_sentinel_in_it(
        self,
    ) -> None:
        shared = self.root / "caller-gradle"
        shared.mkdir()
        gradle, work = self.environment_seen_by_installer(probe.LocalCandidateRun(shared))
        self.assertEqual(str(shared), gradle)
        self.assertEqual([], list(shared.iterdir()))
        self.assertFalse((work / "gradle").exists())
        self.assertEqual(b"foreign sentinel\n", (work / "preserve").read_bytes())

    def test_a_sealed_run_keeps_its_disposable_gradle_home_and_sentinel(self) -> None:
        gradle, work = self.environment_seen_by_installer(probe.SealedCandidateRun())
        self.assertEqual(str(work / "gradle"), gradle)
        self.assertEqual(b"foreign sentinel\n", (work / "gradle/preserve").read_bytes())

    def fail_part(self, run: probe.CandidateRun, remaining: tuple[str, ...]) -> tuple[Path, str]:
        work = self.root / "kast-installed-native-test"

        def failing_part(*arguments: object) -> probe.Exercised:
            sealed = work / "home/.local/share/kast-workspaces/runtimes/sealed"
            sealed.mkdir(parents=True)
            _ = (sealed / "runtime").write_bytes(b"sealed\n")
            sealed.chmod(0o555)
            raise ValueError("part failed")

        def mkdtemp(prefix: str) -> str:
            work.mkdir()
            return str(work)

        with (
            patch.object(probe.tempfile, "mkdtemp", side_effect=mkdtemp),
            patch.object(probe, "retiring_semantic_jobs", return_value=contextlib.nullcontext()),
            patch.object(probe, "exercise_in", side_effect=failing_part),
            patch.object(probe, "processes_under", return_value=remaining) as observed,
            self.assertRaisesRegex(ValueError, "part failed") as raised,
        ):
            _ = probe.exercise(
                self.root / "candidate",
                record(),
                self.root / "baseline",
                record(),
                self.root / "evidence",
                "linux-x86_64",
                acceptance.Part.UPGRADE,
                run,
            )
        if isinstance(run, probe.LocalCandidateRun):
            observed.assert_called_once_with(work)
        else:
            observed.assert_not_called()
        self.addCleanup(self.writable, work)
        return work, "\n".join(getattr(raised.exception, "__notes__", []))

    @staticmethod
    def writable(work: Path) -> None:
        for directory, _, _ in os.walk(work):
            Path(directory).chmod(0o700)

    def test_a_failed_local_part_removes_its_sealed_root_when_no_process_runs_from_it(
        self,
    ) -> None:
        work, notes = self.fail_part(probe.LocalCandidateRun(self.root), ())
        self.assertFalse(work.exists())
        self.assertEqual("", notes)

    def test_a_failed_local_part_keeps_a_root_that_a_process_still_runs_from(self) -> None:
        work, notes = self.fail_part(probe.LocalCandidateRun(self.root), ("42 java",))
        self.assertTrue((work / "home").is_dir())
        self.assertIn(f"retained {work}: 1 processes still run from it", notes)

    def test_a_failed_sealed_part_keeps_its_root_for_investigation(self) -> None:
        work, notes = self.fail_part(probe.SealedCandidateRun(), ())
        self.assertTrue((work / "home").is_dir())
        self.assertEqual("", notes)


class LinuxCoreLibraryTest(unittest.TestCase):
    def test_the_optional_e2p_library_is_admitted_only_from_system_directories(self) -> None:
        for admitted in (
            "/usr/lib/x86_64-linux-gnu/libe2p.so.2.3",
            "/lib/aarch64-linux-gnu/libe2p.so.2",
        ):
            self.assertTrue(host_probe.linux_core_library(Path(admitted)), admitted)
        for rejected in (
            "/opt/e2fsprogs/lib/libe2p.so.2.3",
            "/usr/lib/x86_64-linux-gnu/libe2p.so.3",
            "/usr/lib/x86_64-linux-gnu/libe2p.so.2x",
            "/usr/lib/x86_64-linux-gnu/libext2fs.so.2.4",
        ):
            self.assertFalse(host_probe.linux_core_library(Path(rejected)), rejected)


class CreatedSourceRootTest(unittest.TestCase):
    """The installed probe admits no complete answer that omits a created source root."""

    def test_only_a_complete_answer_with_every_file_is_admitted(self) -> None:
        def answer(state: str, *files: str) -> bytes:
            uses = [{"file": file, "line": 1} for file in files]
            return json.dumps({"completeness": {"state": state}, "uses": uses}).encode()

        expected = frozenset({probe.CREATED_USE})
        probe.require_uses(answer("COMPLETE", str(probe.CREATED_USE)), expected)
        for wrong in (answer("COMPLETE"), answer("PARTIAL", str(probe.CREATED_USE)), b"[]"):
            with self.assertRaises(ValueError):
                probe.require_uses(wrong, expected)

    def test_only_a_rejection_that_names_the_root_is_admitted(self) -> None:
        def rejection(reason: str, *roots: str) -> bytes:
            named = {"reason": reason, "unimported_source_roots": list(roots)}
            return json.dumps({"document": {"rejection": named}}).encode()

        reason = "DISCOVERY_SOURCE_ROOT_NOT_IMPORTED"
        probe.require_unimported_root(rejection(reason, str(probe.CREATED_ROOT)))
        for wrong in (rejection(reason), rejection("OTHER", str(probe.CREATED_ROOT)), b"{}"):
            with self.assertRaises(ValueError):
                probe.require_unimported_root(wrong)


if __name__ == "__main__":
    _ = unittest.main()
