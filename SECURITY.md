# Security reporting

Report suspected vulnerabilities through
[GitHub private vulnerability reporting](https://github.com/amichne/kast/security/advisories/new).
If private reporting is unavailable, ask the repository owner for a private
channel without including exploit details in a public issue.

Include the Kast version and source revision, operating system and
architecture, IDEA and JBR versions, affected boundary, a minimal reproduction,
and the expected versus observed behavior. Remove credentials and proprietary
source from attachments.

Security fixes target the latest supported release. Before 1.0, older 0.x
versions may require an upgrade. The 1.x contract covers macOS on Apple silicon
and Linux x86-64, the platforms that `install.sh` installs. It also covers
Gradle repositories with Kotlin or Java sources, within the Java limits that
the public documentation states, and the documented IntelliJ platform line.

The Kast MCP server can change source. `kast agent install` adds it unless you
pass `--without-mcp`. Its `add_declaration` and `replace_body` tools write to
Kotlin files in the workspace, verify the result, and return a receipt.

The release gate admits exact archive digests before publication. A checksum
proves that the bytes match the admitted archive. It does not prove semantic
correctness, and the release workflow does not publish build provenance
attestations.
