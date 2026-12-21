package org.http4k.core.cookie

import org.http4k.core.Method.GET
import org.http4k.core.Request
import org.http4k.lens.Cookies
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class CookieOrderProbe {
    private val empty = Request(GET, "/")

    @Test fun positional() {
        val request = empty.cookie("violet", "theme")
        assertEquals("violet", request.cookie("theme")?.value)
        assertNull(request.cookie("violet"))
    }

    @Test fun namedAndObject() {
        val request = empty.cookie(name = "language", value = "en").cookie(Cookie("region", "nz"))
        assertEquals("en", request.cookie("language")?.value)
        assertEquals("nz", request.cookie("region")?.value)
    }

    @Test fun lensWritesTheNameAndValueInOrder() {
        val write = Cookies.required("session")
        val cookie = Cookie("session", "abc-302")
        val request = write(cookie, empty)
        assertEquals(cookie, request.cookie("session"))
        assertNull(request.cookie("abc-302"))
    }
}
