"""Fail closed when a project move loses an owner, a source root or a capability."""

import json
import subprocess
import tomllib
import unittest
from pathlib import Path

from project_inventory import parse_projects, unowned_sources
from validation_scope import NATIVE_INPUT_MODULES, PRODUCT_MODULES, ROOT, SOURCE_CHECKS, path_checks
from verification_plan import GRAPH


class ProjectInventoryTest(unittest.TestCase):
    header = "kind\tid\tdirectory\tcapability\trole\n"
    parent = "parent\t:jobs\tlogical\t-\t-\n"
    api = "boundary\t:jobs:contract\tpublic/api\tjobs\tCONTRACT\n"
    service = "member\t:jobs:service\tengine/jobs/work\tjobs\tSERVICE\n"

    def test_ids_do_not_describe_directories(self):
        modules = parse_projects(self.header + self.service + self.api + self.parent)
        self.assertEqual({"public/api", "engine/jobs/work"}, {m.directory for m in modules})
        self.assertEqual({":jobs:service", ":jobs:contract"}, {m.id for m in modules})

    def test_malformed_or_incomplete_inventories_are_rejected(self):
        for rows in (
            self.parent + self.service,
            self.parent + self.api + self.api,
            self.parent + self.api + self.service.replace("engine/jobs/work", "public/api"),
            self.parent + self.api + self.service.replace("member", "boundary"),
            self.api,
            self.api.replace(":jobs:", ":build:") + self.parent,
            self.parent + self.api.replace("public/api", "public/build/api"),
            self.parent + self.api.replace("public/api", "../api"),
            self.parent + self.api.replace("boundary", "unknown"),
            self.parent + self.api.replace("CONTRACT", ""),
        ):
            with self.subTest(rows=rows), self.assertRaises(ValueError):
                parse_projects(self.header + rows)

    def test_sources_in_groups_and_misspelled_source_sets_are_rejected(self):
        root = "kotlin/engine/query/contract/src/main/kotlin"
        good = (
            f"{root}/Legal.kt",
            "kotlin/adapters/intellij/relation/testData/request-response/src/main/kotlin/V0.kt",
            "kotlin/adapters/intellij/relation/testData/r1-value-flow/Dependency.java",
            "fixtures/example/Main.kt",
        )
        bad = (
            "kotlin/apps/src/main/kotlin/Unmapped.kt",
            "kotlin/engine/query/contract/src/typo/kotlin/Oops.kt",
            f"{root}extra/Unused.java",
            "kotlin/adapters/intellij/relation/testData/unknown/NotAFixture.java",
        )
        self.assertEqual(sorted(bad), unowned_sources(good + bad, (root,)))

    def test_every_product_build_and_collected_root_matches_one_inventory_entry(self):
        tracked = subprocess.check_output(["git", "ls-files", "-z"], cwd=ROOT).decode().split("\0")
        builds = {
            Path(path).parent.as_posix()
            for path in tracked
            if path.endswith(("/build.gradle", "/build.gradle.kts"))
            and not path.startswith(("build-logic/", "buildSrc/", "fixtures/"))
            and "/src/" not in path
        }
        projects = parse_projects((ROOT / "gradle/projects.tsv").read_text())
        self.assertEqual(builds, {project.directory for project in projects})
        graph = {item["owner"]: item["sourceRoots"] for item in json.loads((ROOT / GRAPH).read_text())["consumers"]}
        self.assertEqual(PRODUCT_MODULES, set(graph))
        # No module compiles a spike. Only an entry of the register can hold sources without an owner.
        register = tomllib.loads((ROOT / ".spikes.toml").read_text())
        spikes = tuple(f"{entry['domain']}/spikes/{name}/" for name, entry in register.items())
        product = [path for path in tracked if not path.startswith(spikes)]
        self.assertEqual([], unowned_sources(product, (root for roots in graph.values() for root in roots)))
        roots = {root for roots in graph.values() for root in roots}
        self.assertEqual([], [root for root in roots if "/spikes/" in root])
        self.assertLessEqual(NATIVE_INPUT_MODULES, PRODUCT_MODULES)
        for project in projects:
            with self.subTest(project=project.id):
                self.assertTrue(graph[project.id])
                self.assertTrue(all(path.startswith(project.directory + "/") for path in graph[project.id]))
                if project.id not in NATIVE_INPUT_MODULES:
                    self.assertEqual(SOURCE_CHECKS, path_checks(f"{project.directory}/src/main/kotlin/Example.kt"))
