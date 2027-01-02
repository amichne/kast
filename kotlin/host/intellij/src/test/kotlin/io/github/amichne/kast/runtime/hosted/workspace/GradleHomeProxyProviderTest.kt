package io.github.amichne.kast.runtime.hosted.workspace

import com.intellij.util.net.ProxyConfiguration
import java.util.Properties
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GradleHomeProxyProviderTest {
    private fun select(vararg entries: Pair<String, String>): GradleHomeProxy =
        gradleHomeProxy(
            Properties().apply { entries.forEach { (key, value) -> setProperty("systemProp.$key", value) } }
        )

    private fun proxy(vararg entries: Pair<String, String>) =
        assertInstanceOf(GradleHomeProxy.Named::class.java, select("https.proxyHost" to "proxy.corp", *entries))
            .configuration

    @Test
    fun `the Host uses the proxy that the Gradle home names`() {
        val named = proxy("https.proxyPort" to "3128")
        assertEquals("proxy.corp", named.host)
        assertEquals(3128, named.port)
        assertEquals(443, proxy().port)
    }

    @Test
    fun `a host that the Gradle home excludes is reached directly`() {
        val named = proxy("http.nonProxyHosts" to "*.corp|build")
        val direct = ProxyConfiguration.buildProxyExceptionsMatcher(named.exceptions)
        assertTrue(direct.test("gradle.corp"))
        assertTrue(direct.test("build"))
        assertFalse(direct.test("services.gradle.org"))
        assertTrue(ProxyConfiguration.buildProxyExceptionsMatcher(proxy().exceptions).test("localhost"))
    }

    @Test
    fun `a file without a proxy differs from a file with a wrong port`() {
        assertEquals(GradleHomeProxy.Unset, select("https.proxyPort" to "3128"))
        for (port in listOf("x", "0", "65536")) assertEquals(
            GradleHomeProxy.InvalidPort,
            select("https.proxyHost" to "proxy.corp", "https.proxyPort" to port),
        )
    }
}
