// Code generated from the Kotlin serializers by GoContracts.kt. DO NOT EDIT.
// Regenerate with `mise run generated --write go-contracts`.

// Package wire holds each JSON shape that Go shares with the JVM.
// The Kotlin declaration documents its fields.
package wire

const (
	PublicFrontendCatalogSchemaVersion = 2
	PublicInvocationProtocolVersion    = 1
	InstallationManifestSchemaVersion  = 3
	BaselineSchemaVersion              = 1
	RuntimeContentTimeSeconds          = 946684800
	LibraryContentTimeDigits           = 7
)

const (
	VariableBaseline       = "KAST_BASELINE"
	VariableBaselineMode   = "KAST_BASELINE_MODE"
	VariableBaselineHost   = "KAST_BASELINE_HOST"
	VariableBaselineUser   = "KAST_BASELINE_USER"
	VariableBaselineToken  = "KAST_BASELINE_TOKEN"
	VariableHostMaxHeapMib = "KAST_HOST_MAX_HEAP_MIB"
)

type PublicFrontendCatalogDocument struct {
	SchemaVersion         int                       `json:"schemaVersion"`
	InvocationProtocol    int                       `json:"invocationProtocol"`
	Socket                string                    `json:"socket"`
	SocketAlias           PublicFrontendSocketAlias `json:"socketAlias"`
	HandshakeMilliseconds Milliseconds              `json:"handshakeMilliseconds"`
	PublicNamespaces      []string                  `json:"publicNamespaces"`
	Control               PublicFrontendControl     `json:"control"`
	Exits                 map[string]int            `json:"exits"`
	Help                  []PublicFrontendHelp      `json:"help"`
}

type PublicFrontendCatalogDocumentVersions struct {
	SchemaVersion      int `json:"schemaVersion"`
	InvocationProtocol int `json:"invocationProtocol"`
}

type PublicFrontendCatalogDocumentEntry struct {
	Control PublicFrontendControl `json:"control"`
}

type PublicFrontendSocketAlias struct {
	MaximumPathBytes int    `json:"maximumPathBytes"`
	Directory        string `json:"directory"`
	Prefix           string `json:"prefix"`
	DigestCharacters int    `json:"digestCharacters"`
}

type Milliseconds int64

type PublicFrontendControl struct {
	MainClass       string            `json:"mainClass"`
	ClassPath       []string          `json:"classPath"`
	JavaHomes       map[string]string `json:"javaHomes"`
	SharedArchive   string            `json:"sharedArchive"`
	ArchiveTraining []string          `json:"archiveTraining"`
	RootHelp        map[string]string `json:"rootHelp"`
}

type PublicFrontendHelp struct {
	Arguments []string `json:"arguments"`
	Text      string   `json:"text"`
}

type InstallationManifest struct {
	SchemaVersion      int              `json:"schemaVersion"`
	SemanticVersion    string           `json:"semanticVersion"`
	InstallationRoot   string           `json:"installationRoot"`
	PayloadIdentity    string           `json:"payloadIdentity"`
	ControlSha256      string           `json:"controlSha256"`
	HostedPluginSha256 *string          `json:"hostedPluginSha256,omitempty"`
	CodexHome          string           `json:"codexHome"`
	Configuration      string           `json:"configuration"`
	WorkspaceRegistry  string           `json:"workspaceRegistry"`
	StateRoot          string           `json:"stateRoot"`
	ExternalAnchors    []ExternalAnchor `json:"externalAnchors"`
	PayloadFiles       []PayloadFile    `json:"payloadFiles"`
	Retention          *Retention       `json:"retention,omitempty"`
}

type InstallationManifestSemanticVersion string

type InstallationManifestInstallationRoot string

type InstallationManifestPayloadIdentity string

type InstallationManifestControlSha256 string

type InstallationManifestCodexHome string

type InstallationManifestConfiguration string

type InstallationManifestWorkspaceRegistry string

type InstallationManifestStateRoot string

// NewInstallationManifest takes each field that a reader requires.
func NewInstallationManifest(
	schemaVersion int,
	semanticVersion InstallationManifestSemanticVersion,
	installationRoot InstallationManifestInstallationRoot,
	payloadIdentity InstallationManifestPayloadIdentity,
	controlSha256 InstallationManifestControlSha256,
	codexHome InstallationManifestCodexHome,
	configuration InstallationManifestConfiguration,
	workspaceRegistry InstallationManifestWorkspaceRegistry,
	stateRoot InstallationManifestStateRoot,
	externalAnchors []ExternalAnchor,
	payloadFiles []PayloadFile,
) InstallationManifest {
	return InstallationManifest{
		SchemaVersion:     schemaVersion,
		SemanticVersion:   string(semanticVersion),
		InstallationRoot:  string(installationRoot),
		PayloadIdentity:   string(payloadIdentity),
		ControlSha256:     string(controlSha256),
		CodexHome:         string(codexHome),
		Configuration:     string(configuration),
		WorkspaceRegistry: string(workspaceRegistry),
		StateRoot:         string(stateRoot),
		ExternalAnchors:   externalAnchors,
		PayloadFiles:      payloadFiles,
	}
}

