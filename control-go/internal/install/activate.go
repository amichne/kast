package install

import (
	"bytes"
	"context"
	"crypto/rand"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json/v2"
	"errors"
	"fmt"
	"io"
	"io/fs"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"strings"
	"sync/atomic"
	"syscall"
	"time"
	"unicode"
)

// An activation replaces the installation in place. Every step before retirement only writes beside the management
// root, so an interruption there leaves the installed build untouched; the steps after it are short renames and
// receipts. Running the command again removes what an interrupted run left and finishes or undoes its switch.
const (
	retireTimeout = 5 * time.Minute
	fenceName     = "shutdown.json"
)

// maximumChildOutput bounds what this process reads of a child's standard output.
const maximumChildOutput = 64 << 10

// childEnd is how one child ended: its exit status, whether its timeout stopped it, and the start of its standard
// output.
type childEnd struct {
	status  int
	expired bool
	output  []byte
}

// runner runs one child to its end, or stops it after the timeout.
type runner func(ctx context.Context, command, environment []string, timeout time.Duration) (childEnd, error)

// runChild ends a child and everything it started when it outlives its timeout. A cancelled context does not end it:
// the caller decides when an effect may stop. Its standard output goes to an unlinked file rather than a pipe, so no
// descendant can hold a pipe that the wait reads.
func runChild(_ context.Context, command, environment []string, timeout time.Duration) (childEnd, error) {
	out, err := os.CreateTemp("", "kast-child-")
	if err != nil {
		return childEnd{}, err
	}
	os.Remove(out.Name())
	defer out.Close()
	child := exec.Command(command[0], command[1:]...)
	child.Env, child.Stdout = environment, out
	child.SysProcAttr = &syscall.SysProcAttr{Setpgid: true}
	if err := child.Start(); err != nil {
		return childEnd{}, err
	}
	group := -child.Process.Pid
	var expired atomic.Bool
	timer := time.AfterFunc(timeout, func() {
		expired.Store(true)
		_ = syscall.Kill(group, syscall.SIGTERM)
	})
	defer timer.Stop()
	err = child.Wait()
	end := childEnd{expired: expired.Load()}
	var exited *exec.ExitError
	if err != nil && !errors.As(err, &exited) {
		return end, err
	}
	if exited != nil {
		end.status = exited.ExitCode()
	}
	end.output, _ = io.ReadAll(io.NewSectionReader(out, 0, maximumChildOutput))
	return end, nil
}

// shutdownRequest is InstallationShutdownRequest in InstallationShutdownFence.kt: while it exists, the JVM admits no
// new request against the installation.
type shutdownRequest struct {
	InstallationRoot string `json:"installationRoot"`
	SchemaVersion    int    `json:"schemaVersion"`
}

// managementReceipt is management.json, ProductManagementReceipt in Kotlin. The Control executable reads its runtime
// root, and the next upgrade its policy and command digest.
type managementReceipt struct {
	InstallationRoot string           `json:"installationRoot"`
	Executable       string           `json:"executable"`
	ExecutableSHA256 string           `json:"executableSha256"`
	Product          productReference `json:"product"`
	SchemaVersion    int              `json:"schemaVersion"`
}

// paths are the locations one activation reads and writes beneath an admitted home.
type paths struct {
	home, share, root, installation, receipt, fence string
	// public is the command that Kast writes, and payload the installed Control executable. A receipt names one of them.
	public, payload string
}

func pathsOf(root string) paths {
	share := filepath.Dir(root)
	home := filepath.Dir(filepath.Dir(share))
	return paths{home: home, share: share, root: root, installation: filepath.Join(root, "installation"),
		public:  filepath.Join(home, ".local", "bin", "kast"),
		payload: filepath.Join(root, "installation", filepath.FromSlash(managementPath)),
		receipt: filepath.Join(root, "management.json"), fence: filepath.Join(root, fenceName)}
}

// commandOf is the command that an activation by this owner records.
func (p paths) commandOf(owner CommandOwner) string {
	if owner == HomebrewOwned {
		return p.payload
	}
	return p.public
}

// Interrupted work beside the management root, by the names `kast reset` also removes.
var (
	uuidPart    = `[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}`
	stagedName  = regexp.MustCompile(`^\.kast-(install-` + uuidPart + `|runtime-[a-z0-9_]{8})$`)
	retiredForm = `^\.kast-retiring-%s-` + uuidPart + `$`
)

func (p paths) retiredName() *regexp.Regexp {
	return regexp.MustCompile(fmt.Sprintf(retiredForm, sha256Hex([]byte(p.root))[:32]))
}

