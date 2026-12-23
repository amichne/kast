package io.github.amichne.kast.coordinator

/** The launchd job that supervises the installation's semantic coordinator. */
internal object CoordinatorLaunchdServiceDocument {
    fun renderSemantic(command: SemanticServiceLaunch): String {
        val log = xml(command.log.toString())
        return """<?xml version="1.0" encoding="UTF-8"?>
<plist version="1.0"><dict><key>Label</key><string>${xml(command.label)}</string>
<key>ProgramArguments</key><array>${command.arguments.joinToString("") { "<string>${xml(it)}</string>" }}</array>
<key>RunAtLoad</key><true/><key>WorkingDirectory</key><string>${xml(command.installation.toString())}</string><key>StandardInPath</key><string>/dev/null</string><key>AbandonProcessGroup</key><true/>
<key>StandardOutPath</key><string>$log</string>
<key>StandardErrorPath</key><string>$log</string></dict></plist>
"""
    }

    private fun xml(raw: String) =
        raw.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
}