type InstallationManifestPayload struct {
	SchemaVersion    int           `json:"schemaVersion"`
	InstallationRoot string        `json:"installationRoot"`
	PayloadFiles     []PayloadFile `json:"payloadFiles"`
}

type ExternalAnchor struct {
	Kind                      string  `json:"kind"`
	Path                      string  `json:"path"`
	ExpectedLinkTarget        *string `json:"expectedLinkTarget,omitempty"`
	RequiresCurrentTarget     *string `json:"requiresCurrentTarget,omitempty"`
	ExpectedExecutable        *string `json:"expectedExecutable,omitempty"`
	ExpectedLabel             *string `json:"expectedLabel,omitempty"`
	IdentityReceipt           *string `json:"identityReceipt,omitempty"`
	ExpectedPhysicalDirectory *string `json:"expectedPhysicalDirectory,omitempty"`
	Ownership                 *string `json:"ownership,omitempty"`
}

type ExternalAnchorKind string

type ExternalAnchorPath string

// NewExternalAnchor takes each field that a reader requires.
func NewExternalAnchor(
	kind ExternalAnchorKind,
	path ExternalAnchorPath,
) ExternalAnchor {
	return ExternalAnchor{
		Kind: string(kind),
		Path: string(path),
	}
}

type PayloadFile struct {
	Path   string `json:"path"`
	Sha256 string `json:"sha256"`
	Mode   int    `json:"mode"`
}

type PayloadFilePath string

type PayloadFileSha256 string

// NewPayloadFile takes each field that a reader requires.
func NewPayloadFile(
	path PayloadFilePath,
	sha256 PayloadFileSha256,
	mode int,
) PayloadFile {
	return PayloadFile{
		Path:   string(path),
		Sha256: string(sha256),
		Mode:   mode,
	}
}

type Retention struct {
	Payload         *string `json:"payload,omitempty"`
	Config          *string `json:"config,omitempty"`
	State           *string `json:"state,omitempty"`
	ExternalAnchors *string `json:"externalAnchors,omitempty"`
}

type CommandRecord struct {
	Kind           string   `json:"kind"`
	At             string   `json:"at"`
	DurationMillis int64    `json:"durationMillis"`
	Build          string   `json:"build"`
	Directory      string   `json:"directory"`
	Arguments      []string `json:"arguments"`
	Status         int      `json:"status"`
}

type CommandRecordKind string

type CommandRecordAt string

type CommandRecordBuild string

type CommandRecordDirectory string

// NewCommandRecord takes each field that a reader requires.
func NewCommandRecord(
	kind CommandRecordKind,
	at CommandRecordAt,
	durationMillis int64,
	build CommandRecordBuild,
	directory CommandRecordDirectory,
	arguments []string,
	status int,
) CommandRecord {
	return CommandRecord{
		Kind:           string(kind),
		At:             string(at),
		DurationMillis: durationMillis,
		Build:          string(build),
		Directory:      string(directory),
		Arguments:      arguments,
		Status:         status,
	}
}

type BaselineWorkspace struct {
	SchemaVersion int              `json:"schemaVersion"`
	Root          string           `json:"root"`
	Platform      string           `json:"platform"`
	StoreRoot     string           `json:"storeRoot"`
	GradleHome    string           `json:"gradleHome"`
	GradleVersion string           `json:"gradleVersion"`
	JavaHome      string           `json:"javaHome"`
	Machine       string           `json:"machine"`
	Prepared      bool             `json:"prepared"`
	SeededFrom    string           `json:"seededFrom"`
	Seedable      bool             `json:"seedable"`
	Settings      BaselineSettings `json:"settings"`
}

type BaselineSettings struct {
	Baseline         string            `json:"baseline"`
	Trust            BaselineTrust     `json:"trust"`
	Prepare          []string          `json:"prepare"`
	Generate         []string          `json:"generate"`
	Readiness        BaselineReadiness `json:"readiness"`
	HostHeapMib      int               `json:"hostHeapMib"`
	GradleModel      bool              `json:"gradleModel"`
	GradleBuildCache bool              `json:"gradleBuildCache"`
}

type BaselineTrust string

