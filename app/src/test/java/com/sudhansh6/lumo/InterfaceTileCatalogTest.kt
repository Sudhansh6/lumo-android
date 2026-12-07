package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class InterfaceTileCatalogTest {
    @Test
    fun everySchemaKindHasOneDefinitionAndParameterContract() {
        val entries = InterfaceTileCatalog.entries
        assertEquals(UiTileKind.entries, entries.map { it.kind })
        assertEquals(entries.size, entries.map { it.label }.distinct().size)
        assertEquals(
            mapOf(
                UiTileKind.APP_SHORTCUT to "package",
                UiTileKind.WEB_SHORTCUT to "url",
                UiTileKind.LUMO_ACTION to "actionId",
                UiTileKind.TIMER to "seconds"
            ),
            entries.filter { it.parameter != null }.associate { it.kind to it.parameter!!.key }
        )
        assertEquals(InterfaceTilePresentation.GROUP, InterfaceTileCatalog[UiTileKind.CONNECTIVITY].presentation)
        assertEquals(InterfaceTilePresentation.INDICATOR, InterfaceTileCatalog[UiTileKind.BATTERY].presentation)
        assertEquals(
            setOf(UiTileKind.BRIGHTNESS, UiTileKind.VOLUME),
            entries.filter { it.presentation == InterfaceTilePresentation.SLIDER }.map { it.kind }.toSet()
        )
    }

    @Test
    fun allKindsHaveAValidTileAndOnlyDeclaredParametersAreAccepted() {
        InterfaceTileCatalog.entries.forEach { definition ->
            val tile = UiTile("tile", definition.kind)
            val valid = when (definition.parameter) {
                UiTileParameter.PACKAGE -> tile.copy(packageName = "com.example.app")
                UiTileParameter.URL -> tile.copy(url = "https://example.com/docs")
                UiTileParameter.ACTION_ID -> tile.copy(actionId = UiDestination.ASK)
                UiTileParameter.SECONDS, null -> tile
            }
            val normalized = UiConfigValidator.normalizeTile(valid)
            assertEquals(definition.kind, normalized.kind)
            if (definition.parameter in setOf(UiTileParameter.PACKAGE, UiTileParameter.URL, UiTileParameter.ACTION_ID)) {
                val missing = assertThrows(IllegalArgumentException::class.java) { UiConfigValidator.normalizeTile(tile) }
                assertTrue(missing.message.orEmpty().endsWith("/${definition.parameter!!.key} is required."))
            }
            val extra = if (definition.parameter == UiTileParameter.SECONDS) valid.copy(actionId = UiDestination.HOME)
            else valid.copy(seconds = 60)
            assertThrows(IllegalArgumentException::class.java) { UiConfigValidator.normalizeTile(extra) }
        }
        assertEquals(300, UiConfigValidator.normalizeTile(UiTile("timer", UiTileKind.TIMER)).seconds)
        assertNotNull(InterfaceTileCatalog[UiTileKind.TIMER].parameter)
    }
}
