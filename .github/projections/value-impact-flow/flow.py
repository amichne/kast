"""The declared stages of a value impact investigation and an affected-use trace.

Each stage names one source declaration. The extractor checks that declaration in the examined
revision, so the model stays a claim about the source, not a second copy of it.
Stages sit at the level where a typed value crosses a module, a port or a phase.
"""

from __future__ import annotations

from dataclasses import dataclass
from enum import StrEnum


class Flow(StrEnum):
    VALUE = "value"
    AFFECTED = "affected"
    SHARED = "shared"


class Form(StrEnum):
    """How the anchor's language spells a top-level declaration."""

    KOTLIN = "kotlin"
    GO = "go"
    SHELL = "shell"


class Shape(StrEnum):
    """How an outcome type lists its finite cases."""

    SEALED = "sealed"
    ENUM = "enum"


@dataclass(frozen=True)
class Stage:
    id: str
    flow: Flow
    label: str
    path: str
    declaration: str
    produces: str
    summary: str
    form: Form = Form.KOTLIN


@dataclass(frozen=True)
class Edge:
    source: str
    target: str
    flow: Flow
    carries: str


@dataclass(frozen=True)
class Outcome:
    id: str
    flow: Flow
    label: str
    path: str
    declaration: str
    shape: Shape
    raised_by: str
    summary: str


@dataclass(frozen=True)
class Owner:
    """A source root outside the Gradle inventory that still owns stages."""

    directory: str
    label: str


KOTLIN = "kotlin"
CONTROL = f"{KOTLIN}/apps/control/src/main/kotlin/io/github/amichne/kast/cli/publicshell"
COORDINATOR = f"{KOTLIN}/apps/coordinator/src/main/kotlin/io/github/amichne/kast/coordinator"
QUERY_PROTOCOL = f"{KOTLIN}/protocol/query/src/main/kotlin/io/github/amichne/kast/query/protocol"
PROTOCOL_CONTRACT = f"{KOTLIN}/protocol/contract/src/main/kotlin/io/github/amichne/kast/protocol/contract"
QUERY_CONTRACT = f"{KOTLIN}/engine/query/contract/src/main/kotlin/io/github/amichne/kast/query/contract"
QUERY_SERVICE = f"{KOTLIN}/engine/query/service/src/main/kotlin/io/github/amichne/kast/query/service"
RELATION_CONTRACT = f"{KOTLIN}/engine/relation/contract/src/main/kotlin/io/github/amichne/kast/relation/contract"
RELATION_SERVICE = f"{KOTLIN}/engine/relation/service/src/main/kotlin/io/github/amichne/kast/relation/service"
INTELLIJ_RELATION = f"{KOTLIN}/adapters/intellij/relation/src/main/kotlin/io/github/amichne/kast/relation/intellij"
RECIPE = "agent-tools/skills/kast/scripts/kast-recipe"

OWNERS = (
    Owner("control-go", "control-go"),
    Owner("agent-tools/skills/kast/scripts", "kast skill scripts"),
)