const (
	BaselineTrustDigestPin BaselineTrust = "digest-pin"
	BaselineTrustRegistry  BaselineTrust = "registry"
)

type BaselineReadiness struct {
	Name string `json:"name"`
	File string `json:"file"`
}

type BaselineAssessment struct {
	SchemaVersion int                       `json:"schemaVersion"`
	Outcome       BaselineAssessmentOutcome `json:"outcome"`
	Source        BaselineSource            `json:"source"`
	BuildInputs   BaselineBuildInputs       `json:"buildInputs"`
	GradleVersion string                    `json:"gradleVersion"`
	GradleModel   bool                      `json:"gradleModel"`
	Candidates    []BaselineCandidate       `json:"candidates"`
}

type BaselineAssessmentOutcome string

const (
	BaselineAssessmentOutcomeAssessed           BaselineAssessmentOutcome = "ASSESSED"
	BaselineAssessmentOutcomeUnsupportedVersion BaselineAssessmentOutcome = "UNSUPPORTED_VERSION"
	BaselineAssessmentOutcomeManifestInvalid    BaselineAssessmentOutcome = "MANIFEST_INVALID"
)

type BaselineSource struct {
	Repository string `json:"repository"`
	Revision   string `json:"revision"`
}

type BaselineBuildInputs string

const (
	BaselineBuildInputsCurrent BaselineBuildInputs = "CURRENT"
	BaselineBuildInputsChanged BaselineBuildInputs = "CHANGED"
	BaselineBuildInputsUnknown BaselineBuildInputs = "UNKNOWN"
)

type BaselineCandidate struct {
	Blob       BaselineBlob            `json:"blob"`
	Requires   []BaselineComponentKind `json:"requires"`
	Rejections []BaselineRejection     `json:"rejections"`
}

type BaselineBlob struct {
	Kind          BaselineComponentKind `json:"kind"`
	Digest        string                `json:"digest"`
	Bytes         int64                 `json:"bytes"`
	ExpandedBytes int64                 `json:"expandedBytes"`
	Entries       int64                 `json:"entries"`
	Content       string                `json:"content"`
}

type BaselineComponentKind string

const (
	BaselineComponentKindGradleDistribution  BaselineComponentKind = "GRADLE_DISTRIBUTION"
	BaselineComponentKindGradleModules       BaselineComponentKind = "GRADLE_MODULES"
	BaselineComponentKindGradleGeneratedJars BaselineComponentKind = "GRADLE_GENERATED_JARS"
	BaselineComponentKindGradleJdks          BaselineComponentKind = "GRADLE_JDKS"
	BaselineComponentKindGradleTransforms    BaselineComponentKind = "GRADLE_TRANSFORMS"
	BaselineComponentKindGradleBuildCache    BaselineComponentKind = "GRADLE_BUILD_CACHE"
	BaselineComponentKindWorkspaceIndex      BaselineComponentKind = "WORKSPACE_INDEX"
)

type BaselineRejection struct {
	Reason   BaselineMismatch `json:"reason"`
	Baseline string           `json:"baseline"`
	Local    string           `json:"local"`
}

type BaselineMismatch string

const (
	BaselineMismatchPlatform           BaselineMismatch = "PLATFORM"
	BaselineMismatchIdeDistribution    BaselineMismatch = "IDE_DISTRIBUTION"
	BaselineMismatchIndexFormat        BaselineMismatch = "INDEX_FORMAT"
	BaselineMismatchStoreRoot          BaselineMismatch = "STORE_ROOT"
	BaselineMismatchGradleHome         BaselineMismatch = "GRADLE_HOME"
	BaselineMismatchGradleDistribution BaselineMismatch = "GRADLE_DISTRIBUTION"
	BaselineMismatchGradleVersion      BaselineMismatch = "GRADLE_VERSION"
	BaselineMismatchTargetOccupied     BaselineMismatch = "TARGET_OCCUPIED"
	BaselineMismatchWorkspaceExists    BaselineMismatch = "WORKSPACE_EXISTS"
	BaselineMismatchSnapshotOccupied   BaselineMismatch = "SNAPSHOT_OCCUPIED"
	BaselineMismatchRequirementUnmet   BaselineMismatch = "REQUIREMENT_UNMET"
)

type BaselineImport struct {
	SchemaVersion int                   `json:"schemaVersion"`
	Outcome       BaselineImportOutcome `json:"outcome"`
	Donor         string                `json:"donor"`
	Detail        string                `json:"detail"`
}

type BaselineImportOutcome string

