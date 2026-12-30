"""Admit one captured release composition before effects on an installed Kast."""

from __future__ import annotations

import hashlib
import io
import json
import os
import platform
import re
import shutil
import ssl
import stat
import subprocess
import tarfile
import tempfile
import urllib.error
import urllib.request
import xml.etree.ElementTree as XML
import zipfile
from collections.abc import Callable, Mapping
from dataclasses import dataclass
from enum import StrEnum
from functools import cache
from http.client import HTTPMessage
from pathlib import Path, PurePosixPath
from typing import IO, Literal, Protocol, TypeGuard, override

from composition_platform import LAUNCH_PLATFORM_LINE

MAXIMUM_ENTRIES = 16_384
MAXIMUM_PAYLOAD_BYTES = 1_073_741_824
MAXIMUM_RECORD_BYTES = 65_536
PLATFORM = "macos-aarch64"
REPOSITORY = "amichne/kast"
RELEASE_URL = f"https://github.com/{REPOSITORY}/releases/download"
VERSION = re.compile(r"(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)\Z")
SHA = re.compile(r"[0-9a-f]{40}\Z")
DIGEST = re.compile(r"[0-9a-f]{64}\Z")


class Failure(StrEnum):
    BINARY_UNAVAILABLE = "BINARY_UNAVAILABLE"
    PLATFORM_UNAVAILABLE = "PLATFORM_UNAVAILABLE"
    ARTIFACT_INVALID = "ARTIFACT_INVALID"
    INSTALLER_CONTRACT_UNSUPPORTED = "INSTALLER_CONTRACT_UNSUPPORTED"


class Stage(StrEnum):
    SELECTION = "SELECTION"
    RECORDS = "RECORDS"
    DOWNLOAD = "DOWNLOAD"
    ARCHIVE = "ARCHIVE"
    CONTRACT = "CONTRACT"
    STAGING = "STAGING"


class Admission(StrEnum):
    ADMITTED = "ADMITTED"


@dataclass(frozen=True, slots=True)
class Rejected:
    reason: Failure
    stage: Stage
    requested: str
    transfer: TransferRejected | None = None


@dataclass(frozen=True, slots=True)
class BuildIdentity:
    """The admitted identity of one component build. Its tag always names its version."""

    releaseTag: str
    version: str
    buildRevision: str
    sourceTree: str

    def __post_init__(self) -> None:
        if (
            not VERSION.fullmatch(self.version)
            or not revision(self.buildRevision)
            or not revision(self.sourceTree)
            or self.releaseTag != "v" + self.version
        ):
            raise ValueError("build identity")


class StablePolicy(StrEnum):
    TRACK = "TrackStable"
    PIN = "PinnedBuild"


@dataclass(frozen=True, slots=True)
class StableSelection:
    version: str
    releaseTag: str
    policy: StablePolicy
    type: Literal["Stable"] = "Stable"


@dataclass(frozen=True, slots=True)
class DownloadedFile:
    path: Path
    sha256: str
    bytes: int


class TransferFailure(StrEnum):
    NOT_FOUND = "NOT_FOUND"
    UNAVAILABLE = "UNAVAILABLE"
    LIMIT_EXCEEDED = "LIMIT_EXCEEDED"
    TLS_CERTIFICATE_UNTRUSTED = "TLS_CERTIFICATE_UNTRUSTED"
    TLS_FAILED = "TLS_FAILED"
    CONNECTION_FAILED = "CONNECTION_FAILED"
    TIMEOUT = "TIMEOUT"
    HTTP_STATUS = "HTTP_STATUS"


class TrustRoots(StrEnum):
    """Certificate authorities behind one process's HTTPS context."""

    PLATFORM = "PLATFORM"
    ENVIRONMENT = "ENVIRONMENT"
    KEYCHAIN = "KEYCHAIN"


@dataclass(frozen=True, slots=True)
class TransferRejected:
    """Bounded transfer cause; httpStatus is present only for HTTP_STATUS."""

    cause: TransferFailure
    trust: TrustRoots | None = None
    httpStatus: int | None = None


type TransferRejection = TransferFailure | TransferRejected
TRANSFER_REJECTIONS = (TransferFailure, TransferRejected)


def transfer(rejection: TransferRejection) -> TransferRejected:
    return rejection if isinstance(rejection, TransferRejected) else TransferRejected(rejection)


class ReleaseSource(Protocol):
    def read(self, url: str, limit: int) -> bytes | TransferRejection: ...
    def download(
        self, url: str, destination: Path, limit: int
    ) -> DownloadedFile | TransferRejection: ...


@cache
def process_trust() -> tuple[ssl.SSLContext, TrustRoots]:
    return ssl.create_default_context(), (
        TrustRoots.ENVIRONMENT
        if "SSL_CERT_FILE" in os.environ or "SSL_CERT_DIR" in os.environ
        else TrustRoots.PLATFORM
    )


def run_native_https(
    command: tuple[str, ...], output: IO[bytes]
) -> subprocess.CompletedProcess[bytes]:
    """Apple curl delegates certificate evaluation to SecureTransport, not exported anchors."""
    return subprocess.run(
        command,
        stdin=subprocess.DEVNULL,
        stdout=output,
        stderr=subprocess.PIPE,
        timeout=1800,
        check=False,
        env={
            **{key: value for key, value in os.environ.items() if key != "CURL_CA_BUNDLE"},
            "CURL_SSL_BACKEND": "secure-transport",
        },
    )