STAGES = (
    # Entry points: one public command per question.
    Stage("recipe-impact", Flow.VALUE, "kast impact", RECIPE, "cmd_impact", "private report impact argv",
          "Checks the seed, flow and path selections, then passes the private `report impact` answer through unchanged.", Form.SHELL),
    Stage("recipe-collect", Flow.AFFECTED, "kast recipe collect --then=trace", RECIPE, "cmd_collect", "kast query argv",
          "Runs a retained trace query, reads every page and settles one completeness line.", Form.SHELL),
    Stage("recipe-affected", Flow.AFFECTED, "kast affected", RECIPE, "cmd_affected", "private report affected argv",
          "Passes the private `report affected --base REV` answer through unchanged.", Form.SHELL),
    # Shared transport and admission.
    Stage("control-dispatch", Flow.SHARED, "Go Control dispatch", "control-go/internal/frontend/run.go", "Run", "invocationRequest",
          "Sends public commands to the coordinator socket, or executes the JVM when the coordinator is unreachable.", Form.GO),
    Stage("coordinator-invocation", Flow.SHARED, "Coordinator invocation admission",
          f"{COORDINATOR}/runtime/PublicInvocationOperations.kt", "PublicInvocationOperations", "AdmittedPublicInvocation",
          "Admits the frame, takes an operation lease and runs the public shell."),
    Stage("cli-lowering", Flow.SHARED, "CLI flag lowering", f"{CONTROL}/PublicCliLowering.kt", "lowerFlags", "CliEnvelope",
          "Lowers query flags to one typed CLI action. A private `report` becomes its own typed command."),
    Stage("tool-admission", Flow.SHARED, "Public tool admission", f"{COORDINATOR}/query/PublicToolContract.kt", "AdmittedPublicTool",
          "QueryRunRequest.Run", "Checks the tool schema, fills defaults and lowers to a canonical query request."),
    Stage("canonical-protocol", Flow.SHARED, "Canonical query protocol", f"{QUERY_PROTOCOL}/CanonicalQueryProtocol.kt",
          "CanonicalQueryProtocol", "QueryPlanSyntax", "Runs in the IDE Host. Owns admission, page accumulation and the invocation."),
    Stage("plan-compiler", Flow.SHARED, "Plan compilation", f"{QUERY_CONTRACT}/QueryPlan.kt", "QueryPlanCompiler", "AdmittedQueryPlan",
          "A pure compiler from syntax to a typed source and ordered stages."),
    Stage("query-service", Flow.SHARED, "Query pipeline", f"{QUERY_SERVICE}/QueryService.kt", "QueryService", "PipelineTask",
          "One interpreter over a task deque, with page accounting and checkpoints."),
    Stage("completion-proof", Flow.SHARED, "Completion proof and retention", f"{QUERY_PROTOCOL}/QueryInvocationProjection.kt",
          "QueryInvocationProjection", "QueryPublishedPage",
          "Proves completion under compiler-static resolution, retains the result and issues its reference."),
    Stage("public-reply", Flow.SHARED, "Public reply and exit", f"{CONTROL}/KastPublicCliMain.kt", "preparePublicReply",
          "PublicPreparedOutput", "Maps the reply to its document and a finite exit status."),
    # Value impact investigation.
    Stage("impact-report", Flow.VALUE, "Impact report", f"{CONTROL}/PublicImpact.kt", "ImpactCollector", "ImpactOutcome",
          "Reads every callers page, takes the Nth producer seed, starts one retained value-flow run and counts where its paths stop."),
    Stage("seed-issuance", Flow.VALUE, "Producer seed issuance", f"{QUERY_PROTOCOL}/QueryItemProjector.kt", "QueryItemProjector",
          "QueryImpactProducerDocument", "Projects each callers row's producer as a seed or as a named reason it has none."),
    Stage("impact-admission", Flow.VALUE, "Impact source admission", f"{QUERY_PROTOCOL}/QueryImpactSourceAdmission.kt", "admitImpact",
          "QueryImpactSource", "Checks bounds, domain and model, then asks the compiler to prove each producer."),
    Stage("producer-seed", Flow.VALUE, "K2 producer seed proof", f"{INTELLIJ_RELATION}/IntellijValueProducerSeedNative.kt",
          "IntellijValueProducerSeedNative", "ValueProducerSeed", "K2 proves the invocation anchor and its result site."),
    Stage("route-exploration", Flow.VALUE, "Route exploration", f"{QUERY_SERVICE}/QueryImpactTasks.kt", "QueryImpactTasks",
          "ValueFlowRequest", "Checks for a cycle or a scope exclusion, budgets one read and validates what returns."),
    Stage("value-flow-read", Flow.VALUE, "K2 one-hop value-flow read", f"{INTELLIJ_RELATION}/IntellijValueFlowCompilerAdapter.kt",
          "IntellijValueFlowCompilerAdapter", "ValueFlowStep",
          "Resolves transfers out of one site: returns, arguments, property reads and locals. Each unresolved step is an obligation."),
    Stage("route-extension", Flow.VALUE, "Route extension or terminal", f"{QUERY_SERVICE}/QueryImpactObservedArrivals.kt",
          "compilerImpactArrivals", "QueryImpactPath", "Each transfer extends the route. Each obligation closes the path with a named terminal."),
    Stage("impact-ledger", Flow.VALUE, "Impact ledger", f"{QUERY_CONTRACT}/QueryImpactLedger.kt", "QueryImpactLedger",
          "QueryImpactClosure", "Accounts for every observed step and rejected read before the investigation can close."),
    Stage("path-projection", Flow.VALUE, "Value path projection", f"{QUERY_PROTOCOL}/QueryImpactPathProjection.kt", "QueryImpactPath.impactDocument",
          "ImpactPathDocument", "Serializes each path and the terminal where it stops."),
    # Affected-use trace from one declaration.
    Stage("trace-fanout", Flow.AFFECTED, "Trace fan-out", f"{QUERY_SERVICE}/QueryTraceTasks.kt", "traceTasks", "PipelineTask.Related",
          "Fixed phases: references, callers, implementations or overrides, then one more caller layer."),
    Stage("relation-read", Flow.AFFECTED, "One-hop relation read", f"{RELATION_SERVICE}/RelationService.kt", "RelationService",
          "RelationReadResult", "Admits the read lease before and after compiler work and admits provider progress."),
    Stage("k2-relation-search", Flow.AFFECTED, "K2 relation search", f"{INTELLIJ_RELATION}/IntellijK2RelationSearch.kt",
          "IntellijK2RelationSearch", "RelationCompilation", "Native search lists candidates. K2 resolution admits them."),
    # Affected uses of a diff.
    Stage("affected-report", Flow.AFFECTED, "Affected report", f"{CONTROL}/PublicAffected.kt", "AffectedCollector", "AffectedReport",
          "Coordinates the diff stages and marks the report incomplete for each named reason."),
    Stage("diff-read", Flow.AFFECTED, "Diff read", f"{CONTROL}/PublicAffectedDiff.kt", "affectedChanges", "AffectedChanges",
          "Resolves the base commit, reads a bounded diff and lists untracked sources."),
    Stage("declaration-mapping", Flow.AFFECTED, "Changed lines to declarations", f"{CONTROL}/PublicAffectedMapping.kt",
          "mapAffectedDeclarations", "AffectedTarget", "Maps each changed line to the smallest declaration and each constructor that holds it."),
    Stage("supers-expansion", Flow.AFFECTED, "Supers expansion", f"{CONTROL}/PublicAffectedSupers.kt", "AffectedSupersWalk",
          "AffectedTarget", "Adds the super members of overrides and Java members as targets."),
    Stage("use-classification", Flow.AFFECTED, "Use collection and classification", f"{CONTROL}/PublicSites.kt", "SitesCollector",
          "AffectedUses", "Collects references and splits them into in-diff, production and test uses."),
    Stage("removal-check", Flow.AFFECTED, "Removed declaration check", f"{CONTROL}/PublicAffectedRemovals.kt", "affectedRemovals",
          "AffectedRemovedList", "Compares base and current declarations and finds errors where a removed name is still spelled."),
)