const (
	BaselineImportOutcomeInstalled BaselineImportOutcome = "INSTALLED"
	BaselineImportOutcomeBusy      BaselineImportOutcome = "BUSY"
	BaselineImportOutcomeDisplaced BaselineImportOutcome = "DISPLACED"
	BaselineImportOutcomeRejected  BaselineImportOutcome = "REJECTED"
)

type BaselineIndexing struct {
	SchemaVersion   int                  `json:"schemaVersion"`
	Scans           int                  `json:"scans"`
	Unread          int                  `json:"unread"`
	Library         BaselineScan         `json:"library"`
	CheckoutLibrary BaselineScan         `json:"checkoutLibrary"`
	Jdk             BaselineScan         `json:"jdk"`
	Queued          []string             `json:"queued"`
	Unknown         []string             `json:"unknown"`
	Obstacles       []BaselineObstacle   `json:"obstacles"`
	ModelReuse      []ManagedImportReuse `json:"modelReuse"`
	Uncompared      []string             `json:"uncompared"`
}

type BaselineScan struct {
	Providers int   `json:"providers"`
	Scanned   int64 `json:"scanned"`
	Queued    int64 `json:"queued"`
}

type BaselineObstacle string

const (
	BaselineObstacleKotlinNative BaselineObstacle = "KOTLIN_NATIVE"
)

type ManagedImportReuse string

const (
	ManagedImportReuseCurrent                   ManagedImportReuse = "CURRENT"
	ManagedImportReuseNoImportedModel           ManagedImportReuse = "NO_IMPORTED_MODEL"
	ManagedImportReuseRootBuildMissing          ManagedImportReuse = "ROOT_BUILD_MISSING"
	ManagedImportReuseImportIdentityChanged     ManagedImportReuse = "IMPORT_IDENTITY_CHANGED"
	ManagedImportReuseTrackerUnavailable        ManagedImportReuse = "TRACKER_UNAVAILABLE"
	ManagedImportReuseInputsUnavailable         ManagedImportReuse = "INPUTS_UNAVAILABLE"
	ManagedImportReuseGradleHomeFileUnavailable ManagedImportReuse = "GRADLE_HOME_FILE_UNAVAILABLE"
	ManagedImportReuseDirty                     ManagedImportReuse = "DIRTY"
	ManagedImportReuseInputsChanged             ManagedImportReuse = "INPUTS_CHANGED"
	ManagedImportReuseBuildLogicChanged         ManagedImportReuse = "BUILD_LOGIC_CHANGED"
	ManagedImportReuseCheckoutNotRecorded       ManagedImportReuse = "CHECKOUT_NOT_RECORDED"
	ManagedImportReuseArchivedCheckoutUnknown   ManagedImportReuse = "ARCHIVED_CHECKOUT_UNKNOWN"
	ManagedImportReuseArchivedCheckoutDiffers   ManagedImportReuse = "ARCHIVED_CHECKOUT_DIFFERS"
	ManagedImportReuseGeneratedSourcesAbsent    ManagedImportReuse = "GENERATED_SOURCES_ABSENT"
	ManagedImportReuseArchivedLibrariesUnfit    ManagedImportReuse = "ARCHIVED_LIBRARIES_UNFIT"
	ManagedImportReuseCachedLibraryUnavailable  ManagedImportReuse = "CACHED_LIBRARY_UNAVAILABLE"
	ManagedImportReuseModuleJdkUnresolved       ManagedImportReuse = "MODULE_JDK_UNRESOLVED"
	ManagedImportReuseSourceRootUnimported      ManagedImportReuse = "SOURCE_ROOT_UNIMPORTED"
	ManagedImportReuseSourceRootsUnobserved     ManagedImportReuse = "SOURCE_ROOTS_UNOBSERVED"
)

type BaselineVacancy struct {
	SchemaVersion int            `json:"schemaVersion"`
	Users         []BaselineUser `json:"users"`
}

type BaselineUser struct {
	Kind    BaselineUserKind `json:"kind"`
	Project string           `json:"project"`
	Detail  string           `json:"detail"`
}

type BaselineUserKind string

const (
	BaselineUserKindHost         BaselineUserKind = "HOST"
	BaselineUserKindGradleDaemon BaselineUserKind = "GRADLE_DAEMON"
)

type BaselineRetirement struct {
	SchemaVersion int                       `json:"schemaVersion"`
	Outcome       BaselineRetirementOutcome `json:"outcome"`
	Detail        string                    `json:"detail"`
}

type BaselineRetirementOutcome string

const (
	BaselineRetirementOutcomeRetired BaselineRetirementOutcome = "RETIRED"
	BaselineRetirementOutcomeBusy    BaselineRetirementOutcome = "BUSY"
)