def transfer_failure(error: OSError, trust: TrustRoots) -> TransferRejection:
    if isinstance(error, urllib.error.HTTPError):
        if error.code == 404:
            return TransferFailure.NOT_FOUND
        if 100 <= error.code <= 599:
            return TransferRejected(TransferFailure.HTTP_STATUS, trust, error.code)
        return TransferRejected(TransferFailure.UNAVAILABLE, trust)
    wrapped = isinstance(error, urllib.error.URLError)
    cause = error.reason if isinstance(error, urllib.error.URLError) else error
    return TransferRejected(
        TransferFailure.TLS_CERTIFICATE_UNTRUSTED
        if isinstance(cause, ssl.SSLCertVerificationError)
        else TransferFailure.TLS_FAILED
        if isinstance(cause, ssl.SSLError)
        else TransferFailure.TIMEOUT
        if isinstance(cause, TimeoutError)
        else TransferFailure.CONNECTION_FAILED
        if isinstance(cause, ConnectionError) or (wrapped and isinstance(cause, OSError))
        else TransferFailure.UNAVAILABLE,
        trust,
    )


class HttpsRedirects(urllib.request.HTTPRedirectHandler):
    @override
    def redirect_request(
        self,
        req: urllib.request.Request,
        fp: IO[bytes],
        code: int,
        msg: str,
        headers: HTTPMessage,
        newurl: str,
    ) -> urllib.request.Request | None:
        if not newurl.startswith("https://"):
            raise urllib.error.URLError("release redirect does not use HTTPS")
        return super().redirect_request(req, fp, code, msg, headers, newurl)


class HttpReleaseSource:
    def __init__(
        self,
        trust: Callable[[], tuple[ssl.SSLContext, TrustRoots]] = process_trust,
        *,
        system: str | None = None,
        environment: Mapping[str, str] | None = None,
        native: Callable[
            [tuple[str, ...], IO[bytes]], subprocess.CompletedProcess[bytes]
        ] = run_native_https,
    ) -> None:
        self.trust = trust
        environment = os.environ if environment is None else environment
        self.native = native
        self.use_native = (
            (platform.system() if system is None else system) == "Darwin"
            and "SSL_CERT_FILE" not in environment
            and "SSL_CERT_DIR" not in environment
        )

    def open(self, url: str) -> IO[bytes]:
        context, _ = self.trust()
        request = urllib.request.Request(
            url, headers={"Cache-Control": "no-cache", "User-Agent": "kast-install"}
        )
        opener = urllib.request.build_opener(
            HttpsRedirects(), urllib.request.HTTPSHandler(context=context)
        )
        stream: IO[bytes] = opener.open(request, timeout=30)
        return stream

    def read(self, url: str, limit: int) -> bytes | TransferRejection:
        try:
            if self.use_native:
                with tempfile.TemporaryDirectory() as directory:
                    destination = Path(directory) / "response"
                    result = self.native_download(url, destination, limit)
                    return (
                        result
                        if isinstance(result, TRANSFER_REJECTIONS)
                        else destination.read_bytes()
                    )
            with self.open(url) as stream:
                data: bytes = stream.read(limit + 1)
            return data if len(data) <= limit else TransferFailure.LIMIT_EXCEEDED
        except OSError as failure:
            return transfer_failure(failure, self.trust()[1])

    def download(
        self, url: str, destination: Path, limit: int
    ) -> DownloadedFile | TransferRejection:
        if self.use_native:
            return self.native_download(url, destination, limit)
        digest, size = hashlib.sha256(), 0
        try:
            with self.open(url) as stream, destination.open("xb") as output:
                while block := stream.read(min(65_536, limit - size + 1)):
                    size += len(block)
                    if size > limit:
                        return TransferFailure.LIMIT_EXCEEDED
                    digest.update(block)
                    _ = output.write(block)
            return DownloadedFile(destination, digest.hexdigest(), size)
        except OSError as failure:
            return transfer_failure(failure, self.trust()[1])

    def native_download(
        self, url: str, destination: Path, limit: int
    ) -> DownloadedFile | TransferRejection:
        # Disable curlrc, pin Apple's transport and prohibit cleartext redirects.
        # No PEM export can retain SecTrust's deny, policy and hostname constraints.
        command = (
            "/usr/bin/curl",
            "--disable",
            "--silent",
            "--fail",
            "--location",
            "--proto",
            "=https",
            "--proto-redir",
            "=https",
            "--max-redirs",
            "10",
            "--connect-timeout",
            "30",
            "--speed-time",
            "30",
            "--speed-limit",
            "1",
            "--max-time",
            "1800",
            "--max-filesize",
            str(limit),
            "--header",
            "Cache-Control: no-cache",
            "--user-agent",
            "kast-install",
            "--write-out",
            "%{stderr}%{http_code}",
            "--url",
            url,
        )
        try:
            with destination.open("xb") as output:
                result = self.native(command, output)
            if result.returncode != 0:
                return native_transfer_failure(result.returncode, result.stderr)
            size = destination.stat().st_size
            if size > limit:
                return TransferFailure.LIMIT_EXCEEDED
            return DownloadedFile(destination, file_digest(destination), size)
        except subprocess.TimeoutExpired:
            return TransferRejected(TransferFailure.TIMEOUT, TrustRoots.KEYCHAIN)
        except OSError:
            return TransferRejected(TransferFailure.UNAVAILABLE, TrustRoots.KEYCHAIN)


def native_transfer_failure(code: int, status: bytes) -> TransferRejection:
    if len(status) == 3 and status.isdigit() and 400 <= int(status) <= 599:
        return (
            TransferFailure.NOT_FOUND
            if status == b"404"
            else TransferRejected(TransferFailure.HTTP_STATUS, TrustRoots.KEYCHAIN, int(status))
        )
    cause = {
        5: TransferFailure.CONNECTION_FAILED,
        6: TransferFailure.CONNECTION_FAILED,
        7: TransferFailure.CONNECTION_FAILED,
        28: TransferFailure.TIMEOUT,
        35: TransferFailure.TLS_FAILED,
        60: TransferFailure.TLS_CERTIFICATE_UNTRUSTED,
        63: TransferFailure.LIMIT_EXCEEDED,
    }.get(code, TransferFailure.UNAVAILABLE)
    return TransferRejected(cause, TrustRoots.KEYCHAIN)