EDGES = (
    # Shared transport.
    Edge("control-dispatch", "coordinator-invocation", Flow.SHARED, "invocationRequest"),
    Edge("coordinator-invocation", "cli-lowering", Flow.SHARED, "AdmittedPublicInvocation"),
    Edge("cli-lowering", "tool-admission", Flow.SHARED, "CliEnvelope"),
    Edge("tool-admission", "canonical-protocol", Flow.SHARED, "QueryRunRequest.Run"),
    Edge("plan-compiler", "query-service", Flow.SHARED, "AdmittedQueryPlan"),
    Edge("completion-proof", "public-reply", Flow.SHARED, "QueryPublishedPage"),
    # Value impact investigation.
    Edge("recipe-impact", "control-dispatch", Flow.VALUE, "report impact --ref REF --seed N"),
    Edge("cli-lowering", "impact-report", Flow.VALUE, "PublicCliCommand.Impact"),
    Edge("impact-report", "tool-admission", Flow.VALUE, "nested callers query, then nested impact query"),
    Edge("canonical-protocol", "seed-issuance", Flow.VALUE, "callers rows"),
    Edge("seed-issuance", "impact-report", Flow.VALUE, "QueryImpactProducerDocument"),
    Edge("canonical-protocol", "impact-admission", Flow.VALUE, "QueryImpactSourceDocument"),
    Edge("impact-admission", "producer-seed", Flow.VALUE, "ValueProducerSeedRequest"),
    Edge("producer-seed", "impact-admission", Flow.VALUE, "ValueProducerSeedRead"),
    Edge("impact-admission", "plan-compiler", Flow.VALUE, "QueryImpactSource"),
    Edge("query-service", "route-exploration", Flow.VALUE, "ImpactExplore(QueryImpactRoute)"),
    Edge("route-exploration", "value-flow-read", Flow.VALUE, "ValueFlowRequest"),
    Edge("value-flow-read", "route-extension", Flow.VALUE, "ValueFlowRead.Observed"),
    Edge("route-extension", "route-exploration", Flow.VALUE, "QueryImpactRoute per transfer"),
    Edge("route-extension", "impact-ledger", Flow.VALUE, "QueryImpactPath"),
    Edge("impact-ledger", "completion-proof", Flow.VALUE, "QueryRows.ValuePaths"),
    Edge("completion-proof", "path-projection", Flow.VALUE, "QueryRunResult"),
    Edge("path-projection", "public-reply", Flow.VALUE, "ImpactPathDocument"),
    Edge("public-reply", "impact-report", Flow.VALUE, "nested value-path and findings pages"),
    Edge("impact-report", "recipe-impact", Flow.VALUE, "ImpactOutcome: report and exit status"),
    # Affected-use trace.
    Edge("recipe-collect", "control-dispatch", Flow.AFFECTED, "query --ref --then=trace --retain"),
    Edge("canonical-protocol", "plan-compiler", Flow.AFFECTED, "QueryPlanSyntax"),
    Edge("query-service", "trace-fanout", Flow.AFFECTED, "PipelineTask.Symbol(Trace)"),
    Edge("trace-fanout", "relation-read", Flow.AFFECTED, "RelationRequest per meaning"),
    Edge("relation-read", "k2-relation-search", Flow.AFFECTED, "RelationRequest"),
    Edge("k2-relation-search", "relation-read", Flow.AFFECTED, "RelationCompilation"),
    Edge("relation-read", "query-service", Flow.AFFECTED, "RelationReadResult: next phase tasks"),
    Edge("query-service", "completion-proof", Flow.AFFECTED, "QueryExecutionResult"),
    Edge("public-reply", "recipe-collect", Flow.AFFECTED, "pages, then result read settles the completeness"),
    # Affected uses of a diff.
    Edge("recipe-affected", "control-dispatch", Flow.AFFECTED, "report affected --base REV"),
    Edge("cli-lowering", "affected-report", Flow.AFFECTED, "PublicCliCommand.Affected"),
    Edge("affected-report", "diff-read", Flow.AFFECTED, "base revision"),
    Edge("diff-read", "declaration-mapping", Flow.AFFECTED, "AffectedRange"),
    Edge("declaration-mapping", "tool-admission", Flow.AFFECTED, "nested query --all --in FILE"),
    Edge("declaration-mapping", "supers-expansion", Flow.AFFECTED, "AffectedTarget"),
    Edge("supers-expansion", "tool-admission", Flow.AFFECTED, "nested query --relation supers"),
    Edge("supers-expansion", "use-classification", Flow.AFFECTED, "AffectedTarget"),
    Edge("use-classification", "tool-admission", Flow.AFFECTED, "nested query --relation references"),
    Edge("use-classification", "affected-report", Flow.AFFECTED, "AffectedUses"),
    Edge("diff-read", "removal-check", Flow.AFFECTED, "AffectedDiff"),
    Edge("removal-check", "affected-report", Flow.AFFECTED, "AffectedRemovedList"),
    Edge("affected-report", "public-reply", Flow.AFFECTED, "AffectedReport"),
)