type BaselineProduction struct {
	SchemaVersion int            `json:"schemaVersion"`
	Source        BaselineSource `json:"source"`
	Blobs         []BaselineBlob `json:"blobs"`
	Index         string         `json:"index"`
}

type BaselineProductionIndex string

// NewBaselineProduction takes each field that a reader requires.
func NewBaselineProduction(
	schemaVersion int,
	source BaselineSource,
	blobs []BaselineBlob,
	index BaselineProductionIndex,
) BaselineProduction {
	return BaselineProduction{
		SchemaVersion: schemaVersion,
		Source:        source,
		Blobs:         blobs,
		Index:         string(index),
	}
}

type BaselineSourceRepository string

type BaselineSourceRevision string

// NewBaselineSource takes each field that a reader requires.
func NewBaselineSource(
	repository BaselineSourceRepository,
	revision BaselineSourceRevision,
) BaselineSource {
	return BaselineSource{
		Repository: string(repository),
		Revision:   string(revision),
	}
}

type BaselineBlobDigest string

type BaselineBlobContent string

// NewBaselineBlob takes each field that a reader requires.
func NewBaselineBlob(
	kind BaselineComponentKind,
	digest BaselineBlobDigest,
	bytes int64,
	expandedBytes int64,
	entries int64,
	content BaselineBlobContent,
) BaselineBlob {
	return BaselineBlob{
		Kind:          kind,
		Digest:        string(digest),
		Bytes:         bytes,
		ExpandedBytes: expandedBytes,
		Entries:       entries,
		Content:       string(content),
	}
}

type BaselineProduced struct {
	SchemaVersion int            `json:"schemaVersion"`
	Reference     string         `json:"reference"`
	Digest        string         `json:"digest"`
	Source        BaselineSource `json:"source"`
	Blobs         []BaselineBlob `json:"blobs"`
}

type BaselineProducedReference string

type BaselineProducedDigest string

// NewBaselineProduced takes each field that a reader requires.
func NewBaselineProduced(
	schemaVersion int,
	reference BaselineProducedReference,
	digest BaselineProducedDigest,
	source BaselineSource,
	blobs []BaselineBlob,
) BaselineProduced {
	return BaselineProduced{
		SchemaVersion: schemaVersion,
		Reference:     string(reference),
		Digest:        string(digest),
		Source:        source,
		Blobs:         blobs,
	}
}

type BaselinePreparation struct {
	SchemaVersion int              `json:"schemaVersion"`
	Plan          BaselinePlan     `json:"plan"`
	Index         BaselineIndexUse `json:"index"`
	GradleHome    string           `json:"gradleHome"`
	JavaHome      string           `json:"javaHome"`
}

type BaselinePreparationGradleHome string

type BaselinePreparationJavaHome string

// NewBaselinePreparation takes each field that a reader requires.
func NewBaselinePreparation(
	schemaVersion int,
	plan BaselinePlan,
	index BaselineIndexUse,
	gradleHome BaselinePreparationGradleHome,
	javaHome BaselinePreparationJavaHome,
) BaselinePreparation {
	return BaselinePreparation{
		SchemaVersion: schemaVersion,
		Plan:          plan,
		Index:         index,
		GradleHome:    string(gradleHome),
		JavaHome:      string(javaHome),
	}
}

type BaselinePlan struct {
	SchemaVersion int                  `json:"schemaVersion"`
	Mode          BaselineMode         `json:"mode"`
	Reference     string               `json:"reference"`
	Decision      BaselineDecision     `json:"decision"`
	Observation   BaselineObservation  `json:"observation"`
	Detail        string               `json:"detail"`
	TransferBytes int64                `json:"transferBytes"`
	Digest        *string              `json:"digest,omitempty"`
	Source        *BaselineSource      `json:"source,omitempty"`
	BuildInputs   *BaselineBuildInputs `json:"buildInputs,omitempty"`
	GradleModel   *bool                `json:"gradleModel,omitempty"`
	Change        *BaselineChange      `json:"change,omitempty"`
	Candidates    []BaselineCandidate  `json:"candidates"`
}

type BaselinePlanReference string

type BaselinePlanDetail string

// NewBaselinePlan takes each field that a reader requires.
func NewBaselinePlan(
	schemaVersion int,
	mode BaselineMode,
	reference BaselinePlanReference,
	decision BaselineDecision,
	observation BaselineObservation,
	detail BaselinePlanDetail,
	transferBytes int64,
	candidates []BaselineCandidate,
) BaselinePlan {
	return BaselinePlan{
		SchemaVersion: schemaVersion,
		Mode:          mode,
		Reference:     string(reference),
		Decision:      decision,
		Observation:   observation,
		Detail:        string(detail),
		TransferBytes: transferBytes,
		Candidates:    candidates,
	}
}

