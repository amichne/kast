// Code generated from the Kotlin serializers by GoContracts.kt. DO NOT EDIT.
// Regenerate with `mise run generated --write go-contracts`.

// Package wire holds each JSON shape that Go shares with the JVM.
// The Kotlin declaration documents its fields.
package wire

const (
	PublicFrontendCatalogSchemaVersion = 2
	PublicInvocationProtocolVersion    = 1
	InstallationManifestSchemaVersion  = 3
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