def mapping(value: object) -> TypeGuard[dict[object, object]]:
    return isinstance(value, dict)


def sequence(value: object) -> TypeGuard[list[object]]:
    return isinstance(value, list)


def unique_object(pairs: list[tuple[str, object]]) -> dict[str, object]:
    document = dict(pairs)
    if len(document) != len(pairs):
        raise ValueError("duplicate JSON field")
    return document


def document(raw: bytes) -> object:
    return json.loads(raw, object_pairs_hook=unique_object)


def revision(value: object) -> TypeGuard[str]:
    return isinstance(value, str) and SHA.fullmatch(value) is not None and value != "0" * 40


def positive(value: object) -> TypeGuard[int]:
    return type(value) is int and value > 0


PRODUCT_TARGETS = ("linux-x86_64", "macos-aarch64")
MACOS_PRODUCT_SCHEMA = 5


@dataclass(frozen=True, slots=True)
class ProductAsset:
    name: str
    sha256: str
    bytes: int


@dataclass(frozen=True, slots=True)
class ProductProducer:
    runId: int
    runAttempt: int
    workflow: str


@dataclass(frozen=True, slots=True)
class LocalProductProducer:
    kind: Literal["LOCAL"] = "LOCAL"


@dataclass(frozen=True, slots=True)
class ProductInputs:
    javaReleaseSha256: str
    dependencyLocksSha256: str
    compositionRecipeSha256: str
    donorSha256: str


@dataclass(frozen=True, slots=True)
class NativeCompositionEvidence:
    baseSha256: str
    nativeRuntimeSha256: str
    nativeBundleSha256: str
    runtimeSha256: str


@dataclass(frozen=True, slots=True)
class NativeQualification:
    receipt: ProductAsset
    producer: ProductProducer | LocalProductProducer
    bundleSha256: str
    runtimeSha256: str
    controlSha256: str
    kind: str = "NATIVE"
    outcome: str = "COMPLETE"
    composition: NativeCompositionEvidence | None = None


@dataclass(frozen=True, slots=True)
class ProductTarget:
    target: str
    inputs: ProductInputs
    bundle: ProductAsset
    runtime: ProductAsset
    qualification: NativeQualification
    runtimeBase: ProductAsset | None = None

    def assets(self) -> tuple[ProductAsset, ...]:
        return (self.bundle, self.runtime, self.qualification.receipt) + (
            (self.runtimeBase,) if self.runtimeBase else ()
        )


@dataclass(frozen=True, slots=True)
class ProductRecord:
    schemaVersion: int
    repository: str
    sourceRevision: str
    sourceTree: str
    version: str
    producer: ProductProducer
    targets: tuple[ProductTarget, ...]

    def assets(self) -> tuple[ProductAsset, ...]:
        return tuple(asset for target in self.targets for asset in target.assets())


@dataclass(frozen=True, slots=True)
class LocalProductRecord:
    schemaVersion: Literal[4]
    repository: str
    sourceRevision: str
    sourceTree: str
    version: str
    producer: LocalProductProducer
    targets: tuple[ProductTarget, ...]

    def assets(self) -> tuple[ProductAsset, ...]:
        return tuple(asset for target in self.targets for asset in target.assets())


def product_asset(value: object, expected_name: str) -> ProductAsset | Failure:
    if not mapping(value) or set(value) != {"name", "sha256", "bytes"}:
        return Failure.ARTIFACT_INVALID
    name, sha, size = value["name"], value["sha256"], value["bytes"]
    if (
        name != expected_name
        or not isinstance(sha, str)
        or not DIGEST.fullmatch(sha)
        or not positive(size)
        or size >= 2 * 1024**3
    ):
        return Failure.ARTIFACT_INVALID
    return ProductAsset(expected_name, sha, size)


def product_producer(value: object, workflow: str) -> ProductProducer | Failure:
    if not mapping(value) or set(value) != {"runId", "runAttempt", "workflow"}:
        return Failure.ARTIFACT_INVALID
    run, attempt = value["runId"], value["runAttempt"]
    if not positive(run) or not positive(attempt) or value["workflow"] != workflow:
        return Failure.ARTIFACT_INVALID
    return ProductProducer(run, attempt, workflow)


