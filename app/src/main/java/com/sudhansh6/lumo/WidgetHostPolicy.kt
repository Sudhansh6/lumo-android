package com.sudhansh6.lumo

import java.util.Locale

internal data class WidgetIdentity(val pkg: String, val component: String)
internal data class WidgetOption(val identity: WidgetIdentity, val label: String)
internal data class WidgetEvidence(val pkg: String, val ms: Long)
internal data class WidgetPlacement(val id: Int, val provider: WidgetIdentity, val focus: String?)
internal enum class WidgetStep { BIND, CONFIGURE }
internal enum class WidgetNext { IGNORE, CANCEL, CONFIGURE, SAVE }
internal data class WidgetAdd(val placement: WidgetPlacement, val step: WidgetStep)

internal object WidgetHostPolicy {
    private const val MAX_AGE = 60 * 60 * 1000L
    private const val MAX_OPTIONS = 4

    fun suggestions(catalog: List<WidgetOption>, evidence: List<WidgetEvidence>, now: Long, unlocked: Boolean): List<WidgetOption> {
        if (!unlocked || now < 0) return emptyList()
        val byPackage = catalog.distinctBy { it.identity }.sortedWith(
            compareBy({ it.label.lowercase(Locale.ROOT) }, { it.identity.component })
        ).groupBy { it.identity.pkg }
        val cutoff = (now - MAX_AGE).coerceAtLeast(0)
        return evidence.asSequence().filter { it.ms in cutoff..now }.sortedByDescending { it.ms }
            .map { it.pkg }.distinct().flatMap { byPackage[it].orEmpty().asSequence() }.take(MAX_OPTIONS).toList()
    }

    fun complete(add: WidgetAdd?, step: WidgetStep, returned: Int?, approved: Boolean, actual: WidgetIdentity?,
        configure: Boolean, unlocked: Boolean, validScope: Boolean): WidgetNext {
        if (add == null || add.step != step) return WidgetNext.IGNORE
        if (!approved || !unlocked || !validScope || returned != null && returned != add.placement.id || actual != add.placement.provider)
            return WidgetNext.CANCEL
        return if (step == WidgetStep.BIND && configure) WidgetNext.CONFIGURE else WidgetNext.SAVE
    }
}