// lockRoot takes the two record locks that the JVM's workspace edits and uninstall take, without waiting.
func lockRoot(root string) (release func(), err error) {
	if err := os.MkdirAll(root, 0o755); err != nil {
		return nil, storageFailure(err)
	}
	var held []*os.File
	release = func() {
		for _, file := range held {
			file.Close()
		}
	}
	for _, name := range []string{"management.lock", "activation.lock"} {
		file, err := os.OpenFile(filepath.Join(root, name), os.O_CREATE|os.O_RDWR|syscall.O_NOFOLLOW, 0o600)
		if err != nil {
			release()
			return nil, storageFailure(err)
		}
		held = append(held, file)
		lock := syscall.Flock_t{Type: syscall.F_WRLCK, Whence: io.SeekStart}
		if err := syscall.FcntlFlock(file.Fd(), syscall.F_SETLK, &lock); err != nil {
			release()
			return nil, reject(ActivationBusy, "another Kast command holds %s", file.Name())
		}
	}
	return release, nil
}

// recoverLeftovers removes what an interrupted activation left. A switch interrupted between its two renames is undone,
// so the installation that was retired returns.
func recoverLeftovers(p paths) error {
	entries, err := os.ReadDir(p.share)
	if err != nil {
		return storageFailure(err)
	}
	retired := p.retiredName()
	var retiring []string
	for _, entry := range entries {
		path := filepath.Join(p.share, entry.Name())
		switch {
		case retired.MatchString(entry.Name()):
			retiring = append(retiring, path)
		case stagedName.MatchString(entry.Name()):
			if err := removeTree(path); err != nil {
				return err
			}
		}
	}
	if !present(p.installation) && len(retiring) > 0 {
		if len(retiring) > 1 {
			return reject(RecoveryRequired, "the installation is missing and %d retired ones remain", len(retiring))
		}
		if err := os.Rename(retiring[0], p.installation); err != nil {
			return storageFailure(err)
		}
		retiring = nil
	}
	for _, path := range retiring {
		if err := finishTakeover(p, path); err != nil {
			return err
		}
		if err := removeTree(path); err != nil {
			return err
		}
	}
	return nil
}

// finishTakeover removes the public command of a retired installation when the receipt no longer names it, which a
// switch interrupted after its receipt leaves. The retired tree is the evidence that Kast wrote that command, so a
// switch deletes the tree last.
func finishTakeover(p paths, retired string) error {
	receipt, err := readReceipt(p)
	if err != nil || receipt.Executable != p.payload {
		return nil
	}
	command, err := fileDigest(p.public)
	if err != nil {
		return nil
	}
	if written, err := fileDigest(filepath.Join(retired, managementPath)); err != nil || command != written {
		return nil
	}
	return removePublic(p)
}

// removePublic deletes the public command, which the caller proved to be Kast's.
func removePublic(p paths) error {
	if err := os.Remove(p.public); err != nil && !errors.Is(err, os.ErrNotExist) {
		return storageFailure(err)
	}
	return nil
}

// readReceipt admits a management record that names this installation and one of its two commands.
func readReceipt(p paths) (managementReceipt, error) {
	var receipt managementReceipt
	raw, err := readRegular(p.receipt, maximumRecord)
	if err != nil {
		return receipt, reject(InstallationDamaged, "the management record is unreadable: %v", err)
	}
	if json.Unmarshal(raw, &receipt) != nil || receipt.SchemaVersion != 3 || receipt.InstallationRoot != p.root ||
		(receipt.Executable != p.public && receipt.Executable != p.payload) {
		return receipt, reject(InstallationDamaged, "the management record names another installation")
	}
	return receipt, nil
}

// removeTree deletes a tree that this package wrote, including the read-only directories of a sealed runtime.
func removeTree(root string) error {
	_ = filepath.WalkDir(root, func(path string, entry fs.DirEntry, err error) error {
		if err == nil && entry.IsDir() {
			_ = os.Chmod(path, 0o700)
		}
		return nil
	})
	return storageFailure(os.RemoveAll(root))
}

// prior is the installation an activation replaces.
type prior struct {
	installation string
	// command is paths.public when this installation wrote that file, and paths.payload when it did not.
	command string
}

