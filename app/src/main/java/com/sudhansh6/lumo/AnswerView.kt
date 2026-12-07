package com.sudhansh6.lumo

import android.content.Intent
import android.provider.AlarmClock
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * An instant value uses the existing Lumo field, group and pill components, with no WebView/model startup. The
 * result leads ("100 USD = 364.10 QAR", then source · as-of), so it shows even with the keyboard up; the inputs
 * follow as one compact row of small fields.
 */
@Composable
internal fun AnswerView(answer: InstantAnswer, rates: AnswerRateTable?, now: Instant) {
    val context = LocalContext.current
    var first by remember { mutableStateOf(when (answer) {
        is InstantAnswer.Calculation -> answer.expression
        is InstantAnswer.Conversion -> answer.amount.answerText()
        is InstantAnswer.CurrencyValue -> answer.amount.answerText()
        is InstantAnswer.Clock -> answer.city
        is InstantAnswer.Timer -> answer.amount.answerText()
    }) }
    var from by remember { mutableStateOf(when (answer) {
        is InstantAnswer.Conversion -> answer.from.id
        is InstantAnswer.CurrencyValue -> answer.from
        is InstantAnswer.Clock -> answer.comparedCity
        is InstantAnswer.Timer -> answer.unit.id
        else -> ""
    }) }
    var to by remember { mutableStateOf(when (answer) {
        is InstantAnswer.Conversion -> answer.to.id
        is InstantAnswer.CurrencyValue -> answer.to
        else -> ""
    }) }
    var evaluated by remember(answer, first, from, to, rates, now) { mutableStateOf<InstantAnswer?>(null) }
    var pending by remember(answer, first, from, to, rates, now) { mutableStateOf(true) }
    LaunchedEffect(answer, first, from, to, rates, now) {
        evaluated = withContext(Dispatchers.Default) { when (answer) {
            is InstantAnswer.Calculation -> Answers.calc(first)
            is InstantAnswer.Conversion -> Answers.convert(first, from, to)
            is InstantAnswer.CurrencyValue -> Answers.fxConvert(first, from, to, rates, now)
            is InstantAnswer.Clock -> Answers.timeIn(first, from, now)
            is InstantAnswer.Timer -> Answers.timer(first, from)
        } }
        pending = false
    }
    val edited = evaluated
    LumoComponents.InsetGroup {
        Column(Modifier.fillMaxWidth().padding(LumoSpace.inset), verticalArrangement = Arrangement.spacedBy(LumoSpace.compact)) {
            val result = when (edited) {
                is InstantAnswer.Calculation -> "= ${edited.value.answerText()}"
                is InstantAnswer.Conversion -> "${edited.amount.answerText()} ${edited.from.id} = ${edited.value.answerText()} ${edited.to.id}"
                is InstantAnswer.CurrencyValue -> edited.value?.let { "${edited.amount.answerText()} ${edited.from} = ${AnswerCurrency.display(it, edited.to)} ${edited.to}" }
                    ?: if (rates == null) "Rates aren't downloaded yet. Connect to the internet; they'll refresh automatically."
                    else "No cached rate for this currency. Choose another currency."
                is InstantAnswer.Clock -> "${AnswerTime.time(edited.zone, now)} · ${AnswerTime.offset(edited.zone, now)}"
                is InstantAnswer.Timer -> "${edited.amount.answerText()} ${edited.unit.id}"
                null -> if (pending) "" else "Enter a valid ${when (answer) {
                    is InstantAnswer.Calculation -> "expression"
                    is InstantAnswer.Clock -> "city or IANA time zone"
                    is InstantAnswer.CurrencyValue -> "amount and currency codes"
                    else -> "amount and units"
                }}."
            }
            val missing = edited == null || edited is InstantAnswer.CurrencyValue && edited.value == null
            Text(result, style = if (missing) LumoType.body else LumoType.title2, color = LumoPalette.Label)
            when (edited) {
                is InstantAnswer.CurrencyValue -> if (edited.value != null && edited.from != edited.to) {
                    Text("${AnswerCurrency.SOURCE} · as of ${rates?.asOf(edited.from, edited.to)}${if (rates?.stale(edited.from, edited.to, now) == true) " · stale" else ""}",
                        style = LumoType.footnote, color = LumoPalette.Label2)
                }
                is InstantAnswer.Clock -> {
                    Text("${AnswerTime.differenceText(edited.comparedZone, edited.zone, now)} · ${edited.comparedCity}", style = LumoType.subhead, color = LumoPalette.Label2)
                    Text("Device clock · as of ${AnswerTime.time(edited.comparedZone, now)} ${AnswerTime.offset(edited.comparedZone, now)}", style = LumoType.footnote, color = LumoPalette.Label2)
                }
                else -> Unit
            }
            // The inputs: one compact row (amount, from, to), each editable in place.
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(LumoSpace.small)) {
                AnswerField(when (answer) {
                    is InstantAnswer.Calculation -> "Expression"
                    is InstantAnswer.Clock -> "City or time zone"
                    else -> "Amount"
                }, first, { first = it }, Modifier.weight(if (answer is InstantAnswer.Calculation || answer is InstantAnswer.Clock) 2f else 1.4f),
                    numeric = answer !is InstantAnswer.Calculation && answer !is InstantAnswer.Clock)
                if (answer !is InstantAnswer.Calculation) AnswerField(when (answer) {
                    is InstantAnswer.Clock -> "Compare with"
                    is InstantAnswer.Timer -> "Unit"
                    else -> "From"
                }, from, { from = it }, Modifier.weight(1f))
                if (answer is InstantAnswer.Conversion || answer is InstantAnswer.CurrencyValue) AnswerField("To", to, { to = it }, Modifier.weight(1f))
            }
            when (edited) {
                is InstantAnswer.Timer -> LumoComponents.PillButton("Start timer", LumoComponents.PillVariant.Secondary, {
                    try {
                        context.startActivity(Intent(AlarmClock.ACTION_SET_TIMER).putExtra(AlarmClock.EXTRA_LENGTH, edited.seconds)
                            .putExtra(AlarmClock.EXTRA_SKIP_UI, false).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    } catch (failure: Exception) {
                        LumoLog.record(LogEvent.APP_LAUNCH_FAILED, failure = failure)
                        Toast.makeText(context, "No clock app can set a timer.", Toast.LENGTH_SHORT).show()
                    }
                }, modifier = Modifier.fillMaxWidth(), leadingIcon = LumoIcons.timer)
                else -> Unit
            }
        }
    }
}

@Composable
private fun AnswerField(label: String, value: String, change: (String) -> Unit, modifier: Modifier, numeric: Boolean = false) {
    Column(modifier) {
        Text(label, style = LumoType.caption, color = LumoPalette.Label2, maxLines = 1)
        LumoTextFields.BasicTextField(value, { change(it.take(180)) },
            modifier = Modifier.fillMaxWidth().heightIn(min = LumoSpace.rowHeight).semantics { contentDescription = label }.padding(vertical = LumoSpace.tight),
            textStyle = LumoType.body.copy(color = LumoPalette.Tint), singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = if (numeric) KeyboardType.Decimal else KeyboardType.Text))
    }
}