def product_target(value: object, version: str) -> ProductTarget | Failure:
    if not mapping(value) or set(value) - {"runtimeBase"} != {
        "target",
        "inputs",
        "bundle",
        "runtime",
        "qualification",
    }:
        return Failure.ARTIFACT_INVALID
    target, inputs, evidence = value["target"], value["inputs"], value["qualification"]
    if not isinstance(target, str) or target not in PRODUCT_TARGETS:
        return Failure.ARTIFACT_INVALID
    if not mapping(inputs) or set(inputs) != {
        "javaReleaseSha256",
        "dependencyLocksSha256",
        "compositionRecipeSha256",
        "donorSha256",
    }:
        return Failure.ARTIFACT_INVALID
    digests: list[str] = []
    for key in (
        "javaReleaseSha256",
        "dependencyLocksSha256",
        "compositionRecipeSha256",
        "donorSha256",
    ):
        digest = inputs[key]
        if not isinstance(digest, str) or not DIGEST.fullmatch(digest):
            return Failure.ARTIFACT_INVALID
        digests.append(digest)
    bundle = product_asset(value["bundle"], f"kast-composed-setup-v{version}-{target}.tar.gz")
    runtime = product_asset(value["runtime"], f"kast-runtime-v{version}-{target}.zip")
    if (
        isinstance(bundle, Failure)
        or isinstance(runtime, Failure)
        or not mapping(evidence)
        or set(evidence) - {"composition"}
        != {
            "receipt",
            "producer",
            "bundleSha256",
            "runtimeSha256",
            "controlSha256",
            "kind",
            "outcome",
        }
    ):
        return Failure.ARTIFACT_INVALID
    base: ProductAsset | None = None
    composition: NativeCompositionEvidence | None = None
    base_value, composition_value = value.get("runtimeBase"), evidence.get("composition")
    if base_value is not None or composition_value is not None:
        if (
            not mapping(base_value)
            or not isinstance(base_value.get("sha256"), str)
            or not mapping(composition_value)
            or set(composition_value)
            != {"baseSha256", "nativeRuntimeSha256", "nativeBundleSha256", "runtimeSha256"}
        ):
            return Failure.ARTIFACT_INVALID
        parsed_base = product_asset(
            base_value, f"kast-runtime-base-{target}-{base_value['sha256']}.zip"
        )
        if isinstance(parsed_base, Failure):
            return parsed_base
        witnesses: list[str] = []
        for key in ("baseSha256", "nativeRuntimeSha256", "nativeBundleSha256", "runtimeSha256"):
            witness = composition_value[key]
            if not isinstance(witness, str) or not DIGEST.fullmatch(witness):
                return Failure.ARTIFACT_INVALID
            witnesses.append(witness)
        if witnesses[0] != parsed_base.sha256 or witnesses[3] != runtime.sha256:
            return Failure.ARTIFACT_INVALID
        base, composition = parsed_base, NativeCompositionEvidence(*witnesses)
    receipt = product_asset(evidence["receipt"], f"qualification-{target}.json")
    provenance = evidence["producer"]
    producer = (
        LocalProductProducer()
        if mapping(provenance) and set(provenance) == {"kind"} and provenance["kind"] == "LOCAL"
        else product_producer(provenance, ".github/workflows/composed-linux.yml")
    )
    control = evidence["controlSha256"]
    if (
        isinstance(receipt, Failure)
        or isinstance(producer, Failure)
        or not isinstance(control, str)
        or not DIGEST.fullmatch(control)
        or evidence["bundleSha256"] != bundle.sha256
        or evidence["runtimeSha256"] != runtime.sha256
        or evidence["kind"] != "NATIVE"
        or evidence["outcome"] != "COMPLETE"
    ):
        return Failure.ARTIFACT_INVALID
    return ProductTarget(
        target,
        ProductInputs(*digests),
        bundle,
        runtime,
        NativeQualification(
            receipt, producer, bundle.sha256, runtime.sha256, control, composition=composition
        ),
        base,
    )


def parse_installed_product_record(value: object) -> ProductRecord | LocalProductRecord | Failure:
    """Schema evidence only; producer and retained byte admission belong to the publisher."""
    if not mapping(value) or set(value) != {
        "schemaVersion",
        "repository",
        "sourceRevision",
        "sourceTree",
        "version",
        "producer",
        "targets",
    }:
        return Failure.ARTIFACT_INVALID
    build, tree, version, targets = (
        value[key] for key in ("sourceRevision", "sourceTree", "version", "targets")
    )
    provenance = value["producer"]
    producer = (
        LocalProductProducer()
        if value["schemaVersion"] == 4
        and mapping(provenance)
        and set(provenance) == {"kind"}
        and provenance["kind"] == "LOCAL"
        else product_producer(provenance, ".github/workflows/ci.yml")
    )
    if (
        type(value["schemaVersion"]) is not int
        or value["schemaVersion"] not in (2, 3, 4, MACOS_PRODUCT_SCHEMA)
        or value["repository"] != REPOSITORY
        or not revision(build)
        or not revision(tree)
        or not isinstance(version, str)
        or len(version) > 64
        or not re.fullmatch(r"0\.0\.[1-9][0-9]*", version)
        or isinstance(producer, Failure)
        or not sequence(targets)
        or len(targets) != (1 if value["schemaVersion"] in (4, MACOS_PRODUCT_SCHEMA) else 2)
    ):
        return Failure.ARTIFACT_INVALID
    facts: list[ProductTarget] = []
    for target in targets:
        admitted = product_target(target, version)
        if isinstance(admitted, Failure):
            return admitted
        facts.append(admitted)
    if isinstance(producer, LocalProductProducer):
        if any(not isinstance(item.qualification.producer, LocalProductProducer) for item in facts):
            return Failure.ARTIFACT_INVALID
        return LocalProductRecord(4, REPOSITORY, build, tree, version, producer, tuple(facts))
    if value["schemaVersion"] == 4 or any(
        not isinstance(item.qualification.producer, ProductProducer) for item in facts
    ):
        return Failure.ARTIFACT_INVALID
    required = (
        ("macos-aarch64",) if value["schemaVersion"] == MACOS_PRODUCT_SCHEMA else PRODUCT_TARGETS
    )
    if tuple(item.target for item in facts) != required:
        return Failure.ARTIFACT_INVALID
    if any(
        (item.runtimeBase is not None) != (value["schemaVersion"] in (3, MACOS_PRODUCT_SCHEMA))
        for item in facts
    ):
        return Failure.ARTIFACT_INVALID
    return ProductRecord(
        value["schemaVersion"], REPOSITORY, build, tree, version, producer, tuple(facts)
    )


def parse_product_record(value: object) -> ProductRecord | Failure:
    record = parse_installed_product_record(value)
    return Failure.ARTIFACT_INVALID if isinstance(record, LocalProductRecord) else record


