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
and Linux x86-64, the platforms that Kast is published for. It also covers
Gradle repositories with Kotlin or Java sources, within the Java limits that
the public documentation states, and the documented IntelliJ platform line.

Two Kast commands can change source: `kast edit add-declaration` and
`kast edit replace-body`. Each writes to Kotlin files in the workspace, verifies
the result, and prints a change receipt. Kast has no MCP server.

The release gate admits exact archive digests before publication. A checksum
proves that the bytes match the admitted archive. It does not prove semantic
correctness, and the release workflow does not publish build provenance
attestations.