type BaselineMode string

const (
	BaselineModeAuto     BaselineMode = "auto"
	BaselineModeRequired BaselineMode = "required"
	BaselineModeOff      BaselineMode = "off"
)

type BaselineDecision string

const (
	BaselineDecisionRestore BaselineDecision = "RESTORE"
	BaselineDecisionReplace BaselineDecision = "REPLACE"
	BaselineDecisionReuse   BaselineDecision = "REUSE"
	BaselineDecisionKeep    BaselineDecision = "KEEP"
	BaselineDecisionCold    BaselineDecision = "COLD"
	BaselineDecisionRefuse  BaselineDecision = "REFUSE"
)

type BaselineObservation string

const (
	BaselineObservationCompatible         BaselineObservation = "COMPATIBLE"
	BaselineObservationPartlyCompatible   BaselineObservation = "PARTLY_COMPATIBLE"
	BaselineObservationIncompatible       BaselineObservation = "INCOMPATIBLE"
	BaselineObservationAlreadyRestored    BaselineObservation = "ALREADY_RESTORED"
	BaselineObservationDisabled           BaselineObservation = "DISABLED"
	BaselineObservationNotConfigured      BaselineObservation = "NOT_CONFIGURED"
	BaselineObservationUnreachable        BaselineObservation = "UNREACHABLE"
	BaselineObservationNotFound           BaselineObservation = "NOT_FOUND"
	BaselineObservationAccessDenied       BaselineObservation = "ACCESS_DENIED"
	BaselineObservationLayoutAbsent       BaselineObservation = "LAYOUT_ABSENT"
	BaselineObservationUnsupportedVersion BaselineObservation = "UNSUPPORTED_VERSION"
	BaselineObservationUnpinned           BaselineObservation = "UNPINNED"
	BaselineObservationDigestMismatch     BaselineObservation = "DIGEST_MISMATCH"
	BaselineObservationManifestInvalid    BaselineObservation = "MANIFEST_INVALID"
	BaselineObservationIndexRejected      BaselineObservation = "INDEX_REJECTED"
	BaselineObservationStorageUnavailable BaselineObservation = "STORAGE_UNAVAILABLE"
	BaselineObservationAnotherRestored    BaselineObservation = "ANOTHER_RESTORED"
	BaselineObservationUnknownFiles       BaselineObservation = "UNKNOWN_FILES"
	BaselineObservationInUse              BaselineObservation = "IN_USE"
)

type BaselineChange struct {
	Held      string                  `json:"held"`
	Stays     []BaselineComponentKind `json:"stays"`
	Kept      BaselineTally           `json:"kept"`
	Discarded BaselineTally           `json:"discarded"`
	Unknown   BaselineUnknownFiles    `json:"unknown"`
	Users     []BaselineUser          `json:"users"`
}

type BaselineChangeHeld string

// NewBaselineChange takes each field that a reader requires.
func NewBaselineChange(
	held BaselineChangeHeld,
	stays []BaselineComponentKind,
	kept BaselineTally,
	discarded BaselineTally,
	unknown BaselineUnknownFiles,
	users []BaselineUser,
) BaselineChange {
	return BaselineChange{
		Held:      string(held),
		Stays:     stays,
		Kept:      kept,
		Discarded: discarded,
		Unknown:   unknown,
		Users:     users,
	}
}

type BaselineTally struct {
	Entries int64 `json:"entries"`
	Bytes   int64 `json:"bytes"`
}

// NewBaselineTally takes each field that a reader requires.
func NewBaselineTally(
	entries int64,
	bytes int64,
) BaselineTally {
	return BaselineTally{
		Entries: entries,
		Bytes:   bytes,
	}
}

type BaselineUnknownFiles struct {
	Total int64                 `json:"total"`
	Paths []BaselineUnknownPath `json:"paths"`
}

// NewBaselineUnknownFiles takes each field that a reader requires.
func NewBaselineUnknownFiles(
	total int64,
	paths []BaselineUnknownPath,
) BaselineUnknownFiles {
	return BaselineUnknownFiles{
		Total: total,
		Paths: paths,
	}
}

type BaselineUnknownPath struct {
	Path   string `json:"path"`
	Reason string `json:"reason"`
}

type BaselineUnknownPathPath string

type BaselineUnknownPathReason string

// NewBaselineUnknownPath takes each field that a reader requires.
func NewBaselineUnknownPath(
	path BaselineUnknownPathPath,
	reason BaselineUnknownPathReason,
) BaselineUnknownPath {
	return BaselineUnknownPath{
		Path:   string(path),
		Reason: string(reason),
	}
}

type BaselineUserProject string

