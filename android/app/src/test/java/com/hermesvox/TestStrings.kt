package com.hermesvox

import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** Reads the app's string tables in pure-JVM tests, the same files Android packages. */
object TestStrings {

    private val files = mapOf(
        "en" to "values", "values" to "values",
        "fr" to "values-fr", "values-fr" to "values-fr",
        "es" to "values-es", "values-es" to "values-es",
    )
    private val cache = HashMap<String, Map<String, String>>()

    fun table(locale: String): Map<String, String> {
        val dir = files[locale] ?: locale
        return cache.getOrPut(dir) {
            val file = File("src/main/res/$dir/strings.xml")
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
            val out = LinkedHashMap<String, String>()
            val nodes = doc.getElementsByTagName("string")
            for (i in 0 until nodes.length) {
                val e = nodes.item(i) as Element
                out[e.getAttribute("name")] = unescape(e.textContent)
            }
            out
        }
    }

    fun value(locale: String, key: String): String =
        table(locale)[key] ?: error("missing string resource $key in $locale")

    fun copy(locale: String): CommandCopy = CommandCopy { key -> value(locale, key) }

    /** Resolve a layout's @string reference for assertions on its visible English text. */
    fun resolve(attr: String, locale: String = "en"): String =
        if (attr.startsWith("@string/")) value(locale, attr.removePrefix("@string/")) else attr

    private fun unescape(s: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                when (s[i + 1]) {
                    'n' -> { out.append('\n'); i += 2 }
                    't' -> { out.append('\t'); i += 2 }
                    'r' -> { out.append('\r'); i += 2 }
                    '\\' -> { out.append('\\'); i += 2 }
                    '\'' -> { out.append('\''); i += 2 }
                    '"' -> { out.append('"'); i += 2 }
                    'u' -> {
                        if (i + 5 < s.length) {
                            val code = s.substring(i + 2, i + 6).toIntOrNull(16)
                            if (code != null) {
                                out.append(code.toChar()); i += 6
                            } else {
                                out.append(s[i + 1]); i += 2
                            }
                        } else {
                            out.append(s[i + 1]); i += 2
                        }
                    }
                    else -> { out.append(s[i + 1]); i += 2 }
                }
            } else {
                out.append(c); i++
            }
        }
        return out.toString()
    }
}
