#!/usr/bin/env python3
"""Focused rejection checks for the authored public-tool generator."""

import copy
import hashlib
import importlib.util
import json
import re
import unittest
from unittest.mock import patch
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
GENERATOR = ROOT / "packaging/internal/query/generate-public-query.py"
SCHEMA = ROOT / "kotlin/apps/coordinator/src/main/resources/io/github/amichne/kast/appserver/query/tools.schema.json"
module_spec = importlib.util.spec_from_file_location("public_query_generator", GENERATOR)
generator = importlib.util.module_from_spec(module_spec)
module_spec.loader.exec_module(generator)


class PublicQueryGenerationTest(unittest.TestCase):
    def setUp(self):
        self.authority = json.loads(SCHEMA.read_text())

    def test_agent_schema_references_use_the_indented_public_schema(self):
        outputs = generator.render_tools(self.authority)
        for reference, resource in (
            ('query-schema.json', 'query_symbols.parameters.json'),
            ('query-common-schema.json', 'query_symbols.common.parameters.json'),
        ):
            text = outputs[ROOT / 'agent-tools/references' / reference]
            self.assertTrue(text.startswith('{\n  "'), reference)
            self.assertTrue(text == outputs[generator.RESOURCES / resource], reference)

    def test_detail_selector_reuses_typed_authority_in_both_catalogs(self):
        outputs = generator.render_tools(self.authority)
        for name in ('query_symbols.parameters.json', 'query_symbols.common.parameters.json'):
            definitions = json.loads(outputs[generator.RESOURCES / name])['$defs']
            detail = definitions['ReadResultAction']['properties']['detail']
            selector = definitions[detail['anyOf'][0]['$ref'].split('/')[-1]]
            self.assertEqual({'result', 'section', 'target', 'ordinal', 'kind', 'sha256', 'offset'}, set(selector['required']))
            result = definitions[selector['properties']['result']['$ref'].split('/')[-1]]
            self.assertEqual(46, result['minLength'])
            self.assertEqual('^[0-9a-f]{64}$', selector['properties']['sha256']['pattern'])

    def test_common_catalog_is_one_closed_generated_query_projection(self):
        outputs = generator.render_tools(self.authority)
        schema = json.loads(outputs[generator.RESOURCES / 'query_symbols.common.parameters.json'])
        definitions = schema['$defs']
        self.assertEqual(['SEARCH_DECLARATIONS', 'AT_LOCATION', 'SYMBOL_REFS'],
                         [definitions.get(value.get('$ref', '').split('/')[-1], value)['properties']['type']['enum'][0]
                          for value in definitions['Source']['anyOf']])
        self.assertEqual(['EXPAND_RELATION'], [definitions[value['$ref'].split('/')[-1]]['properties']['type']['enum'][0]
                         for value in definitions['Step']['anyOf']])
        self.assertEqual({'max_results', 'max_returned_bytes'}, set(definitions['ExecutionBudget']['properties']))
        self.assertEqual('Query minimum: 4096 UTF-8 bytes.',
                         definitions['ExecutionBudget']['properties']['max_returned_bytes']['description'])
        self.assertEqual(['RUNNER_CONTROLLED', None],
                         definitions['Run']['properties']['execution_mode']['anyOf'][0]['enum'])
        self.assertNotIn('ImpactDeclarationReference', definitions)
        self.assertNotIn('AllSource', definitions)
        self.assertLessEqual(len(json.dumps(schema, separators=(',', ':')).encode()), 10_000)
        catalog = json.loads(outputs[generator.RESOURCES / 'tools.common.app-server.json'])
        self.assertEqual(1, sum(tool['name'] == 'query_symbols' for tool in catalog['tools']))
        self.assertEqual(schema, catalog['tools'][0]['inputSchema'])

    def test_single_use_leaf_substitution_preserves_exact_constraints_and_shared_nodes(self):
        source = {
            'type': 'object', 'properties': {'one': {'$ref': '#/$defs/Only'},
                'first': {'$ref': '#/$defs/Shared'}, 'second': {'$ref': '#/$defs/Shared'}},
            'required': ['one'], 'additionalProperties': False,
            '$defs': {'Only': {'type': 'string', 'minLength': 2, 'maxLength': 4, 'pattern': '^[a-z]+$'},
                      'Shared': {'type': 'integer', 'minimum': 1, 'maximum': 3}},
        }
        expected = copy.deepcopy(source)
        expected['properties']['one'] = {'type': 'string', 'minLength': 2, 'maxLength': 4, 'pattern': '^[a-z]+$'}
        del expected['$defs']['Only']
        self.assertEqual(expected, generator.inline_single_use_schema_leaves(source))
        self.assertIn('Only', source['$defs'], 'The generator must not mutate its authority')

    def test_single_use_leaf_substitution_rejects_sibling_constraints(self):
        source = {'properties': {'value': {'$ref': '#/$defs/Only', 'maxLength': 1}},
                  '$defs': {'Only': {'type': 'string', 'minLength': 2}}}
        with self.assertRaisesRegex(ValueError, 'sibling constraints'):
            generator.inline_single_use_schema_leaves(source)

    def test_common_single_use_leaves_preserve_the_entire_expanded_contract(self):
        for strict in (False, True):
            with self.subTest(strict=strict):
                with patch.object(generator, 'inline_single_use_schema_leaves', side_effect=copy.deepcopy):
                    before = generator.common_query_schema(self.authority, strict=strict, minimum_bytes=4096)
                after = generator.common_query_schema(self.authority, strict=strict, minimum_bytes=4096)
                def expand(node, definitions):
                    if isinstance(node, list):
                        return [expand(child, definitions) for child in node]
                    if isinstance(node, dict):
                        if '$ref' in node:
                            self.assertEqual({'$ref'}, set(node), 'No sibling constraints can disappear')
                            return expand(definitions[node['$ref'][8:]], definitions)
                        return {key: expand(child, definitions) for key, child in node.items() if key != '$defs'}
                    return node
                self.assertEqual(expand(before, before['$defs']), expand(after, after['$defs']))
                self.assertLess(len(json.dumps(after)), len(json.dumps(before)))
                self.assertLessEqual(len(json.dumps(after, separators=(',', ':')).encode()), 10_000)
                self.assertEqual({'Directory', 'Package', 'ExactRefs', 'RowCursor', 'EvidenceCursor', 'OutputRef',
                                  'Location', 'ImpactWorkspaceDomain', 'ImpactRetainedDomain', 'ImpactSourceDomain',
                                  'SourceRef', 'FullText', 'NoText', 'TextWindow', 'TextExcerpt', 'ExecutionMode', 'Section',
                                  'DeclaredEffectSets'},
                                 before['$defs'].keys() - after['$defs'].keys())

    def test_focused_topics_are_bounded_and_use_authored_examples(self):
        outputs = generator.render_tools(self.authority)
        root = ROOT / 'agent-tools/references/query-topics'
        for name in ('declarations', 'exact-selection', 'relations', 'trace', 'retained-evidence', 'source-reads'):
            topic = outputs[root / (name + '.md')]
            self.assertLessEqual(len(topic.encode('utf-8')), 4096, name)
            self.assertIn('Legal next actions:', topic)
            self.assertIn('Accepted references:', topic)
            self.assertIn('Returned capabilities:', topic)
            for request in re.findall(r'```json\n(.*?)\n```', topic, re.DOTALL):
                self.assertIn(json.loads(request), [example['value'] for example in self.authority['tools'][0]['examples'].values()])
        index = outputs[ROOT / 'agent-tools/references/query-topics.md']
        self.assertLessEqual(len(index.encode('utf-8')), 4096)
        self.assertIn('advanced/', index)

    def test_focused_topics_follow_canonical_enums_and_defaults(self):
        self.authority['$defs']['SearchSource']['properties']['name_match']['enum'] = ['EXACT', 'NEW_MATCH', None]
        self.authority['$defs']['SearchSource']['properties']['name_match']['default'] = 'NEW_MATCH'
        topic = generator.render_tools(self.authority)[ROOT / 'agent-tools/references/query-topics/declarations.md']
        self.assertIn('NEW_MATCH', topic)
        self.assertIn('default: `"NEW_MATCH"`', topic)

    def test_onboarding_reference_preserves_schema_and_interface_query(self):
        generated = generator.render_tools(self.authority)
        root = ROOT / "agent-tools/references"
        self.assertTrue(root / "query-schema.json" in generated, "missing generated onboarding schema")
        self.assertEqual(
            json.loads(generated[generator.RESOURCES / "query_symbols.parameters.json"]),
            json.loads(generated[root / "query-schema.json"]),
        )
        examples = json.loads(generated[root / "query-examples.json"])
        interface = next(example for example in examples if example["name"] == "scopedInterfaceDeclaration")
        source = interface["arguments"]["request"]["source"]
        self.assertEqual(["CLASS"], source["declaration_kinds"])
        self.assertEqual("OrderRepository", source["declaration_name"])
        self.assertEqual("PACKAGE", source["scope"]["type"])
        self.assertIn("INTERFACE", self.authority["tools"][0]["invalidExamples"]["interfaceIsNotAKind"]["value"]["request"]["source"]["declaration_kinds"])

    def test_advanced_reference_enum_values_follow_the_authority(self):
        self.authority["$defs"]["SearchSource"]["properties"]["name_match"]["enum"] = ["EXACT", "NEW_MATCH", None]
        generated = generator.render_tools(self.authority)
        schema = json.loads(generated[ROOT / "agent-tools/references/query-schema.json"])
        self.assertEqual(["EXACT", "NEW_MATCH", None], schema["$defs"]["SearchSource"]["properties"]["name_match"]["enum"])
        brief = generated[ROOT / "agent-tools/references/onboarding.md"]
        self.assertIn("Use `find`", brief)
        self.assertNotIn("EXACT|FUZZY", brief)

    def test_registry_version_follows_the_authority(self):
        self.authority["contractVersion"] = 37
        generated = generator.render_tools(self.authority)
        registry = generated[ROOT / "kotlin/protocol/registry/src/main/kotlin/io/github/amichne/kast/protocol/registry/PublicToolIdentity.kt"]
        self.assertIn("\nconst val PUBLIC_TOOL_CONTRACT_VERSION = 37\n", registry)

    def test_workflow_description_projects_to_registry_and_provider_catalogs(self):
        # Mutate metadata independently of parameter and response schemas.
        tool = self.authority["tools"][0]
        description = 'Workflow "scope" \\ unchanged identities and qualified stops.'
        tool["description"] = description
        generated = generator.render_tools(self.authority)
        registry = generated[ROOT / "kotlin/protocol/registry/src/main/kotlin/io/github/amichne/kast/protocol/registry/PublicToolIdentity.kt"]
        self.assertIn(generator.kotlin_description_literals(description), registry)
        app_server = json.loads(generated[generator.RESOURCES / "tools.app-server.json"])
        projected = next(item for item in app_server["tools"] if item["name"] == tool["name"])
        self.assertEqual(description, projected["description"])
        responses = json.loads(generated[generator.RESOURCES / "tools.responses.json"])
        projected = next(item for item in responses if item["name"] == "kast_" + tool["name"])
        self.assertEqual(description, projected["description"])
        self.assertEqual(
            json.loads((generator.RESOURCES / "query_symbols.parameters.json").read_text()),
            json.loads(generated[generator.RESOURCES / "query_symbols.parameters.json"]),
        )

    def test_query_parameters_share_impact_identity_and_range_schemas(self):
        generated = generator.render_tools(self.authority)
        parameters = json.loads(generated[generator.RESOURCES / "query_symbols.parameters.json"])
        definitions = parameters["$defs"]
        self.assertIn('Query minimum: 4096 UTF-8 bytes.',
                      definitions['ExecutionBudget']['properties']['max_returned_bytes']['description'])
        self.assertEqual(
            {"$ref": "#/$defs/ImpactDeclarationReference"},
            definitions["ImpactDeclaration"]["properties"]["declaration"],
        )
        self.assertEqual(
            {"$ref": "#/$defs/ImpactSourceRange"},
            definitions["ImpactProducer"]["properties"]["anchor"],
        )

    def test_loading_policy_projects_to_registry_and_app_server_catalog(self):
        # Invert every authored policy so an unchanged projection cannot pass.
        for tool in self.authority["tools"]:
            tool["deferLoading"] = not tool["deferLoading"]
        expected = {tool["name"]: tool["deferLoading"] for tool in self.authority["tools"]}
        generated = generator.render_tools(self.authority)
        app_server = json.loads(generated[generator.RESOURCES / "tools.app-server.json"])
        self.assertEqual(expected, {tool["name"]: tool["deferLoading"] for tool in app_server["tools"]})
        registry = generated[ROOT / "kotlin/protocol/registry/src/main/kotlin/io/github/amichne/kast/protocol/registry/PublicToolIdentity.kt"]
        projected = dict(re.findall(r'\("([a-z_]+)", CanonicalOperation\.[A-Z_]+,.*?HostedToolLoading\.([A-Z]+),', registry, re.DOTALL))
        self.assertEqual({name: "DEFERRED" if deferred else "EAGER" for name, deferred in expected.items()}, projected)

    def test_shared_refs_preserve_the_expanded_query_contract(self):
        # Expanded schemas pin constraints, defaults, budget guidance, and required fields.
        expected = {
            "query_symbols.parameters.json": "91558bcb9e25fd17394124d8c7def89e9af1051ebc84ca12742c729d3551304a",
            "query_symbols.openai-parameters.json": "5d8c29ee8b4d78508874e86b4955b721e75be14c197cc4695935643ef47f1b43",
        }
        generated = generator.render_tools(self.authority)
        for name, digest in expected.items():
            schema = json.loads(generated[generator.RESOURCES / name])
            definitions = schema["$defs"]
            # Omitted or null source-set filters include every imported set in scope.
            domain = definitions["ImpactSourceDomain"]
            sets = domain["properties"]["source_sets"]
            self.assertEqual(["array", "null"], sets["type"])
            self.assertEqual(1, sets["minItems"])
            self.assertEqual("openai" in name, "source_sets" in domain["required"])
            sets["type"] = "array"
            sets.pop("description")
            if "openai" not in name:
                domain["required"].insert(1, "source_sets")
            for owner in ("DirectoryScope", "PackageScope"):
                sets = definitions[owner]["properties"]["source_set_names"]
                self.assertEqual(["array", "null"], sets["type"])
                self.assertEqual(1, sets["minItems"])
                self.assertIn("all imported Gradle source sets", sets["description"])
                sets["description"] = (
                    "Omission or null selects the names main and test. Otherwise use exact imported Gradle "
                    "source-set names, not paths, globs, or production/test categories. Empty and duplicate "
                    "lists are rejected by server admission."
                )
            # The mixed-source flow extends the enum and keeps the existing default.
            flow = definitions["ImpactFlow"]
            self.assertEqual(["KOTLIN_FORWARD_V1", "KOTLIN_JAVA_FORWARD_V2"], flow["enum"])
            flow["enum"].remove("KOTLIN_JAVA_FORWARD_V2")
            # Library discovery adds one source branch and leaves every earlier branch unchanged.
            self.assertIn("LibrarySource", definitions)
            del definitions["LibrarySource"]
            definitions["Source"]["anyOf"].remove({"$ref": "#/$defs/LibrarySource"})
            # Issued producer candidates add a strict, epoch-bound invocation range to IMPACT input.
            candidate = {"$ref": "#/$defs/ImpactReferenceText"}
            expected_candidate = {"anyOf": [candidate, {"type": "null"}]}
            self.assertEqual(expected_candidate, definitions["ImpactProducer"]["properties"].pop("candidate_ref"))
            if "candidate_ref" in definitions["ImpactProducer"]["required"]:
                definitions["ImpactProducer"]["required"].remove("candidate_ref")
            # An enumeration also lists constructors, which have no name for a search to match.
            all_kinds = definitions["AllSource"]["properties"]["declaration_kinds"]
            self.assertEqual("CONSTRUCTOR", all_kinds["items"]["enum"].pop(1))
            self.assertEqual(6, all_kinds["maxItems"])
            all_kinds["maxItems"] = 5
            all_kinds["description"] = (
                "null includes all five supported declaration families. Supply a non-empty, non-duplicate list to "
                "restrict them. The class family means Kast's supported class-like declarations. Constructors are "
                "not included."
            )
            # The inventory also reads Java, so its description and ordering version changed.
            definitions['AllSource']['description'] = (
                'Enumerate the four supported Kotlin declaration families in admitted source files, ordered by '
                'canonical file identity and source position (KOTLIN_FILE_SOURCE_V2). Bounded pages preserve '
                'undiscovered files and source positions. Resume the exact continuation to advance the same semantic '
                'universe; discovery observations report exhaustion, retained progress, or a precise terminal cause.'
            )
            # Optional detail syntax and three source-backed descriptions form the intentional delta.
            # Remove that exact delta to keep the prior complete grammar pinned byte-for-byte.
            definitions['ReadResultAction']['properties'].pop('detail')
            if 'openai' in name:
                definitions['ReadResultAction']['required'].remove('detail')
            # Declared effect set selection adds one optional RUN field and its closed definition.
            definitions['RunAction']['properties'].pop('declared_effects')
            if 'openai' in name:
                definitions['RunAction']['required'].remove('declared_effects')
            del definitions['DeclaredEffectSets']
            # Accepted completeness adds one optional RUN field.
            definitions['RunAction']['properties'].pop('accepted_completeness')
            if 'openai' in name:
                definitions['RunAction']['required'].remove('accepted_completeness')
            # The opt-in WALK dispatch adds one optional field.
            definitions['Walk']['properties'].pop('dispatch')
            if 'openai' in name:
                definitions['Walk']['required'].remove('dispatch')
            definitions['ReferenceSource']['properties']['symbol_refs']['items']['description'] = (
                'Opaque exact-symbol reference returned by Kast. Copy the token verbatim; '
                'do not construct, edit, or substitute a candidate reference.'
            )
            definitions['EvidenceCursor']['description'] = (
                "Optional offset in the retained result's evidence. It is independent of the row presentation cursor "
                "and performs no semantic execution. Omission or null preserves the existing evidence presentation."
            )
            definitions['ExecutionBudget']['properties']['max_returned_bytes']['description'] = (
                'Encoded response allowance in bytes. Omission uses KAST_READ_SEMANTIC_RETURNED_BYTES.'
            )

            def expand(node):
                if isinstance(node, list):
                    return [expand(value) for value in node]
                if not isinstance(node, dict):
                    return node
                if "$ref" in node:
                    return expand(definitions[node["$ref"][len("#/$defs/"):]])
                return {key: expand(value) for key, value in node.items() if key != "$defs"}

            # Contract 24 spells every request field in snake_case. Restore the prior camelCase names.
            prior_names = {"accepted_completeness": "acceptedCompleteness", "after_lines": "afterLines", "before_lines": "beforeLines", "candidate_ref": "candidateRef", "compiler_identity": "compilerIdentity", "content_view": "contentView", "declaration_kinds": "declarationKinds", "declaration_name": "declarationName", "declared_effects": "declaredEffects", "exact_target": "exactTarget", "execution_budget": "executionBudget", "execution_mode": "executionMode", "expansion_scope": "expansionScope", "generated_sources": "generatedSources", "include_subdirectories": "includeSubdirectories", "include_subpackages": "includeSubpackages", "left_name": "leftName", "local_declarations": "localDeclarations", "max_diagnostics": "maxDiagnostics", "max_elapsed_ms": "maxElapsedMs", "max_lines": "maxLines", "max_results": "maxResults", "max_returned_bytes": "maxReturnedBytes", "max_work_units": "maxWorkUnits", "maximum_depth": "maximumDepth", "maximum_edges_per_node": "maximumEdgesPerNode", "name_match": "nameMatch", "package_name": "packageName", "reference_version": "referenceVersion", "relative_directory_path": "relativeDirectoryPath", "relative_path": "relativePath", "requested_sites": "requestedSites", "right_name": "rightName", "row_ids": "rowIds", "schema_version": "schemaVersion", "source_policy": "sourcePolicy", "source_set_names": "sourceSetNames", "source_sets": "sourceSets", "symbol_refs": "symbolRefs", "terminal_step": "terminalStep"}

            def prior(node):
                if isinstance(node, list):
                    return [prior(value) for value in node]
                if not isinstance(node, dict):
                    return node
                renamed = {}
                for key, value in node.items():
                    if key == "properties" and isinstance(value, dict):
                        renamed[key] = {prior_names.get(name, name): prior(child) for name, child in value.items()}
                    elif key == "required" and isinstance(value, list):
                        renamed[key] = [prior_names.get(name, name) for name in value]
                    elif key == "description" and isinstance(value, str):
                        renamed[key] = re.sub(
                            r"\b(" + "|".join(prior_names) + r")\b", lambda match: prior_names[match.group(1)], value
                        )
                    else:
                        renamed[key] = prior(value)
                return renamed

            encoded = json.dumps(prior(expand(schema)), sort_keys=True, separators=(",", ":"))
            self.assertEqual(digest, hashlib.sha256(encoded.encode()).hexdigest(), name)

    def test_unknown_loading_policy_rejects(self):
        for policy in (None, "deferred", 1):
            with self.subTest(policy=policy):
                self.authority["tools"][0]["deferLoading"] = policy
                with self.assertRaisesRegex(ValueError, "loading policy"):
                    generator.validate_authority(self.authority)

    def test_terminal_grammar_is_closed_in_both_schema_profiles(self):
        generated = generator.render_tools(self.authority)
        for name in ("query_symbols.parameters.json", "query_symbols.openai-parameters.json"):
            definitions = json.loads(generated[generator.RESOURCES / name])["$defs"]
            run = definitions["RunAction"]
            self.assertIn("terminal_step", run["required"])
            self.assertEqual({"$ref": "#/$defs/TerminalStep"}, run["properties"]["terminal_step"])
            self.assertNotIn("output", run["properties"])
            self.assertEqual(
                [{"$ref": "#/$defs/Emit"}, {"$ref": "#/$defs/Trace"}],
                definitions["TerminalStep"]["anyOf"],
            )
            self.assertNotIn({"$ref": "#/$defs/Trace"}, definitions["Step"]["anyOf"])
            for variant, keys in (("Emit", {"type", "output"}), ("Trace", {"type", "output", "expansion_scope"})):
                node = definitions[variant]
                self.assertEqual(keys, set(node["properties"]))
                self.assertIs(False, node["additionalProperties"])
                self.assertIn("type", node["required"])
                self.assertEqual([variant.upper()], node["properties"]["type"]["enum"])
                if "openai" in name:
                    self.assertEqual(keys, set(node["required"]))
            self.assertEqual([{"$ref": "#/$defs/SymbolsOutput"}], definitions["TraceOutput"]["anyOf"])

    def test_row_compatibility_reference_projects_authored_facts(self):
        self.authority["rowCompatibility"][0]["result"] = "Preserved symbols"
        generated = generator.render_tools(self.authority)
        table = generated[ROOT / "agent-tools/references/query-row-compatibility.md"]
        self.assertIn("| WHERE, DISTINCT_SYMBOLS | Symbols | Preserved symbols |", table)

    def test_word_discovery_is_a_closed_scoped_source(self):
        source = self.authority["$defs"]["TextSource"]
        self.assertEqual(["SEARCH_TEXT"], source["properties"]["type"]["enum"])
        self.assertEqual(["type", "word"], source["required"])
        self.assertFalse(source["additionalProperties"])
        self.assertEqual("^[A-Za-z_][A-Za-z0-9_]*$", source["properties"]["word"]["pattern"])
        self.assertEqual(256, source["properties"]["word"]["maxLength"])
        self.assertEqual("#/$defs/Scope", source["properties"]["scope"]["$ref"])
        references = [branch.get("$ref") for branch in self.authority["$defs"]["Source"]["anyOf"]]
        self.assertIn("#/$defs/TextSource", references)

    def test_library_discovery_admits_only_an_exact_name_and_package(self):
        source = self.authority["$defs"]["LibrarySource"]
        self.assertEqual(["SEARCH_LIBRARY"], source["properties"]["type"]["enum"])
        self.assertEqual(["type", "declaration_name", "package_name"], source["required"])
        self.assertFalse(source["additionalProperties"])
        self.assertEqual({"type", "declaration_name", "package_name"}, set(source["properties"]))
        references = [branch.get("$ref") for branch in self.authority["$defs"]["Source"]["anyOf"]]
        self.assertIn("#/$defs/LibrarySource", references)

    def test_generated_description_lines_bound_escaped_literal_width(self):
        description = '"\\' * 100
        self.authority["tools"][0]["description"] = description
        self.authority["supportTools"][0]["description"] = description
        generated = generator.render_tools(self.authority)
        literals = generator.kotlin_description_literals(description).split(' +\n            ')
        self.assertEqual(description, ''.join(json.loads(literal) for literal in literals))
        for identity in ("PublicToolIdentity", "SupportToolIdentity"):
            source = generated[ROOT / f"kotlin/protocol/registry/src/main/kotlin/io/github/amichne/kast/protocol/registry/{identity}.kt"]
            with self.subTest(identity=identity):
                self.assertTrue(all(len(line) <= 120 for line in source.splitlines()), source)

    def test_generated_discovery_documents_retain_one_owner(self):
        generated = generator.render_tools(self.authority)
        discovery = generated[ROOT / "kotlin/apps/coordinator/src/main/kotlin/io/github/amichne/kast/appserver/query/PublicToolDiscoveryDocuments.kt"]
        ingress = generated[ROOT / "kotlin/apps/coordinator/src/main/kotlin/io/github/amichne/kast/appserver/query/PublicToolDocuments.kt"]
        for name in (
            "DirectoryScope", "PackageScope", "LocationSource", "SearchSource", "TextSource", "AllSource", "LibrarySource",
        ):
            declaration = f"internal data class PublicTool{name}("
            self.assertEqual(1, discovery.count(declaration))
            self.assertNotIn(declaration, ingress)
        self.assertLessEqual(len(discovery.splitlines()), 400)
        self.assertLessEqual(len(ingress.splitlines()), 410)

    def test_trace_documents_retain_one_generated_owner(self):
        generated = generator.render_tools(self.authority)
        trace = generated[ROOT / "kotlin/apps/coordinator/src/main/kotlin/io/github/amichne/kast/appserver/query/PublicToolTrace.kt"]
        ingress = generated[ROOT / "kotlin/apps/coordinator/src/main/kotlin/io/github/amichne/kast/appserver/query/PublicToolDocuments.kt"]
        for name in ("Trace", "Emit"):
            declaration = f"internal data class PublicTool{name}("
            self.assertEqual(1, trace.count(declaration))
            self.assertNotIn(declaration, ingress)
        self.assertLessEqual(len(trace.splitlines()), 400)

    def test_source_documents_and_line_defaults_retain_their_schema_owner(self):
        self.authority['$defs']['SourceTextWindow']['properties']['before_lines']['default'] = 7
        generated = generator.render_tools(self.authority)
        source = generated[ROOT / 'kotlin/apps/coordinator/src/main/kotlin/io/github/amichne/kast/appserver/query/PublicToolSourceDocuments.kt']
        ingress = generated[ROOT / 'kotlin/apps/coordinator/src/main/kotlin/io/github/amichne/kast/appserver/query/PublicToolDocuments.kt']
        self.assertIn('const val sourceBeforeLines = 7', ingress)
        for name in ('ReadSourceAction', 'SourceTextComplete', 'SourceTextNone', 'SourceTextWindow', 'SourceTextExcerpt'):
            declaration = 'internal data ' + ('object' if name in ('SourceTextComplete', 'SourceTextNone') else 'class') + ' PublicTool' + name
            self.assertEqual(1, source.count(declaration))
            self.assertNotIn(declaration, ingress)
        self.assertLessEqual(len(source.splitlines()), 400)

    def test_requested_site_optional_collection_emits_formatter_stable_layout(self):
        generated = generator.render_tools(self.authority)
        source = generated[ROOT / "kotlin/apps/coordinator/src/main/kotlin/io/github/amichne/kast/appserver/query/PublicToolImpactDocuments.kt"]
        self.assertIn("val requestedSites:\n        BoundedProtocolList<io.github.amichne.kast.protocol.contract.ImpactRequestedValueSiteDocument>? =\n        null,", source)
        self.assertNotIn("BoundedProtocolList<io.github.amichne.kast.protocol.contract.ImpactValueSiteReferenceDocument>", source)
        self.assertTrue(all(len(line) <= 120 for line in source.splitlines()), source)

    def test_evidence_cursor_reuses_its_canonical_scalar(self):
        generated = generator.render_tools(self.authority)
        source = generated[ROOT / "kotlin/apps/coordinator/src/main/kotlin/io/github/amichne/kast/appserver/query/PublicToolDocuments.kt"]
        self.assertIn('import io.github.amichne.kast.protocol.contract.QueryEvidenceCursor', source)
        self.assertIn('@SerialName("evidence_cursor")', source)
        self.assertIn('val evidenceCursor: QueryEvidenceCursor? = null,', source)
        self.assertNotIn('class PublicToolEvidenceCursor', source)
        cursor = self.authority['$defs']['EvidenceCursor']
        self.assertEqual(['integer', 'null'], cursor['type'])
        self.assertEqual((0, 1000000), (cursor['minimum'], cursor['maximum']))

    def test_missing_and_invalid_control_defaults_reject(self):
        for replacement in (None, 0, 1001):
            with self.subTest(replacement=replacement):
                authority = copy.deepcopy(self.authority)
                depth = authority["$defs"]["WalkDepth"]
                if replacement is None:
                    del depth["default"]
                else:
                    depth["default"] = replacement
                with self.assertRaisesRegex(ValueError, "default"):
                    generator.validate_authority(authority)

    def test_conflicting_requiredness_rejects(self):
        self.authority["$defs"]["Walk"]["required"].append("maximum_depth")
        with self.assertRaisesRegex(ValueError, "permit omission"):
            generator.validate_authority(self.authority)

    def test_unresolved_reference_rejects(self):
        self.authority["$defs"]["Walk"]["properties"]["maximum_depth"]["$ref"] = "#/$defs/NoSuchDepth"
        with self.assertRaisesRegex(ValueError, "unresolved"):
            generator.validate_authority(self.authority)

    def test_unbound_advertised_tool_rejects(self):
        self.authority["tools"].append({"name": "unknown", "operation": "unknown.run", "schema": {}})
        with self.assertRaisesRegex(ValueError, "Unbound advertised tool"):
            generator.validate_authority(self.authority)

    def test_unbound_support_tool_rejects(self):
        self.authority["supportTools"][0]["binding"] = "UnknownRequest"
        with self.assertRaisesRegex(ValueError, "Unbound support tool"):
            generator.validate_authority(self.authority)


if __name__ == "__main__":
    unittest.main()