OUTCOMES = (
    Outcome("tool-input-failure", Flow.SHARED, "Rejected input", f"{COORDINATOR}/query/PublicToolContract.kt",
            "PublicToolInputFailure", Shape.SEALED, "tool-admission", "The request fails the tool schema or a parameter rule."),
    Outcome("plan-admission-failure", Flow.SHARED, "Rejected plan", f"{QUERY_CONTRACT}/QueryPlan.kt", "QueryPlanAdmissionFailure",
            Shape.SEALED, "plan-compiler", "The plan cannot be typed."),
    Outcome("completion-failure", Flow.SHARED, "Completion unproven", f"{QUERY_PROTOCOL}/QueryCompletionFailure.kt",
            "QueryCompletionFailure", Shape.SEALED, "completion-proof",
            "The answer is at most partial: it names what is missing and never claims absence."),
    Outcome("seed-unavailable", Flow.VALUE, "No producer seed", f"{PROTOCOL_CONTRACT}/QueryOccurrenceProducerDocument.kt",
            "QueryProducerSeedUnavailableDocument", Shape.ENUM, "seed-issuance", "The callers row has no seedable producer."),
    Outcome("impact-outcome", Flow.VALUE, "Impact report outcome", f"{CONTROL}/PublicImpact.kt", "ImpactOutcome", Shape.SEALED,
            "impact-report", "How one impact command ends: every path proven, a partial run with its stops counted, or a refusal."),
    Outcome("impact-source-failure", Flow.VALUE, "Rejected impact source", f"{PROTOCOL_CONTRACT}/QueryImpactSourceDocument.kt",
            "QueryImpactSourceFailureCode", Shape.ENUM, "impact-admission", "The seed is stale, out of bounds or does not match its anchor."),
    Outcome("seed-rejection", Flow.VALUE, "Seed not proved", f"{RELATION_CONTRACT}/ValueProducerSeed.kt", "ValueProducerSeedRejection",
            Shape.ENUM, "producer-seed", "K2 cannot prove the producer invocation."),
    Outcome("unsupported-step", Flow.VALUE, "Unresolved step cause", f"{RELATION_CONTRACT}/ValueFlow.kt", "ValueFlowUnsupportedCause",
            Shape.ENUM, "value-flow-read", "Why a step is an obligation and not a transfer. The path stops here and names it."),
    Outcome("impact-terminal", Flow.VALUE, "Path terminal", f"{QUERY_CONTRACT}/QueryImpactPath.kt", "QueryImpactTerminal",
            Shape.SEALED, "route-extension", "Where one value path ends: a consumer, a modeled terminal, the domain end or an unresolved stop."),
    Outcome("impact-closure", Flow.VALUE, "Investigation closure", f"{QUERY_CONTRACT}/QueryImpactLedger.kt", "QueryImpactClosure",
            Shape.SEALED, "impact-ledger", "Discharged, or unresolved with the obligations still required."),
    Outcome("relation-rejection", Flow.AFFECTED, "Rejected relation read", f"{RELATION_CONTRACT}/RelationOperations.kt",
            "RelationReadRejection", Shape.ENUM, "relation-read", "The read is stale, out of scope, ambiguous or failed in the compiler."),
    Outcome("affected-refusal", Flow.AFFECTED, "Affected refusal", f"{CONTROL}/PublicAffectedDocuments.kt", "AffectedRefusalReason",
            Shape.ENUM, "diff-read", "A hard stop: git, the base or the diff cannot be read."),
    Outcome("affected-reason", Flow.AFFECTED, "Incomplete report reason", f"{CONTROL}/PublicAffected.kt", "AffectedReason",
            Shape.SEALED, "affected-report", "Each reason marks the report incomplete without hiding the uses it found."),
    Outcome("uses-cause", Flow.AFFECTED, "Incomplete uses cause", f"{CONTROL}/PublicAffectedCauses.kt", "AffectedUsesCause",
            Shape.SEALED, "use-classification", "Why the listed uses of one declaration are a minimum, not every use."),
)