type BaselineUserDetail string

// NewBaselineUser takes each field that a reader requires.
func NewBaselineUser(
	kind BaselineUserKind,
	project BaselineUserProject,
	detail BaselineUserDetail,
) BaselineUser {
	return BaselineUser{
		Kind:    kind,
		Project: string(project),
		Detail:  string(detail),
	}
}

// NewBaselineCandidate takes each field that a reader requires.
func NewBaselineCandidate(
	blob BaselineBlob,
	requires []BaselineComponentKind,
	rejections []BaselineRejection,
) BaselineCandidate {
	return BaselineCandidate{
		Blob:       blob,
		Requires:   requires,
		Rejections: rejections,
	}
}

type BaselineRejectionBaseline string

type BaselineRejectionLocal string

// NewBaselineRejection takes each field that a reader requires.
func NewBaselineRejection(
	reason BaselineMismatch,
	baseline BaselineRejectionBaseline,
	local BaselineRejectionLocal,
) BaselineRejection {
	return BaselineRejection{
		Reason:   reason,
		Baseline: string(baseline),
		Local:    string(local),
	}
}

type BaselineIndexUse string

const (
	BaselineIndexUseUsed        BaselineIndexUse = "USED"
	BaselineIndexUseNotUsed     BaselineIndexUse = "NOT_USED"
	BaselineIndexUseNotRestored BaselineIndexUse = "NOT_RESTORED"
)

type BaselineJournal struct {
	SchemaVersion int                    `json:"schemaVersion"`
	Workspace     string                 `json:"workspace"`
	Staging       string                 `json:"staging"`
	Index         []BaselineMove         `json:"index"`
	Moves         []BaselineMove         `json:"moves"`
	Receipt       BaselineReceipt        `json:"receipt"`
	Action        *BaselineJournalAction `json:"action,omitempty"`
	Retired       *string                `json:"retired,omitempty"`
	GradleVersion *string                `json:"gradleVersion,omitempty"`
	GradleHome    *string                `json:"gradleHome,omitempty"`
}

type BaselineJournalWorkspace string

type BaselineJournalStaging string

// NewBaselineJournal takes each field that a reader requires.
func NewBaselineJournal(
	schemaVersion int,
	workspace BaselineJournalWorkspace,
	staging BaselineJournalStaging,
	index []BaselineMove,
	moves []BaselineMove,
	receipt BaselineReceipt,
) BaselineJournal {
	return BaselineJournal{
		SchemaVersion: schemaVersion,
		Workspace:     string(workspace),
		Staging:       string(staging),
		Index:         index,
		Moves:         moves,
		Receipt:       receipt,
	}
}

type BaselineMove struct {
	Candidate BaselineCandidate `json:"candidate"`
	From      string            `json:"from"`
	To        string            `json:"to"`
}

type BaselineMoveFrom string

type BaselineMoveTo string

// NewBaselineMove takes each field that a reader requires.
func NewBaselineMove(
	candidate BaselineCandidate,
	from BaselineMoveFrom,
	to BaselineMoveTo,
) BaselineMove {
	return BaselineMove{
		Candidate: candidate,
		From:      string(from),
		To:        string(to),
	}
}

type BaselineReceipt struct {
	SchemaVersion int                 `json:"schemaVersion"`
	Id            string              `json:"id"`
	Reference     string              `json:"reference"`
	Digest        string              `json:"digest"`
	Source        BaselineSource      `json:"source"`
	Machine       string              `json:"machine"`
	Donor         string              `json:"donor"`
	Restored      []BaselineRestored  `json:"restored"`
	Rejected      []BaselineCandidate `json:"rejected"`
	Earlier       *[]BaselineRestored `json:"earlier,omitempty"`
}

type BaselineReceiptId string

type BaselineReceiptReference string

type BaselineReceiptDigest string

type BaselineReceiptMachine string

type BaselineReceiptDonor string

// NewBaselineReceipt takes each field that a reader requires.
func NewBaselineReceipt(
	schemaVersion int,
	id BaselineReceiptId,
	reference BaselineReceiptReference,
	digest BaselineReceiptDigest,
	source BaselineSource,
	machine BaselineReceiptMachine,
	donor BaselineReceiptDonor,
	restored []BaselineRestored,
	rejected []BaselineCandidate,
) BaselineReceipt {
	return BaselineReceipt{
		SchemaVersion: schemaVersion,
		Id:            string(id),
		Reference:     string(reference),
		Digest:        string(digest),
		Source:        source,
		Machine:       string(machine),
		Donor:         string(donor),
		Restored:      restored,
		Rejected:      rejected,
	}
}