// admitPrior proves what the activation may replace. Without an installation, nothing of Kast's may exist: no receipt,
// no command, and no workspace that a Host could still run.
func admitPrior(p paths) (*prior, error) {
	if !present(p.installation) {
		switch {
		case present(p.receipt):
			return nil, reject(InstallationDamaged, "%s exists without an installation", p.receipt)
		case present(p.public):
			return nil, reject(CommandForeign, "%s exists and is not part of an installation", p.public)
		}
		containers := filepath.Join(p.share, "kast-workspaces", "containers")
		if names, err := entryNames(containers); err != nil || len(names) > 0 {
			return nil, reject(InstallationDamaged, "%s holds workspaces without an installation", containers)
		}
		return nil, nil
	}
	if err := admitPayload(p.installation); err != nil {
		return nil, err
	}
	receipt, err := readReceipt(p)
	if err != nil {
		return nil, err
	}
	// A switch interrupted after its command was written has the installation's command and the earlier receipt.
	command, err := fileDigest(receipt.Executable)
	installed, failure := fileDigest(filepath.Join(p.installation, managementPath))
	if err != nil || failure != nil || (command != receipt.ExecutableSHA256 && command != installed) {
		return nil, reject(CommandForeign, "%s is not the command this installation wrote", receipt.Executable)
	}
	if receipt.Executable == p.payload {
		// The same interruption can leave the installation's public command under a receipt that names the payload.
		if written, err := fileDigest(p.public); err == nil && written == installed {
			return &prior{p.installation, p.public}, nil
		}
	}
	return &prior{p.installation, receipt.Executable}, nil
}

// retire stops every workspace Host and the semantic coordinator through the installed build, which leaves its
// shutdown request in place. The request then holds off new work until the switch removes it.
//
// A rejection names what did not stop, and the command that finishes the upgrade once it stops.
func (u *Upgrade) retire(ctx context.Context, p paths, old *prior, invocation string) error {
	if old == nil {
		return nil
	}
	command := []string{filepath.Join(old.installation, managementPath), "--internal-install", "managed-retire"}
	environment := append(withHome(u.Environment, p.home), "KAST_INSTALL_ROOT="+p.root)
	end, err := u.Child(ctx, command, environment, retireTimeout)
	if err != nil || end.status != 0 {
		failure, detail := StopRejected, "the installed build did not stop its workspace Hosts: "
		next := rerun(invocation)
		switch named, admitted := admitRetirement(end.output, invocation); {
		case err != nil:
			detail += err.Error()
		case end.expired:
			failure, detail = StopExpired, fmt.Sprintf("the installed build did not stop its workspace Hosts within %v",
				retireTimeout)
		case admitted:
			detail += named.detail
			next = named.next
		default:
			detail += fmt.Sprintf("status %d", end.status)
		}
		if present(p.fence) {
			detail += "; Kast refuses new requests until the upgrade finishes"
		}
		return &Rejection{Failure: failure, Detail: detail, Next: next}
	}
	raw, err := readRegular(p.fence, maximumRecord)
	var request shutdownRequest
	if err != nil || json.Unmarshal(raw, &request) != nil || request.InstallationRoot != p.installation {
		return reject(StopRejected, "the installed build stopped without holding off new requests")
	}
	return nil
}

// retirementDocument is ManagedRetirementRejection in ManagedRetirementReport.kt: the one document that the outgoing
// build's retirement writes on standard output when it rejects. Reported is the stopped process's own failure code.
type retirementDocument struct {
	Type      string  `json:"type"`
	Workspace string  `json:"workspace"`
	Failure   string  `json:"failure"`
	Reported  *string `json:"reported"`
}

var failureCode = regexp.MustCompile(`^[A-Z][A-Z0-9_]{0,63}$`)

type retirementGuidance struct {
	detail string
	next   string
}

// admitRetirement names what did not stop, from the last line of the retirement's output. A build that writes no such
// document, or a line that is not one, names nothing.
func admitRetirement(output []byte, invocation string) (retirementGuidance, bool) {
	lines := bytes.Split(bytes.TrimSpace(output), []byte("\n"))
	var document retirementDocument
	if json.Unmarshal(lines[len(lines)-1], &document, json.RejectUnknownMembers(true)) != nil ||
		!failureCode.MatchString(document.Failure) ||
		(document.Reported != nil && !failureCode.MatchString(*document.Reported)) {
		return retirementGuidance{}, false
	}
	cause := spoken(document.Failure)
	if document.Reported != nil && *document.Reported != document.Failure {
		cause = spoken(*document.Reported) + " (" + cause + ")"
	}
	report := retirementGuidance{next: rerun(invocation)}
	switch {
	case document.Type == "HOST_REJECTED" && document.Workspace != "":
		report.detail = "the Host of " + printable(document.Workspace) + " did not stop: " + cause
		switch document.Failure {
		case "EDIT_UNFINISHED":
			report.next = "An edit of that workspace did not finish. Run `kast edit restore --workspace PATH` for the " +
				"named workspace, then run `" + invocation + "` again."
		case "PROFILE_LOCK_UNPROVEN":
			report.next = "Leave the profile lock and endpoints in place. Status checks for a running Host. " +
				"Shutdown also needs proof that the lock is stale. After any active Host exits, run " +
				"`kast stop --workspace PATH` for the named workspace. If it succeeds, run `" + invocation +
				"` again. If stop still fails, report the code and Kast version."
		}
	case document.Type == "COORDINATOR_REJECTED" && document.Workspace == "":
		report.detail = "the semantic coordinator did not stop: " + cause
	case document.Type == "WORKSPACES_REJECTED" && document.Workspace == "" && document.Reported == nil:
		report.detail = "the workspace records were rejected: " + cause
	default:
		return retirementGuidance{}, false
	}
	return report, true
}

