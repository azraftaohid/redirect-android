package me.azraftaohid.redirect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * Enforces the package and behavioral rules R2–R10 (blueprint §2.2/§2.3) on `src/main`.
 *
 * Rules are adopted step by step: [enabledRules] only grows, and every rule not yet enabled is listed
 * in [deferredRules] with the migration step that enables it.
 */
class ArchitectureTest {
  private val enabledRules = setOf("R3", "R4", "R5", "R6", "R7", "R10")

  private val deferredRules = mapOf(
    "R2" to "Step 6: domain/util/QrUtils.kt moves to platform/QrCodes.kt",
    "R8" to "Step 6: RedirectApp, AuthScreen and SettingsScreen drop the temporary repository parameter",
    "R9" to "Step 6: generic catches and runCatching in ui/ and data/repository/ are replaced",
  )

  private class Check(val label: String, val pattern: Regex)

  private class Rule(val id: String, val appliesTo: (String) -> Boolean, val checks: List<Check>)

  private fun external(prefix: String) = Check(
    label = "$prefix.*",
    pattern = Regex("""(?<![\w.])${Regex.escape(prefix)}\."""),
  )

  private fun project(pkg: String, except: String? = null): Check {
    val exception = except?.let { """(?!\.${Regex.escape(it)}\b)""" }.orEmpty()
    return Check(
      label = "P.$pkg",
      pattern = Regex("""(?<![\w.])me\.azraftaohid\.redirect\.${Regex.escape(pkg)}(?!\w)$exception"""),
    )
  }

  private fun literal(text: String) = Check(label = text, pattern = Regex(Regex.escape(text)))

  private fun inPackage(vararg pkgs: String): (String) -> Boolean = { path ->
    pkgs.any { path.startsWith("$it/") }
  }

  private val rules = listOf(
    Rule(
      id = "R2",
      appliesTo = inPackage("domain"),
      checks = listOf(
        external("android"),
        external("androidx"),
        external("okhttp3"),
        external("okio"),
        external("com.google.zxing"),
        project("data"),
        project("platform"),
        project("ui"),
      ),
    ),
    Rule(
      id = "R3",
      appliesTo = inPackage("data/network"),
      checks = listOf(
        external("android"),
        external("androidx"),
        project("data.storage"),
        project("data.repository"),
        project("platform"),
        project("ui"),
      ),
    ),
    Rule(
      id = "R4",
      appliesTo = inPackage("data/storage"),
      checks = listOf(
        external("okhttp3"),
        project("data.network"),
        project("data.repository"),
        project("platform"),
        project("ui"),
      ),
    ),
    Rule(
      id = "R5",
      appliesTo = inPackage("data/repository"),
      checks = listOf(
        external("android"),
        external("androidx"),
        external("okhttp3"),
        project("platform"),
        project("ui"),
      ),
    ),
    Rule(
      id = "R6",
      appliesTo = inPackage("platform"),
      checks = listOf(project("data"), project("ui")),
    ),
    Rule(
      id = "R7",
      appliesTo = { inPackage("ui")(it) && it.endsWith("ViewModel.kt") },
      checks = listOf(
        external("android"),
        external("androidx.compose"),
        external("okhttp3"),
        project("data.network"),
        project("data.storage"),
        project("platform", except = "DocumentStore"),
      ),
    ),
    Rule(
      id = "R8",
      appliesTo = { inPackage("ui")(it) && !it.endsWith("ViewModel.kt") },
      checks = listOf(project("data"), external("okhttp3")),
    ),
    Rule(
      id = "R9",
      appliesTo = inPackage("ui", "data/repository"),
      checks = listOf(
        Check(
          label = "generic catch",
          pattern = Regex("""catch\s*\(\s*\w+\s*:\s*(kotlin\.|java\.lang\.)?(Exception|Throwable)\s*\)"""),
        ),
        Check(label = "runCatching", pattern = Regex("""\brunCatching\b""")),
      ),
    ),
    Rule(
      id = "R10",
      appliesTo = { true },
      checks = listOf(
        literal("android.util.Log"),
        literal("println("),
        literal("printStackTrace("),
        literal("HttpLoggingInterceptor"),
      ),
    ),
  )

  @Test
  fun everyRuleIsEitherEnabledOrDeferredToAStep() {
    val all = rules.map { it.id }.toSet()
    assertEquals((2..10).map { "R$it" }.toSet(), all)
    assertTrue("a rule is both enabled and deferred", enabledRules.intersect(deferredRules.keys).isEmpty())
    assertEquals("every rule must be enabled or deferred", all, enabledRules + deferredRules.keys)
  }

