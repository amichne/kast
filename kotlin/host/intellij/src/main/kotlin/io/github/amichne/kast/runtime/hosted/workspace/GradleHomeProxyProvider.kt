package io.github.amichne.kast.runtime.hosted.workspace

import com.intellij.openapi.diagnostic.Logger
import com.intellij.util.net.ProxyConfiguration
import com.intellij.util.net.ProxyConfigurationProvider
import com.intellij.util.net.ProxySettingsOverrideProvider
import java.nio.file.Files
import java.util.Properties

/**
 * Gives the Host the proxy that `gradle.properties` of the Gradle home names.
 *
 * Gradle applies that file in its daemon. But the Host downloads the Gradle distribution before a daemon exists, and
 * IntelliJ replaces the JDK proxy selection, so a `-Dhttps.proxyHost` option has no effect there. The file is read
 * again for each selection, so a corrected file works without a new Host.
 */
class GradleHomeProxyProvider : ProxySettingsOverrideProvider {
    override val shouldUserSettingsBeOverriden: Boolean = true

    override val proxyConfigurationProvider = ProxyConfigurationProvider {
        val properties = gradleHomeProperties().takeIf(Files::isRegularFile)?.let(::readProperties)
        when (val proxy = gradleHomeProxy(properties ?: Properties())) {
            GradleHomeProxy.Unset -> ProxyConfiguration.direct
            GradleHomeProxy.InvalidPort -> {
                Logger.getInstance(GradleHomeProxyProvider::class.java).warn("kast_gradle_home_proxy invalid=PORT")
                ProxyConfiguration.direct
            }
            is GradleHomeProxy.Named -> proxy.configuration
        }
    }
}

/** What the Gradle home says about the https proxy. */
internal sealed interface GradleHomeProxy {
    data object Unset : GradleHomeProxy

    /** The file names a host, but its port is not a number from 1 to 65535. */
    data object InvalidPort : GradleHomeProxy

    data class Named(val configuration: ProxyConfiguration.StaticProxyConfiguration) : GradleHomeProxy
}

private const val HTTPS_PORT = 443
private const val MAXIMUM_PORT = 65_535
private const val LOCAL_HOSTS = "localhost|127.*|[::1]"

/** The JVM rules for `https.proxyHost`: port 443 and the local hosts are the defaults, and `|` separates two hosts. */
internal fun gradleHomeProxy(properties: Properties): GradleHomeProxy {
    val host = properties.getProperty("systemProp.https.proxyHost")?.trim().orEmpty()
    val port = properties.getProperty("systemProp.https.proxyPort")?.trim() ?: "$HTTPS_PORT"
    val number = port.toIntOrNull()?.takeIf { it in 1..MAXIMUM_PORT }
    val bypassed = properties.getProperty("systemProp.http.nonProxyHosts") ?: LOCAL_HOSTS
    return when {
        host.isEmpty() -> GradleHomeProxy.Unset
        number == null -> GradleHomeProxy.InvalidPort
        else ->
            GradleHomeProxy.Named(
                ProxyConfiguration.proxy(
                    protocol = ProxyConfiguration.ProxyProtocol.HTTP,
                    host = host,
                    port = number,
                    exceptions = bypassed.split('|').joinToString(",") { it.trim() },
                )
            )
    }
}