def decode_product_record(raw: bytes) -> ProductRecord | Failure:
    if len(raw) > MAXIMUM_RECORD_BYTES:
        return Failure.ARTIFACT_INVALID
    try:
        return parse_product_record(document(raw))
    except (ValueError, UnicodeError, RecursionError):
        return Failure.ARTIFACT_INVALID


def decode_installed_product_record(raw: bytes) -> ProductRecord | LocalProductRecord | Failure:
    if len(raw) > MAXIMUM_RECORD_BYTES:
        return Failure.ARTIFACT_INVALID
    try:
        return parse_installed_product_record(document(raw))
    except (ValueError, UnicodeError, RecursionError):
        return Failure.ARTIFACT_INVALID


def native_receipt_matches(target: ProductTarget, receipt: object) -> bool:
    from dataclasses import asdict

    if not mapping(receipt) or receipt.get("qualification") != "COMPLETE":
        return False
    composition = target.qualification.composition
    expected = composition.nativeRuntimeSha256 if composition else target.runtime.sha256
    # Published component-native receipts remain admissible without relabelling
    # their proof. New assembly receipts do not claim installed acceptance.
    version = receipt.get("schemaVersion", 1)
    if type(version) is not int:
        return False
    if version == 1:
        if (
            receipt.get("qualificationStage") != "COMPONENT_NATIVE"
            or not isinstance(harness := receipt.get("harnessSha256"), str)
            or not DIGEST.fullmatch(harness)
            or not mapping(receipt.get("probe"))
            or not mapping(containers := receipt.get("containers"))
        ):
            return False
        runtime, control = containers.get("runtimeSha256"), containers.get("controlSha256")
    elif version == 2:
        if receipt.get("qualificationStage") != "COMPONENT_ASSEMBLY" or set(receipt) != {
            "schemaVersion",
            "qualificationStage",
            "qualification",
            "sourceRevision",
            "bundleSha256",
            "runtimeSha256",
            "controlSha256",
            "composition",
        }:
            return False
        runtime, control = receipt.get("runtimeSha256"), receipt.get("controlSha256")
    else:
        return False
    return (
        runtime == expected
        and control == target.qualification.controlSha256
        and receipt.get("composition") == (asdict(composition) if composition else None)
    )


@dataclass(frozen=True, slots=True)
class ReleaseMapping:
    schemaVersion: int
    publicVersion: str
    buildRecordSha256: str


def parse_release_mapping(value: object) -> ReleaseMapping | Failure:
    if not mapping(value) or set(value) != {"schemaVersion", "publicVersion", "buildRecordSha256"}:
        return Failure.ARTIFACT_INVALID
    version, digest = value["publicVersion"], value["buildRecordSha256"]
    if (
        type(value["schemaVersion"]) is not int
        or value["schemaVersion"] != 1
        or not isinstance(version, str)
        or len(version) > 64
        or not VERSION.fullmatch(version)
        or not isinstance(digest, str)
        or not DIGEST.fullmatch(digest)
    ):
        return Failure.ARTIFACT_INVALID
    return ReleaseMapping(1, version, digest)


@dataclass(frozen=True, slots=True)
class ProductSelection:
    releaseTag: str
    record: ProductRecord | LocalProductRecord
    recordSha256: str
    policy: str
    publicVersion: str | None
    mainRevision: str | None
    type: Literal["Product"] = "Product"

    @property
    def version(self) -> str:
        return self.record.version


@dataclass(frozen=True, slots=True)
class HostedContract:
    runtimeProtocolIdentity: str
    operationRegistryDigest: str
    wireSchemaDigest: str
    capabilities: tuple[str, ...]
    type: Literal["HOSTED_CONTRACT"] = "HOSTED_CONTRACT"


def parse_contract(value: object) -> HostedContract | Failure:
    if (
        not mapping(value)
        or set(value)
        != {
            "type",
            "runtimeProtocolIdentity",
            "operationRegistryDigest",
            "wireSchemaDigest",
            "capabilities",
        }
        or value["type"] != "HOSTED_CONTRACT"
    ):
        return Failure.ARTIFACT_INVALID
    protocol, registry, wire, capabilities = (
        value[key]
        for key in (
            "runtimeProtocolIdentity",
            "operationRegistryDigest",
            "wireSchemaDigest",
            "capabilities",
        )
    )
    if (
        not isinstance(protocol, str)
        or len(protocol) > 128
        or protocol != "kast.ide-hosted.runtime.v3"
        or not isinstance(registry, str)
        or not isinstance(wire, str)
        or not all(re.fullmatch(r"sha256:[0-9a-f]{64}", digest) for digest in (registry, wire))
        or not sequence(capabilities)
    ):
        return Failure.ARTIFACT_INVALID
    names = (
        "workspace.lifecycle",
        "query.run",
        "source.read",
        "diagnostic.check",
        "declared-effects.check",
        "call-replacement.plan",
        "inspection.run",
        "change.plan",
        "change.apply",
        "change.recover",
        "change.restore",
        "change.cleanup",
    )
    if (
        len(capabilities) != len(names)
        or not all(isinstance(item, str) for item in capabilities)
        or set(capabilities) != set(names)
    ):
        return Failure.ARTIFACT_INVALID
    return HostedContract(protocol, registry, wire, names)


@dataclass(frozen=True, slots=True)
class ComponentRecord:
    version: str
    source_revision: str
    artifact_name: str
    sha256: str
    bytes: int
    contract: HostedContract


