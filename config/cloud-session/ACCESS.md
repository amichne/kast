# Connect to a Kast development workspace

The development image includes Codex, Claude Code, Rex and Tailscale. On another prepared Ubuntu
host, run `config/cloud-session/access install` as the development user with passwordless sudo.
Run `config/cloud-session/access verify` to check the installed CLIs and their login and remote
commands. This starts no sessions. All access is optional.

## Use two worktrees

Commit the candidate, then create a separate checkout for each session. In the implementation checkout run

```bash
candidate=$(git rev-parse --verify HEAD^{commit})
git worktree add --detach ../kast-review "$candidate"
git worktree add -b agent/changes ../kast-changes "$candidate"
```

For a review, use `cd ../kast-review`, check `git rev-parse HEAD` against the saved commit and
start `codex --sandbox read-only --ask-for-approval never`. Ask it to review the commit by ID.
A detached worktree shares Git metadata. For an untrusted reviewer, use a separate container with
only a read-only mount of a `git clone --no-local` checked out at that ID and no implementation
mount or credentials. Check the implementation's `git status --porcelain` before and after review.

For development, open separate terminals in the implementation checkout and `../kast-changes`.
Sign in after creation. Keep credentials in private user storage. Never include home directories,
agent state, key files or pairing codes in commits, prebuilds or image inputs.

- Run `codex login` with ChatGPT or `codex login --device-auth` where enabled. Run `codex` in one terminal.
- Run `claude auth login --claudeai` for subscription login. Run `claude` in the other terminal.
  For another session, `claude --worktree NAME` creates its own worktree.

Codex discovers `.agents/skills/kast` and Claude discovers `.claude/skills/kast`. Skip plugin
installation here. To test both sessions, explicitly ask each agent to use the checkout skill and run

```bash
kast query --workspace "$PWD" --name KastDirectToolSession --in kotlin/apps/control/src/main \
  --source-set main --fields name,location --max-results 2 --json
```

Check each result against the [shared query checks](query.sh), including its own absolute root,
the single expected declaration, exhaustive coverage and complete evidence. A check from a shell
alone cannot confirm the agent's permissions.

## Reach a session from a phone

For Claude, run `claude remote-control` in the chosen checkout and open the session from the
Claude iOS app under the same account. For experimental Codex connectivity, run
`codex remote-control start` then `codex remote-control pair`. Enter the short-lived code only in
a trusted client that offers pairing. Use `codex remote-control stop` when finished.
For a foreground headless process use `codex remote-control --no-daemon`. Native Codex iOS
pairing remains experimental. The CLI command alone does not establish mobile support.

A Rex session can keep a terminal open after disconnect. To check idle behavior, detach from an
authorized session, record the provider's idle timeout, wait for suspension, reopen the workspace
and check whether the same process and session survived. Expect processes to stop on shutdown.
Reconnect explicitly after suspension. These tools send no synthetic activity to prevent suspension.

## Use Rex over Tailscale SSH

The [personal Rex server](https://www.superlogical.com/rex/docs/linux/remote-access) uses a Unix
socket. Tailscale supplies the SSH server in userspace. Neither systemd, a public listener nor
port forwarding is needed. Use only with a tailnet whose existing rules allow the intended
client to SSH as the development user. That account has sudo.

Run `config/cloud-session/access connect` and follow the login link. Alternatively, pass a
private, one-time auth key file as `config/cloud-session/access connect /run/secrets/ts-authkey`.
To use a provider secret in a private interactive terminal, pass it over stdin and unset it afterwards

```bash
printf '%s' "$TS_AUTHKEY" | env -u TS_AUTHKEY config/cloud-session/access connect /dev/stdin
unset TS_AUTHKEY
```

Keep secrets out of prebuilds. The private daemon stores identity under `/var/lib/kast-tailnet`.
Keep this directory private to one workspace. An ordinary restart retains it. Rebuilding may
require enrollment again. After enrollment, `config/cloud-session/access resume` reconnects and
checks the node address, SSH setting and a Rex listing. Codespaces invokes it at startup.
To find the node name, run `sudo tailscale --socket=/var/lib/kast-tailnet/socket status`.

On a second enrolled device, substitute the node name for HOST and the login user for ubuntu if needed

```bash
ssh ubuntu@HOST rex version
rex -S ssh://ubuntu@HOST ls
```

The remote listing checks access end to end. To disconnect, remove the resume marker with
`rm -f ~/.local/state/kast-tailnet-enabled` and run
`sudo tailscale --socket=/var/lib/kast-tailnet/socket logout`. Run `rex server stop` only after
saving work, as this ends the personal server's sessions.
