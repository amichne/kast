package io.github.amichne.kast.cli

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.LoggerContext
import ch.qos.logback.classic.encoder.PatternLayoutEncoder
import ch.qos.logback.classic.spi.Configurator.ExecutionStatus
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.classic.util.DefaultJoranConfigurator
import ch.qos.logback.core.ConsoleAppender
import ch.qos.logback.core.encoder.EncoderBase

/** Logback loads this service on the first library log. An explicit configuration still takes precedence. */
internal class ControlLogging : DefaultJoranConfigurator() {
    override fun configure(loggerContext: LoggerContext): ExecutionStatus {
        val configured = super.configure(loggerContext)
        if (configured != ExecutionStatus.INVOKE_NEXT_IF_ANY) return configured

        // Most commands never emit an error. Keep the protocol's stdout clean without loading an XML parser.
        val stderr =
            ConsoleAppender<ILoggingEvent>().apply {
                context = loggerContext
                name = "STDERR"
                target = "System.err"
                encoder =
                    ErrorEncoder().apply {
                        context = loggerContext
                        start()
                    }
                start()
            }
        val root = loggerContext.getLogger(Logger.ROOT_LOGGER_NAME)
        root.level = Level.ERROR
        root.addAppender(stderr)
        return ExecutionStatus.DO_NOT_INVOKE_NEXT_IF_ANY
    }
}

/** Preserve the standard pattern and exception rendering, paying for them only on the first error. */
private class ErrorEncoder : EncoderBase<ILoggingEvent>() {
    private val renderer by lazy {
        PatternLayoutEncoder().apply {
            context = this@ErrorEncoder.context
            pattern = "%d{HH:mm:ss.SSS} [%thread] %-5level %logger{36} -- %msg%n"
            start()
        }
    }

    override fun encode(event: ILoggingEvent): ByteArray = renderer.encode(event)

    override fun headerBytes(): ByteArray? = null

    override fun footerBytes(): ByteArray? = null
}