type BaselineRestored struct {
	Blob   BaselineBlob `json:"blob"`
	Target string       `json:"target"`
}

type BaselineRestoredTarget string

// NewBaselineRestored takes each field that a reader requires.
func NewBaselineRestored(
	blob BaselineBlob,
	target BaselineRestoredTarget,
) BaselineRestored {
	return BaselineRestored{
		Blob:   blob,
		Target: string(target),
	}
}

type BaselineJournalAction string

const (
	BaselineJournalActionRestore BaselineJournalAction = "RESTORE"
	BaselineJournalActionReplace BaselineJournalAction = "REPLACE"
	BaselineJournalActionUndo    BaselineJournalAction = "UNDO"
)

type BaselinePolicy struct {
	SchemaVersion    int                `json:"schemaVersion"`
	Baseline         *string            `json:"baseline,omitempty"`
	Trust            *BaselineTrust     `json:"trust,omitempty"`
	Prepare          *[]string          `json:"prepare,omitempty"`
	Generate         *[]string          `json:"generate,omitempty"`
	Readiness        *BaselineReadiness `json:"readiness,omitempty"`
	HostHeapMib      *int               `json:"hostHeapMib,omitempty"`
	GradleModel      *bool              `json:"gradleModel,omitempty"`
	GradleBuildCache *bool              `json:"gradleBuildCache,omitempty"`
	Retain           *int               `json:"retain,omitempty"`
}

// NewBaselinePolicy takes each field that a reader requires.
func NewBaselinePolicy(
	schemaVersion int,
) BaselinePolicy {
	return BaselinePolicy{
		SchemaVersion: schemaVersion,
	}
}

type BaselineReadinessName string

type BaselineReadinessFile string

// NewBaselineReadiness takes each field that a reader requires.
func NewBaselineReadiness(
	name BaselineReadinessName,
	file BaselineReadinessFile,
) BaselineReadiness {
	return BaselineReadiness{
		Name: string(name),
		File: string(file),
	}
}

type OciManifest struct {
	SchemaVersion int             `json:"schemaVersion"`
	MediaType     string          `json:"mediaType"`
	ArtifactType  string          `json:"artifactType"`
	Config        OciDescriptor   `json:"config"`
	Layers        []OciDescriptor `json:"layers"`
}

type OciManifestMediaType string

type OciManifestArtifactType string

// NewOciManifest takes each field that a reader requires.
func NewOciManifest(
	schemaVersion int,
	mediaType OciManifestMediaType,
	artifactType OciManifestArtifactType,
	config OciDescriptor,
	layers []OciDescriptor,
) OciManifest {
	return OciManifest{
		SchemaVersion: schemaVersion,
		MediaType:     string(mediaType),
		ArtifactType:  string(artifactType),
		Config:        config,
		Layers:        layers,
	}
}

type OciDescriptor struct {
	MediaType   string             `json:"mediaType"`
	Digest      string             `json:"digest"`
	Size        int64              `json:"size"`
	Annotations *map[string]string `json:"annotations,omitempty"`
}

type OciDescriptorMediaType string

type OciDescriptorDigest string

// NewOciDescriptor takes each field that a reader requires.
func NewOciDescriptor(
	mediaType OciDescriptorMediaType,
	digest OciDescriptorDigest,
	size int64,
) OciDescriptor {
	return OciDescriptor{
		MediaType: string(mediaType),
		Digest:    string(digest),
		Size:      size,
	}
}

type OciIndex struct {
	SchemaVersion int             `json:"schemaVersion"`
	MediaType     string          `json:"mediaType"`
	Manifests     []OciDescriptor `json:"manifests"`
}

type OciIndexMediaType string

// NewOciIndex takes each field that a reader requires.
func NewOciIndex(
	schemaVersion int,
	mediaType OciIndexMediaType,
	manifests []OciDescriptor,
) OciIndex {
	return OciIndex{
		SchemaVersion: schemaVersion,
		MediaType:     string(mediaType),
		Manifests:     manifests,
	}
}

type OciLayout struct {
	ImageLayoutVersion string `json:"imageLayoutVersion"`
}

type OciLayoutImageLayoutVersion string

// NewOciLayout takes each field that a reader requires.
func NewOciLayout(
	imageLayoutVersion OciLayoutImageLayoutVersion,
) OciLayout {
	return OciLayout{
		ImageLayoutVersion: string(imageLayoutVersion),
	}
}

type RegistryToken struct {
	Token string `json:"token"`
}

type RegistryTokenToken string

// NewRegistryToken takes each field that a reader requires.
func NewRegistryToken(
	token RegistryTokenToken,
) RegistryToken {
	return RegistryToken{
		Token: string(token),
	}
}