def parse_component(
    raw: bytes, version: str, artifact_name: str, idea_line: str | None
) -> ComponentRecord | Failure:
    try:
        value = document(raw)
    except (ValueError, UnicodeError, RecursionError):
        return Failure.ARTIFACT_INVALID
    host = idea_line is not None
    fields = (
        {
            "type",
            "hostedPluginVersion",
            "artifact",
            "providedHostedContract",
            "supportedIntellijReleaseLine",
            "sourceRevision",
        }
        if host
        else {"type", "controlVersion", "artifact", "requiredHostedContract", "sourceRevision"}
    )
    if (
        not mapping(value)
        or set(value) != fields
        or value["type"] != ("HOST_RELEASE" if host else "CONTROL_RELEASE")
        or value["hostedPluginVersion" if host else "controlVersion"] != version
        or (host and value["supportedIntellijReleaseLine"] != idea_line)
        or not revision(value["sourceRevision"])
    ):
        return Failure.ARTIFACT_INVALID
    artifact = value["artifact"]
    if (
        not mapping(artifact)
        or set(artifact) != {"fileName", "sha256", "bytes"}
        or artifact["fileName"] != artifact_name
    ):
        return Failure.ARTIFACT_INVALID
    sha, size = artifact["sha256"], artifact["bytes"]
    contract = parse_contract(value["providedHostedContract" if host else "requiredHostedContract"])
    if (
        not isinstance(sha, str)
        or not re.fullmatch(r"sha256:[0-9a-f]{64}", sha)
        or type(size) is not int
        or not 1 <= size <= MAXIMUM_PAYLOAD_BYTES
        or isinstance(contract, Failure)
    ):
        return Failure.ARTIFACT_INVALID
    return ComponentRecord(
        version, value["sourceRevision"], artifact_name, sha.removeprefix("sha256:"), size, contract
    )


@dataclass(frozen=True, slots=True)
class AdmittedComposition:
    identity: BuildIdentity
    control_root: Path
    host_archive: Path


def asset_url(selection: StableSelection, name: str) -> str:
    return f"{RELEASE_URL}/{selection.releaseTag}/{name}"


def file_digest(path: Path) -> str:
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def checked_record(
    selection: StableSelection, name: str, directory: Path, source: ReleaseSource
) -> bytes | Failure:
    checksum = source.read(asset_url(selection, name + ".sha256"), 512)
    raw = source.read(asset_url(selection, name), MAXIMUM_RECORD_BYTES)
    if isinstance(checksum, TRANSFER_REJECTIONS) or isinstance(raw, TRANSFER_REJECTIONS):
        if name.startswith("kast-control-release-") and raw is TransferFailure.NOT_FOUND:
            return Failure.INSTALLER_CONTRACT_UNSUPPORTED
        return Failure.ARTIFACT_INVALID
    expected = hashlib.sha256(raw).hexdigest()
    if checksum != f"{expected}  {name}\n".encode():
        return Failure.ARTIFACT_INVALID
    with (directory / name).open("xb") as output:
        _ = output.write(raw)
    with (directory / (name + ".sha256")).open("xb") as output:
        _ = output.write(checksum)
    return raw


def download_asset(
    selection: StableSelection, record: ComponentRecord, directory: Path, source: ReleaseSource
) -> DownloadedFile | Failure:
    checksum = source.read(asset_url(selection, record.artifact_name + ".sha256"), 512)
    if (
        isinstance(checksum, TRANSFER_REJECTIONS)
        or checksum != f"{record.sha256}  {record.artifact_name}\n".encode()
    ):
        return Failure.ARTIFACT_INVALID
    with (directory / (record.artifact_name + ".sha256")).open("xb") as output:
        _ = output.write(checksum)
    destination = directory / record.artifact_name
    result = source.download(asset_url(selection, record.artifact_name), destination, record.bytes)
    if result is TransferFailure.NOT_FOUND:
        return Failure.PLATFORM_UNAVAILABLE
    if isinstance(result, TRANSFER_REJECTIONS):
        return Failure.ARTIFACT_INVALID
    if (
        result.path != destination
        or destination.is_symlink()
        or not destination.is_file()
        or result.sha256 != record.sha256
        or result.bytes != record.bytes
        or destination.stat().st_size != record.bytes
        or file_digest(destination) != record.sha256
    ):
        return Failure.ARTIFACT_INVALID
    return result


def extract_control(archive: Path, destination: Path) -> Failure | Admission:
    try:
        with tarfile.open(archive, "r:gz") as source:
            members: list[tarfile.TarInfo] = []
            names: set[str] = set()
            total = 0
            for member in source:
                name = member.name.rstrip("/") if member.isdir() else member.name
                parts = name.split("/")
                total += member.size
                if (
                    len(members) >= MAXIMUM_ENTRIES
                    or total > MAXIMUM_PAYLOAD_BYTES
                    or member.size < 0
                    or len(name) > 4096
                    or len(parts) > 32
                    or "\\" in name
                    or any(part in ("", ".", "..") for part in parts)
                    or parts[0] not in ("bin", "lib", "share")
                    or not (member.isdir() or member.isreg())
                    or name in names
                ):
                    return Failure.ARTIFACT_INVALID
                names.add(name)
                members.append(member)
            if not members:
                return Failure.ARTIFACT_INVALID
            destination.mkdir(mode=0o700)
            for member in members:
                path = destination.joinpath(*PurePosixPath(member.name).parts)
                if member.isdir():
                    path.mkdir(parents=True, exist_ok=True)
                else:
                    path.parent.mkdir(parents=True, exist_ok=True)
                    source_file = source.extractfile(member)
                    if source_file is None:
                        return Failure.ARTIFACT_INVALID
                    with source_file, path.open("xb") as output:
                        shutil.copyfileobj(source_file, output)
                    path.chmod(member.mode & 0o777)
        return Admission.ADMITTED
    except (OSError, tarfile.TarError):
        return Failure.ARTIFACT_INVALID