// printable replaces control characters, so a recorded path cannot drive the terminal.
func printable(text string) string {
	return strings.Map(func(r rune) rune {
		if unicode.IsPrint(r) {
			return r
		}
		return '�'
	}, text)
}

// rerun is the action after a retirement that did not finish: stop what still runs, then run the same command again,
// which retires and switches as if nothing had happened.
func rerun(invocation string) string {
	return "Run `kast stop --all`, then run `" + invocation + "` again. If it repeats, run `kast reset` to see what it " +
		"would remove."
}

// swap makes the staged payload the installation, then writes the command and the receipt that name it. Only the
// moment between its two renames lacks an installation, and recoverLeftovers undoes it.
//
// The command is paths.public or paths.payload. The payload needs no copy, and it replaces the public command that the
// prior installation wrote, which goes only after no receipt names it.
func swap(p paths, stage string, reference productReference, command string, old *prior) (left string, err error) {
	retired := ""
	if present(p.installation) {
		retired = filepath.Join(p.share, ".kast-retiring-"+sha256Hex([]byte(p.root))[:32]+"-"+newUUID())
		if err := os.Rename(p.installation, retired); err != nil {
			return "", storageFailure(err)
		}
	}
	if err := os.Rename(stage, p.installation); err != nil {
		if retired != "" {
			err = errors.Join(err, os.Rename(retired, p.installation))
		}
		return "", storageFailure(err)
	}
	if err := errors.Join(syncDirectory(p.root), syncDirectory(p.share)); err != nil {
		return "", storageFailure(err)
	}
	management := filepath.Join(p.installation, managementPath)
	executable, err := fileDigest(management)
	if err != nil {
		return "", storageFailure(err)
	}
	if command == p.public {
		if err := writePublic(p, management); err != nil {
			return "", err
		}
	}
	receipt := managementReceipt{p.root, command, executable, reference, 3}
	if err := replaceFile(p.receipt, ".management-"+newUUID(), strings.NewReader(string(encodedLine(receipt))),
		0o600); err != nil {
		return "", err
	}
	if command == p.payload && old != nil && old.command == p.public {
		if err := removePublic(p); err != nil {
			return "", err
		}
	}
	if err := os.Remove(p.fence); err != nil && !errors.Is(err, os.ErrNotExist) {
		return "", storageFailure(err)
	}
	if err := syncDirectory(p.root); err != nil {
		return "", storageFailure(err)
	}
	if retired != "" && removeTree(retired) != nil {
		return retired, nil
	}
	return "", nil
}

// writePublic copies the installed Control executable to the public command.
func writePublic(p paths, management string) error {
	if err := os.MkdirAll(filepath.Dir(p.public), 0o755); err != nil {
		return storageFailure(err)
	}
	source, err := os.Open(management)
	if err != nil {
		return storageFailure(err)
	}
	defer source.Close()
	return replaceFile(p.public, ".kast-managed-"+newUUID()+"-command", source, 0o755)
}

// replaceFile writes a temporary sibling and renames it over the destination.
func replaceFile(destination, temporary string, data io.Reader, mode os.FileMode) error {
	staged := filepath.Join(filepath.Dir(destination), temporary)
	if err := writeSealed(staged, data, mode); err != nil {
		os.Remove(staged)
		return err
	}
	if err := os.Rename(staged, destination); err != nil {
		os.Remove(staged)
		return storageFailure(err)
	}
	return storageFailure(syncDirectory(filepath.Dir(destination)))
}

func newUUID() string {
	var value [16]byte
	_, _ = rand.Read(value[:])
	value[6] = value[6]&0x0f | 0x40
	value[8] = value[8]&0x3f | 0x80
	text := hex.EncodeToString(value[:])
	return text[:8] + "-" + text[8:12] + "-" + text[12:16] + "-" + text[16:20] + "-" + text[20:]
}

// runtimeStageName is a tempfile name as Python writes it, so `kast reset` removes an interrupted one.
func runtimeStageName() string {
	const letters = "abcdefghijklmnopqrstuvwxyz0123456789_"
	var value [8]byte
	_, _ = rand.Read(value[:])
	for index := range value {
		value[index] = letters[int(value[index])%len(letters)]
	}
	return ".kast-runtime-" + string(value[:])
}

func sha256Hex(raw []byte) string {
	sum := sha256.Sum256(raw)
	return hex.EncodeToString(sum[:])
}
