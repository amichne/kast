"""The publication window depends on admitted main history, never job completion order."""

import json
import unittest
from dataclasses import replace

import developer_catalog as catalog

product = catalog.product


def target(name: str, version: str) -> product.ProductTarget:
    bundle = product.ProductAsset(f"kast-composed-setup-v{version}-{name}.tar.gz", "5" * 64, 5)
    runtime = product.ProductAsset(f"kast-runtime-v{version}-{name}.zip", "6" * 64, 6)
    return product.ProductTarget(
        name,
        product.ProductInputs("1" * 64, "2" * 64, "3" * 64, "4" * 64),
        bundle,
        runtime,
        product.NativeQualification(
            product.ProductAsset(f"qualification-{name}.json", "7" * 64, 7),
            product.ProductProducer(456, 2, ".github/workflows/composed-linux.yml"),
            bundle.sha256,
            runtime.sha256,
            "8" * 64,
        ),
    )


def entry(number: int) -> catalog.ProductBuild:
    version = f"0.0.{number}"
    revision = f"{number:040x}"
    record = product.ProductRecord(
        2,
        "amichne/kast",
        revision,
        "b" * 40,
        version,
        product.ProductProducer(number, 1, ".github/workflows/ci.yml"),
        tuple(target(name, version) for name in ("linux-x86_64", "macos-aarch64")),
    )
    return catalog.ProductBuild(revision, f"developer-v{version}", record, f"{number:064x}")


class CatalogPolicyTest(unittest.TestCase):
    def test_seven_qualified_builds_arrive_out_of_order(self) -> None:
        history = tuple(f"{number:040x}" for number in range(9, 0, -1))
        window = catalog.Catalog(2, ())
        for number in (4, 2, 7, 1, 6, 3, 5):
            result = catalog.merge(window, entry(number), history)
            self.assertIsInstance(result, catalog.Catalog)
            assert isinstance(result, catalog.Catalog)
            window = result
        self.assertEqual(
            (7, 6, 5, 4, 3), tuple(int(build.mainRevision, 16) for build in window.builds)
        )
        self.assertEqual(window, catalog.merge(window, entry(1), history))
        # Main commits 8 and 9 have no admitted product and do not consume a slot.
        self.assertNotIn(f"{8:040x}", {build.mainRevision for build in window.builds})

    def test_republication_keeps_original_bytes_or_rejects(self) -> None:
        original = entry(3)
        current = catalog.Catalog(2, (original,))
        self.assertEqual(current, catalog.merge(current, original, (original.mainRevision,)))
        changed = replace(original, recordSha256="e" * 64)
        self.assertEqual(
            catalog.Failure.IDENTITY_CONFLICT,
            catalog.merge(current, changed, (original.mainRevision,)),
        )

    def test_unproven_main_history_and_corrupt_order_reject(self) -> None:
        self.assertEqual(
            catalog.Failure.MAIN_HISTORY_UNPROVEN,
            catalog.merge(catalog.Catalog(2, ()), entry(2), (entry(1).mainRevision,)),
        )
        self.assertEqual(
            catalog.Failure.CATALOG_INVALID,
            catalog.merge(
                catalog.Catalog(2, (entry(1), entry(2))),
                entry(3),
                (entry(3).mainRevision, entry(2).mainRevision, entry(1).mainRevision),
            ),
        )

    def test_schema_preserves_revisions_and_record_digest(self) -> None:
        encoded = catalog.encode(catalog.Catalog(2, (entry(2),)))
        self.assertEqual({"schemaVersion", "builds"}, set(json.loads(encoded)))
        saved = json.loads(encoded)["builds"][0]
        self.assertEqual(f"{2:040x}", saved["mainRevision"])
        self.assertEqual(f"{2:040x}", saved["record"]["sourceRevision"])
        self.assertEqual(f"{2:064x}", saved["recordSha256"])
        self.assertEqual(catalog.Catalog(2, (entry(2),)), catalog.decode(encoded))
        for raw in (
            encoded.replace('{"schemaVersion":2', '{"schemaVersion":true', 1),
            encoded.replace('{"schemaVersion":2', '{"schemaVersion":1', 1),
            encoded.rstrip()[:-1],
            '{"schemaVersion":2,"schemaVersion":2,"builds":[]}',
            catalog.encode(catalog.Catalog(2, tuple(entry(number) for number in range(6, 0, -1)))),
        ):
            with self.subTest(raw=raw):
                self.assertEqual(catalog.Failure.CATALOG_INVALID, catalog.decode(raw))