def inspect_host(
    archive: Path, identity: BuildIdentity, contract: HostedContract
) -> Failure | Admission:
    try:
        with zipfile.ZipFile(archive) as source:
            entries = source.infolist()
            paths = [entry.filename.rstrip("/") for entry in entries]
            if (
                not entries
                or len(entries) > MAXIMUM_ENTRIES
                or len(set(paths)) != len(paths)
                or sum(entry.file_size for entry in entries) > MAXIMUM_PAYLOAD_BYTES
                or any(
                    (path != "kast-ide-hosted" and not path.startswith("kast-ide-hosted/"))
                    or "\\" in path
                    or any(part in ("", ".", "..") for part in path.split("/"))
                    or stat.S_ISLNK(entry.external_attr >> 16)
                    for path, entry in zip(paths, entries, strict=True)
                )
            ):
                return Failure.ARTIFACT_INVALID
            hosts = [
                entry
                for entry in entries
                if entry.filename.startswith("kast-ide-hosted/lib/kast-ide-hosted")
                and entry.filename.endswith(".jar")
            ]
            if len(hosts) != 1:
                return Failure.ARTIFACT_INVALID
            with zipfile.ZipFile(io.BytesIO(source.read(hosts[0]))) as plugin:
                resource_names = (
                    "META-INF/plugin.xml",
                    "hosted-contract.json",
                    "kast-hosted-query.properties",
                )
                if any(
                    plugin.getinfo(name).file_size > MAXIMUM_RECORD_BYTES for name in resource_names
                ):
                    return Failure.ARTIFACT_INVALID
                descriptor = XML.fromstring(plugin.read("META-INF/plugin.xml"))
                if (
                    descriptor.findtext("id") != "io.github.amichne.kast.ide-hosted"
                    or descriptor.findtext("version") != identity.version
                ):
                    return Failure.ARTIFACT_INVALID
                if parse_contract(document(plugin.read("hosted-contract.json"))) != contract:
                    return Failure.ARTIFACT_INVALID
                properties: dict[str, str] = {}
                for line in (
                    plugin.read("kast-hosted-query.properties").decode("utf-8").splitlines()
                ):
                    if not line or line.startswith("#"):
                        continue
                    key, separator, value = line.partition("=")
                    if not separator or key in properties:
                        return Failure.ARTIFACT_INVALID
                    properties[key] = value
                if (
                    properties.get("version"),
                    properties.get("sourceRevision"),
                    properties.get("sourceTree"),
                ) != (identity.version, identity.buildRevision, identity.sourceTree):
                    return Failure.ARTIFACT_INVALID
        return Admission.ADMITTED
    except (OSError, ValueError, KeyError, UnicodeError, XML.ParseError, zipfile.BadZipFile):
        return Failure.ARTIFACT_INVALID


def inspect_control(
    control: Path, selection: StableSelection, record: ComponentRecord, target: str = PLATFORM
) -> BuildIdentity | Failure:
    try:
        metadata = document((control / "share/kast/ide-host.json").read_bytes())
        if (
            not mapping(metadata)
            or metadata.get("schemaVersion") != 2
            or metadata.get("execution") != "existing_ide"
            or metadata.get("productVersion") != selection.version
            or parse_contract(metadata.get("requiredHostedContract")) != record.contract
        ):
            return Failure.ARTIFACT_INVALID
        build = document((control / "share/kast/build-identity.json").read_bytes())
        if (
            not mapping(build)
            or set(build) != {"version", "sourceRevision", "sourceTree"}
            or build["version"] != selection.version
            or build["sourceRevision"] != record.source_revision
            or not revision(build["sourceTree"])
        ):
            return Failure.ARTIFACT_INVALID
        identity = BuildIdentity(
            selection.releaseTag,
            selection.version,
            record.source_revision,
            build["sourceTree"],
        )
        executable = control / "share/kast/libexec/kast-management"
        native_header = (
            b"\xcf\xfa\xed\xfe\x0c\x00\x00\x01"
            if target == "macos-aarch64"
            else b"\x7fELF\x02\x01\x01\x00"
        )
        with executable.open("rb") as stream:
            if stream.read(8) != native_header or not os.access(executable, os.X_OK):
                return Failure.ARTIFACT_INVALID
            if target == "linux-x86_64":
                _ = stream.seek(18)
                if stream.read(2) != b"\x3e\x00":
                    return Failure.ARTIFACT_INVALID
        query = control / "bin/kast-query"
        with query.open("rb") as stream:
            query_header = stream.read(8)
        if not os.access(query, os.X_OK):
            return Failure.ARTIFACT_INVALID
        jvm_layout = control / "share/kast/jvm-control-v1"
        native_layout = control / "share/kast/native-control-v1"
        if jvm_layout.exists():
            # The Control executable runs one JVM entry from lib; no bytecode lives elsewhere.
            if jvm_layout.read_bytes() != b"1\n":
                return Failure.INSTALLER_CONTRACT_UNSUPPORTED
            libraries = control / "lib"
            if (
                query_header != b"#!/bin/s"
                or not libraries.is_dir()
                or not any(libraries.glob("*.jar"))
            ):
                return Failure.ARTIFACT_INVALID
            if any(
                path.suffix == ".class" or (path.suffix == ".jar" and path.parent != libraries)
                for path in control.rglob("*")
            ):
                return Failure.ARTIFACT_INVALID
            if native_executables(control) != [executable]:
                return Failure.ARTIFACT_INVALID
        elif native_layout.exists():
            if native_layout.read_bytes() != b"1\n":
                return Failure.INSTALLER_CONTRACT_UNSUPPORTED
            if query_header != b"#!/bin/s" or (control / "lib").exists():
                return Failure.ARTIFACT_INVALID
            if any(path.suffix in (".jar", ".class") for path in control.rglob("*")):
                return Failure.ARTIFACT_INVALID
            if native_executables(control) != [executable]:
                return Failure.ARTIFACT_INVALID
        elif query_header != native_header:
            return Failure.ARTIFACT_INVALID
        if not (control / "share/kast/agent-tools/plugins/kast/skills/kast/SKILL.md").is_file():
            return Failure.INSTALLER_CONTRACT_UNSUPPORTED
        return identity
    except (OSError, ValueError, UnicodeError, RecursionError):
        return Failure.ARTIFACT_INVALID


