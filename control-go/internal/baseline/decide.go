package baseline

import "github.com/amichne/kast/frontend/internal/wire"

// decide is the one place where a mode and an observation become an effect. Every observation here precedes the first
// write. Only an absence or a mismatch can start cold: a digest or manifest that is wrong is a defect or an attack, so
// both modes that read a baseline refuse it.
func decide(mode wire.BaselineMode, observation wire.BaselineObservation) wire.BaselineDecision {
	switch observation {
	case wire.BaselineObservationCompatible:
		return wire.BaselineDecisionRestore
	case wire.BaselineObservationAlreadyRestored:
		return wire.BaselineDecisionReuse
	case wire.BaselineObservationPartlyCompatible:
		return automatic(mode, wire.BaselineDecisionRestore)
	case wire.BaselineObservationDisabled:
		return wire.BaselineDecisionCold
	case wire.BaselineObservationAnotherRestored, wire.BaselineObservationUnknownFiles, wire.BaselineObservationInUse:
		return automatic(mode, wire.BaselineDecisionKeep)
	case wire.BaselineObservationNotConfigured, wire.BaselineObservationIncompatible,
		wire.BaselineObservationUnreachable, wire.BaselineObservationNotFound, wire.BaselineObservationAccessDenied,
		wire.BaselineObservationLayoutAbsent, wire.BaselineObservationUnsupportedVersion:
		return automatic(mode, wire.BaselineDecisionCold)
	case wire.BaselineObservationUnpinned, wire.BaselineObservationDigestMismatch,
		wire.BaselineObservationManifestInvalid, wire.BaselineObservationIndexRejected,
		wire.BaselineObservationStorageUnavailable:
		return wire.BaselineDecisionRefuse
	}
	return wire.BaselineDecisionRefuse
}

// decideReplacement is decide for a machine that holds something in the place of the requested baseline. It changes
// everything or nothing, so every refusal keeps the old state, also one for damaged bytes.
func decideReplacement(mode wire.BaselineMode, observation wire.BaselineObservation) wire.BaselineDecision {
	switch observation {
	case wire.BaselineObservationCompatible:
		return wire.BaselineDecisionReplace
	case wire.BaselineObservationAlreadyRestored:
		return wire.BaselineDecisionReuse
	case wire.BaselineObservationDisabled, wire.BaselineObservationPartlyCompatible,
		wire.BaselineObservationAnotherRestored, wire.BaselineObservationUnknownFiles, wire.BaselineObservationInUse,
		wire.BaselineObservationNotConfigured, wire.BaselineObservationIncompatible,
		wire.BaselineObservationUnreachable, wire.BaselineObservationNotFound, wire.BaselineObservationAccessDenied,
		wire.BaselineObservationLayoutAbsent, wire.BaselineObservationUnsupportedVersion,
		wire.BaselineObservationUnpinned, wire.BaselineObservationDigestMismatch,
		wire.BaselineObservationManifestInvalid, wire.BaselineObservationIndexRejected,
		wire.BaselineObservationStorageUnavailable:
		return automatic(mode, wire.BaselineDecisionKeep)
	}
	return wire.BaselineDecisionRefuse
}

// automatic is what `auto` does where `required` refuses.
func automatic(mode wire.BaselineMode, decision wire.BaselineDecision) wire.BaselineDecision {
	if mode == wire.BaselineModeAuto {
		return decision
	}
	return wire.BaselineDecisionRefuse
}

// advice is the one next action that each refusal offers.
var advice = map[wire.BaselineObservation]string{
	wire.BaselineObservationPartlyCompatible: "Use `--baseline auto` to restore the components that fit.",
	wire.BaselineObservationIncompatible: "Use `--baseline auto` to prepare without a baseline, or publish one for this " +
		"machine.",
	wire.BaselineObservationNotConfigured: "Name a baseline with `--from`, or run `kast baseline init`.",
	wire.BaselineObservationUnreachable:   "Check the network connection, then run the same command again.",
	wire.BaselineObservationNotFound:      "Check the reference. A retention rule can also have removed it.",
	wire.BaselineObservationAccessDenied: "Set " + wire.VariableBaselineHost + " and " + wire.VariableBaselineToken +
		" for this command to read a private package. Kast never gives them to a command that it starts, such as an agent hook.",
	wire.BaselineObservationLayoutAbsent: "Publish a baseline for this platform.",
	wire.BaselineObservationUnsupportedVersion: "Install a Kast build that reads this version, or publish the baseline " +
		"again with this one.",
	wire.BaselineObservationUnpinned: "Add `@sha256:` and the digest to the reference. For a registry tag, you can " +
		"set \"trust\": \"registry\" in " + policyName + " instead.",
	wire.BaselineObservationDigestMismatch:  "Do not use this baseline. Its bytes are not those that the reference names.",
	wire.BaselineObservationManifestInvalid: "Do not use this baseline. Publish it again with `kast baseline produce`.",
	wire.BaselineObservationIndexRejected: "Do not use this baseline. Nothing of it remains here. " +
		"Use `--baseline off` to prepare without one.",
	wire.BaselineObservationStorageUnavailable: "Free some disk space, or correct the file system error. A start without " +
		"a baseline needs the same space.",
	wire.BaselineObservationAnotherRestored: "Run `kast workspace prepare --replace` to change to the requested baseline, " +
		"or use `--baseline auto` to keep what this machine holds.",
	wire.BaselineObservationUnknownFiles: "Move the named files out of the Gradle home, then run the same command again.",
	wire.BaselineObservationInUse: "Stop each named process, with `kast stop` or `./gradlew --stop` in its project, " +
		"then run the same command again.",
}
