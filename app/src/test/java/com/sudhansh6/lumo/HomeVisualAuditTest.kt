package com.sudhansh6.lumo

import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * DES-4 for Home (code audit; device pass deferred under ship-first): Home's own CSS uses only A2's LumoType sizes,
 * ≥ 44 px targets, no ALL-CAPS kickers, LumoIcons for the disclosure, and a one-fact header. Reads the real stylesheet.
 */
class HomeVisualAuditTest {
    private val css = listOf("src/main/assets/genui/components.css", "app/src/main/assets/genui/components.css")
        .map(::File).first(File::isFile).readText()

    /** Everything H wrote for Home: one block on A2's generated tokens (earlier rules are shared with other surfaces). */
    private val homeCss = css.substring(css.indexOf("/* H · Home chrome on A2's shared tokens"))
    private val tokensCss = File(listOf("src/main/assets/genui/lumo-tokens.css", "app/src/main/assets/genui/lumo-tokens.css").first { File(it).isFile }).readText()
    private val home = ":where([data-page-id=home]) "
    private val rules = Regex("([^{}]+)\\{([^{}]*)\\}").findAll(homeCss.replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), ""))
        .map { it.groupValues[1].trim() to it.groupValues[2] }.toList()

    private fun rule(selector: String): String = rules.lastOrNull { it.first == selector }?.second ?: error("missing $selector")

    @Test fun homeRulesAreScopedSoAskKeepsItsStyles() {
        assertTrue(rules.size > 40)
        rules.forEach { (selector, _) -> selector.split(',').forEach { assertTrue(selector, it.startsWith(home)) } }
    }

    @Test fun everyHomeTextStyleIsALumoTypeToken() {
        val bodies = rules.joinToString("\n") { it.second }
        assertFalse("raw font-size", bodies.contains("font-size:"))
        val fonts = Regex("font:([^;]+)").findAll(bodies).map { it.groupValues[1] }.toList()
        assertTrue(fonts.size > 10)
        fonts.forEach { f ->
            val name = Regex("^var\\(--type-([\\w-]+)\\)$").find(f)?.groupValues?.get(1) ?: error("$f is not a LumoType token")
            assertTrue("--type-$name", tokensCss.contains("--type-$name:"))
        }
        rules.filter { it.second.contains("font:var(--type-") }.forEach { (selector, body) ->
            val name = Regex("font:var\\(--type-([\\w-]+)\\)").find(body)!!.groupValues[1]
            assertTrue("$selector tracks its type", body.contains("letter-spacing:var(--track-$name)"))
        }
    }

    @Test fun chromeComesFromSharedTokens() {
        rules.forEach { (selector, body) ->
            assertFalse("$selector: raw colour", Regex("#[0-9A-Fa-f]{3,8}\\b|rgba?\\(").containsMatchIn(body))
            Regex("border-radius:([^;]+)").findAll(body).forEach { assertTrue("$selector radius", it.groupValues[1].startsWith("var(--radius-")) }
            Regex("(?:^|;)(?:width|height|gap):([^;]+)").findAll(body).forEach { m ->
                assertFalse("$selector: raw size ${m.value}", Regex("^\\d+px$").matches(m.groupValues[1]))
            }
        }
    }

    @Test fun homeTargetsAreAtLeast44AndNoAllCapsKickers() {
        assertTrue(tokensCss.contains("--target:44px;"))
        listOf(".pill", ".plain,$home.page-chip", ".tc-pbody .pill").forEach {
            assertTrue(it, rule(home + it).contains("min-height:var(--target)"))
        }
        assertTrue(rule("$home.cue::after,$home.tc-chip::after").contains("height:var(--target)"))
        assertTrue(rule("$home.trip .tc-day").contains("text-transform:none"))
        assertFalse(homeCss.contains("text-transform:uppercase"))
    }

    @Test fun homeLayoutFixtureKeepsTheFocusActionWithItsSection() {
        val at = ZonedDateTime.now().plusMinutes(179).toOffsetDateTime().toString()
        val local = LocalHome(skills = listOf(SkillHit(Skill("test-event", "[Test] Workshop", listOf(SkillMatch(source = "calendar")), SkillShow("coming")),
            listOf(Item("test-workshop", "calendar", title = "[Test] A long workshop title that must leave room for its countdown", at = ZonedDateTime.parse(at).toInstant().toEpochMilli())))),
            focuses = listOf(FocusCard("test-clay", "[Test] Pottery workshop plans", "note", "[Test] Bring the clay tools"),
                FocusCard("test-loom", "[Test] Weaving class", "note", "[Test] Choose a pattern", pinned = false)))
        val cues = listOf("[Test] Open mail", "[Test] Open notes").map {
            MomentAction.AppCue(it, "test.app", prefill = MomentPrefill(""), reason = "[Test] Used at this hour")
        }
        val html = HomeRenderer.render(ZonedDateTime.now(), local, extras = HomeExtras(appsNow = cues))
        assertEquals(1, html.split("data-action=\"focus.add\"").size - 1)
        // Adding is a sibling of the scrollable tab list, so it doesn't disappear when tabs overflow.
        val tabsRow = html.substringAfter("class=\"section tabs-row\"").substringBefore("</div>")
        assertFalse(tabsRow.substringBefore("</nav>").contains("data-action=\"focus.add\""))
        assertTrue(tabsRow.substringAfter("</nav>").contains("aria-label=\"Add a focus\""))
        System.getenv("LUMO_HOME_HTML_FIXTURE")?.let { target ->
            val assets = listOf(File("src/main/assets/genui"), File("app/src/main/assets/genui")).first(File::isDirectory)
            val styles = listOf("components.css", "lumo-tokens.css", "glyphs.css", "lumo-glyphs.css").joinToString("\n") { File(assets, it).readText() }
            File(target).writeText(File(assets, "shell.html").readText().replace("{{CSS}}", styles).replace("{{CONTENT}}", html))
        }
    }

}
