# Workspace baseline workflow

[`workspace-baseline.yml`](../../.github/workflows/workspace-baseline.yml) prepares, verifies and publishes the baseline of a caller's repository. The [public guide](../../docs/public/baselines.mdx) tells a caller how to use it. This page is for a change to the workflow.

## Who owns what

| Responsibility | Owner |
| --- | --- |
| Which files a baseline holds, compatibility, restore and the offline proof | `kast baseline` and `kast workspace prepare` |
| A clean machine with Kast and the home directory of a consumer | [`workspace-tools.Dockerfile`](../../packaging/workspace-tools.Dockerfile) |
| The producer and consumer steps in that machine | [`container`](container) |
| Permission to publish, the joined index, promotion and retention | [`publication.py`](publication.py) |
| Transfer of layers to and from the registry | `regctl`, pinned by digest in [`regctl.sh`](regctl.sh) |

A repository on another CI service calls the same `kast baseline produce` and `kast baseline verify` commands, and pushes the OCI layout with its own registry client.

## Trust boundary

| Job | Runs the caller's build | Can write |
| --- | --- | --- |
| `select` | no | nothing |
| `produce` | yes | nothing |
| `push` | no | packages |
| `verify` | yes, without a network | nothing |
| `promote` | no | packages and attestations |
| `prune` | no | packages |

- Each job checks out this repository at `job.workflow_sha`, the revision that the caller pinned. An empty value stops the job, because it would select the caller's code.
- Only a push, a schedule, a manual run or a completed workflow on the default branch publishes. Each other event only produces and verifies.
- `push` stops when the package has a wider visibility than its repository, such as a public package of a private repository. The check runs before the push and after it, because the first push creates the package. It compares only the visibility. An owner can still give more people access to a private package.
- `produce` ends the container, and then accepts only the regular files of an OCI layout with the content that their names promise. A build could otherwise leave a link to a file of the runner, and the upload would follow it.
- `push` joins exactly one layout for each home of the caller, because `verify` covers only these.
- No job reads the Actions cache of the caller, because another workflow could plant a program in it. Only a step that calls GitHub or the registry gets the token.
- `produce` puts a random secret in each place where a developer or a tool keeps one. The scan of all layers then fails if a layer holds it. The scan reads archives and ZIP entries, but not a JAR within an archive or a compressed IntelliJ record.
- An attestation follows the verification. Thus it proves both the builder and the verification. `promote` checks it before it moves a tag.

## Tags and retention

`push` stores a digest without a tag. `promote` sets the tag `COMMIT-DIGEST`, which never moves, then `latest`. When `latest` holds a later commit of the branch, `promote` changes nothing. A commit that left the branch, because a person rewrote it, never wins. When GitHub cannot compare the two commits, `promote` stops. A failed or superseded run thus leaves the last good baseline in place.

`prune` keeps a version for one of these reasons: a `kast-baseline.json` on any branch names its digest or its tag, it has a tag that the workflow did not make, it is `latest` or the digest of this run, it is one of the `retain` newest verified baselines, it is one of the last `retain` pins before the current one of the default branch, or it is less than one day old. A baseline that stays also keeps each of its manifests, also when GitHub refuses to delete it. The list of GitHub can be late, so `prune` asks the registry for `latest` and for each pin. When the registry does not show a listed version, `prune` deletes nothing in that run, because the version could be an index that needs another one. The registry deletes a blob only when no manifest names it. `prune` never deletes a version that is not a baseline of this repository, and it runs also after a failed verification. After a rename of the repository, the baselines with the old name count as those of another repository and stay. When GitHub does not delete a version, the job gives a warning, and the next run tries again.

## Run the tasks without GitHub Actions

`KAST_PRODUCT` installs an unpublished product directory in place of `KAST_BUILD`.

```bash
export BASELINE_SOURCE=/path/to/repository KAST_BUILD=1.2.3
BASELINE_OUTPUT=/tmp/baseline mise run baseline:produce
BASELINE_LAYOUT=/tmp/baseline/layout mise run baseline:verify
```