  @Test
  fun enabledRulesHaveNoViolations() {
    val root = File("src/main/java/me/azraftaohid/redirect")
    assertTrue("source root not found: ${root.absolutePath}", root.isDirectory)
    val sources = root.walkTopDown()
      .filter { it.isFile && it.extension == "kt" }
      .associate { it.relativeTo(root).invariantSeparatorsPath to it.readText() }
    assertTrue("no Kotlin sources found under ${root.absolutePath}", sources.isNotEmpty())

    val violations = violations(sources, rules.filter { it.id in enabledRules })
    if (violations.isNotEmpty()) {
      fail("Architecture rule violations:\n" + violations.joinToString("\n"))
    }
  }

  @Test
  fun checkerFlagsEachRuleAndIgnoresCommentsAndStrings() {
    val sources = mapOf(
      "domain/util/A.kt" to "import android.graphics.Bitmap",
      "data/network/B.kt" to "val x = me.azraftaohid.redirect.data.storage.SecurePreferences::class",
      "data/storage/C.kt" to "import okhttp3.OkHttpClient",
      "data/repository/D.kt" to "import androidx.core.content.ContextCompat",
      "platform/E.kt" to "import me.azraftaohid.redirect.ui.RedirectApp",
      "ui/screens/x/XViewModel.kt" to "import me.azraftaohid.redirect.platform.QrCodes",
      "ui/screens/x/XScreen.kt" to "import me.azraftaohid.redirect.data.repository.RedirectRepository",
      "ui/screens/x/YScreen.kt" to "try { } catch (_: Exception) { }",
      "Root.kt" to "fun f() = println(\"x\")",
    )
    val flagged = violations(sources, rules).map { it.substringBefore(':') }.toSet()
    assertEquals(
      setOf(
        "R2 domain/util/A.kt",
        "R3 data/network/B.kt",
        "R4 data/storage/C.kt",
        "R5 data/repository/D.kt",
        "R6 platform/E.kt",
        "R7 ui/screens/x/XViewModel.kt",
        "R8 ui/screens/x/XScreen.kt",
        "R9 ui/screens/x/YScreen.kt",
        "R10 Root.kt",
      ),
      flagged,
    )

    val allowed = mapOf(
      "ui/screens/x/XViewModel.kt" to """
        import me.azraftaohid.redirect.platform.DocumentStore
        import androidx.lifecycle.ViewModel
        // import android.net.Uri
        /* catch (e: Exception) println( */
        val s = "android.util.Log println( me.azraftaohid.redirect.data.network.X"
        val c = '"'
        val r = runSuspendCatching { }
      """.trimIndent(),
      "domain/util/Z.kt" to "package me.azraftaohid.redirect.domain.util\nval y = \"\"\"import android.os\"\"\"",
    )
    assertEquals(emptyList<String>(), violations(allowed, rules))
  }

  private fun violations(sources: Map<String, String>, rules: List<Rule>): List<String> = buildList {
    for ((path, text) in sources.toSortedMap()) {
      val lines = stripCommentsAndStrings(text).lines()
      for (rule in rules.filter { it.appliesTo(path) }) {
        lines.forEachIndexed { index, line ->
          if (line.trimStart().startsWith("package ")) return@forEachIndexed
          rule.checks.filter { it.pattern.containsMatchIn(line) }.forEach { check ->
            add("${rule.id} $path:${index + 1}: [${check.label}] ${text.lines()[index].trim()}")
          }
        }
      }
    }
  }

  /** Blanks out comments and string/char literal contents, keeping line breaks so line numbers stay valid. */
  private fun stripCommentsAndStrings(text: String): String {
    val out = StringBuilder(text.length)
    var i = 0
    var blockDepth = 0

    fun blank(c: Char) = out.append(if (c == '\n') '\n' else ' ')

    while (i < text.length) {
      val c = text[i]
      val next = text.getOrNull(i + 1)
      when {
        blockDepth > 0 -> when {
          c == '/' && next == '*' -> {
            blockDepth++
            out.append("  ")
            i += 2
          }

          c == '*' && next == '/' -> {
            blockDepth--
            out.append("  ")
            i += 2
          }

          else -> {
            blank(c)
            i++
          }
        }

        c == '/' && next == '*' -> {
          blockDepth = 1
          out.append("  ")
          i += 2
        }

        c == '/' && next == '/' -> {
          while (i < text.length && text[i] != '\n') {
            out.append(' ')
            i++
          }
        }

        text.startsWith("\"\"\"", i) -> {
          out.append("\"\"\"")
          i += 3
          while (i < text.length && !text.startsWith("\"\"\"", i)) blank(text[i++])
          if (i < text.length) {
            out.append("\"\"\"")
            i += 3
          }
        }

        c == '"' || c == '\'' -> {
          out.append(c)
          i++
          while (i < text.length && text[i] != c && text[i] != '\n') {
            if (text[i] == '\\' && i + 1 < text.length) {
              out.append("  ")
              i += 2
            } else {
              blank(text[i++])
            }
          }
          if (i < text.length && text[i] == c) {
            out.append(c)
            i++
          }
        }

        else -> {
          out.append(c)
          i++
        }
      }
    }
    return out.toString()
  }
}