class PublicationConcurrencyTest(unittest.TestCase):
    def test_unchanged_catalog_needs_exact_pointer_before_skipping_writes(self) -> None:
        document = catalog.Catalog(2, (entry(3),))
        pointer = catalog.latest_pointer(document)
        for existing, expected in (
            (pointer, catalog.CommitResult.UNCHANGED),
            (None, catalog.CommitResult.COMMITTED),
            ("old pointer\n", catalog.CommitResult.COMMITTED),
        ):
            with self.subTest(pointer=existing):
                snapshot = catalog.Snapshot(
                    "a" * 40, "b" * 40, document, False, existing, catalog.selectable(entry(3))
                )
                writes: list[catalog.Catalog] = []

                def commit(
                    before: catalog.Snapshot,
                    after: catalog.Catalog,
                    latest: str,
                    *,
                    expected_snapshot: catalog.Snapshot = snapshot,
                    recorded: list[catalog.Catalog] = writes,
                ) -> catalog.CommitResult:
                    self.assertEqual(expected_snapshot, before)
                    self.assertEqual(pointer, latest)
                    recorded.append(after)
                    return catalog.CommitResult.COMMITTED

                self.assertEqual(
                    expected,
                    catalog.publish(
                        entry(3),
                        lambda snapshot=snapshot: snapshot,
                        lambda listed: listed,
                        lambda revisions: revisions,
                        commit,
                    ),
                )
                self.assertEqual([] if existing == pointer else [document], writes)

    def test_a_late_build_outside_the_window_still_becomes_selectable(self) -> None:
        document = catalog.Catalog(2, tuple(entry(number) for number in range(6, 1, -1)))
        late = entry(1)
        for saved, expected, writes in (
            (None, catalog.CommitResult.COMMITTED, 1),
            (catalog.selectable(late), catalog.CommitResult.UNCHANGED, 0),
            (catalog.selectable(entry(2)), catalog.Failure.IDENTITY_CONFLICT, 0),
        ):
            with self.subTest(saved=saved):
                snapshot = catalog.Snapshot(
                    "a" * 40, "b" * 40, document, False, catalog.latest_pointer(document), saved
                )
                written: list[catalog.Catalog] = []

                def commit(
                    before: catalog.Snapshot,
                    after: catalog.Catalog,
                    latest: str,
                    *,
                    recorded: list[catalog.Catalog] = written,
                ) -> catalog.CommitResult:
                    recorded.append(after)
                    return catalog.CommitResult.COMMITTED

                self.assertEqual(
                    expected,
                    catalog.publish(
                        late,
                        lambda snapshot=snapshot: snapshot,
                        lambda listed: listed,
                        lambda revisions: tuple(sorted(revisions, reverse=True)),
                        commit,
                    ),
                )
                self.assertEqual([document] * writes, written)

    def test_contended_write_recomputes_from_newly_admitted_catalog(self) -> None:
        initial = catalog.Catalog(2, (entry(3),))
        concurrent = catalog.Catalog(2, (entry(5), entry(3)))
        snapshots = [
            catalog.Snapshot("a" * 40, "b" * 40, initial, False),
            catalog.Snapshot("c" * 40, "d" * 40, concurrent, False),
        ]
        writes: list[tuple[str, catalog.Catalog, str]] = []

        def read() -> catalog.Snapshot:
            return snapshots.pop(0)

        def history(revisions: tuple[str, ...]) -> tuple[str, ...]:
            return tuple(sorted(revisions, reverse=True))

        def commit(
            snapshot: catalog.Snapshot, document: catalog.Catalog, pointer: str
        ) -> catalog.CommitResult:
            writes.append((snapshot.head, document, pointer))
            return (
                catalog.CommitResult.CONTENDED
                if len(writes) == 1
                else catalog.CommitResult.COMMITTED
            )

        result = catalog.publish(entry(4), read, lambda listed: listed, history, commit)
        self.assertEqual(catalog.CommitResult.COMMITTED, result)
        self.assertEqual((entry(5), entry(4), entry(3)), writes[1][1].builds)
        self.assertEqual(f"developer-v0.0.5 0.0.5 {5:040x}\n", writes[1][2])
        self.assertFalse(snapshots)

    def test_continuous_contention_and_invalid_snapshot_never_report_success(self) -> None:
        reads = 0

        def read() -> catalog.Snapshot:
            nonlocal reads
            reads += 1
            return catalog.Snapshot("a" * 40, "b" * 40, catalog.Catalog(2, ()), False)

        def contend(
            snapshot: catalog.Snapshot, document: catalog.Catalog, pointer: str
        ) -> catalog.CommitResult:
            return catalog.CommitResult.CONTENDED

        result = catalog.publish(
            entry(1), read, lambda listed: listed, lambda revisions: revisions, contend
        )
        self.assertEqual(catalog.Failure.CONCURRENT_CHANGE, result)
        self.assertEqual(catalog.MAXIMUM_PUBLICATION_TRIES, reads)


if __name__ == "__main__":
    unittest.main()