NATIVE_HEADERS = (
    b"\xcf\xfa\xed\xfe",
    b"\xfe\xed\xfa\xcf",
    b"\x7fELF",
    b"\xce\xfa\xed\xfe",
    b"\xfe\xed\xfa\xce",
    b"\xca\xfe\xba\xbe",
    b"\xbe\xba\xfe\xca",
    b"\xca\xfe\xba\xbf",
    b"\xbf\xba\xfe\xca",
)


def native_executables(control: Path) -> list[Path]:
    """Every native file in the payload; the Control executable must be the only one."""
    found: list[Path] = []
    for path in control.rglob("*"):
        if path.is_file():
            with path.open("rb") as stream:
                if stream.read(4) in NATIVE_HEADERS:
                    found.append(path)
    return found


def resolve_product_mapping(
    selection: StableSelection, source: ReleaseSource
) -> ProductSelection | Rejected:
    base = f"{RELEASE_URL}/{selection.releaseTag}"
    raw = source.read(f"{base}/release-mapping.json", MAXIMUM_RECORD_BYTES)
    if isinstance(raw, TRANSFER_REJECTIONS):
        return Rejected(
            Failure.BINARY_UNAVAILABLE, Stage.RECORDS, selection.version, transfer=transfer(raw)
        )
    try:
        mapping = parse_release_mapping(document(raw))
    except (ValueError, UnicodeError, RecursionError):
        mapping = Failure.ARTIFACT_INVALID
    if isinstance(mapping, Failure) or mapping.publicVersion != selection.version:
        return Rejected(Failure.ARTIFACT_INVALID, Stage.RECORDS, selection.version)
    raw = source.read(f"{base}/build-record.json", MAXIMUM_RECORD_BYTES)
    if isinstance(raw, TRANSFER_REJECTIONS):
        return Rejected(
            Failure.BINARY_UNAVAILABLE, Stage.RECORDS, selection.version, transfer=transfer(raw)
        )
    record = decode_product_record(raw)
    if isinstance(record, Failure) or hashlib.sha256(raw).hexdigest() != mapping.buildRecordSha256:
        return Rejected(Failure.ARTIFACT_INVALID, Stage.RECORDS, selection.version)
    return ProductSelection(
        selection.releaseTag,
        record,
        mapping.buildRecordSha256,
        selection.policy.value,
        selection.version,
        None,
    )


def stage_component_archives(
    selection: StableSelection,
    idea_line: str,
    directory: Path,
    source: ReleaseSource,
    *,
    target: str = PLATFORM,
) -> AdmittedComposition | Rejected:
    """Legacy component inspection only. This is not complete product admission."""
    requested = selection.version
    if target not in PRODUCT_TARGETS or idea_line != LAUNCH_PLATFORM_LINE.value:
        return Rejected(Failure.PLATFORM_UNAVAILABLE, Stage.SELECTION, requested)
    try:
        if (
            not directory.is_absolute()
            or directory.resolve() != directory
            or not directory.is_dir()
        ):
            return Rejected(Failure.ARTIFACT_INVALID, Stage.STAGING, requested)
        downloads = directory / "downloads"
        downloads.mkdir(mode=0o700)
        control_name = f"kast-control-v{selection.version}-{target}.tar.gz"
        host_name = f"kast-ide-hosted-v{selection.version}-idea-{idea_line}.zip"
        records: list[ComponentRecord] = []
        for component, archive, line in (
            ("control", control_name, None),
            ("host", host_name, idea_line),
        ):
            name = f"kast-{component}-release-v{selection.version}.json"
            raw = checked_record(selection, name, downloads, source)
            if isinstance(raw, Failure):
                return Rejected(raw, Stage.RECORDS, requested)
            parsed = parse_component(raw, selection.version, archive, line)
            if isinstance(parsed, Failure):
                return Rejected(parsed, Stage.CONTRACT, requested)
            records.append(parsed)
        control_record, host_record = records
        if (
            control_record.source_revision != host_record.source_revision
            or control_record.contract != host_record.contract
        ):
            return Rejected(Failure.ARTIFACT_INVALID, Stage.CONTRACT, requested)
        files: list[DownloadedFile] = []
        for record in records:
            downloaded = download_asset(selection, record, downloads, source)
            if isinstance(downloaded, Failure):
                return Rejected(downloaded, Stage.DOWNLOAD, requested)
            files.append(downloaded)
        control, host = files
        control_root = directory / "control"
        rejected = extract_control(control.path, control_root)
        if isinstance(rejected, Failure):
            return Rejected(rejected, Stage.ARCHIVE, requested)
        identity = inspect_control(control_root, selection, control_record, target)
        if isinstance(identity, Failure):
            return Rejected(identity, Stage.CONTRACT, requested)
        rejected = inspect_host(host.path, identity, control_record.contract)
        if isinstance(rejected, Failure):
            return Rejected(rejected, Stage.CONTRACT, requested)
        return AdmittedComposition(
            identity,
            control_root,
            host.path,
        )
    except (OSError, ValueError, UnicodeError, RecursionError):
        return Rejected(Failure.ARTIFACT_INVALID, Stage.STAGING, requested)
