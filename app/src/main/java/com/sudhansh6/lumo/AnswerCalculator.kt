package com.sudhansh6.lumo

import java.math.BigDecimal
import java.math.MathContext

/** Decimal arithmetic only. % is postfix percent; powers associate right and bind before unary minus. */
internal object AnswerCalculator {
    private val mc = MathContext.DECIMAL128
    private val splitNumber = Regex("(?<=[0-9.])\\s+(?=[0-9.])")

    fun calculate(expression: String): BigDecimal? {
        if (expression.length > 180 || splitNumber.containsMatchIn(expression)) return null
        val text = expression.filterNot(Char::isWhitespace).replace('−', '-').replace('×', '*').replace('÷', '/')
        if (text.isEmpty() || text.length > 180 || text.any { it !in "0123456789.+-*/%^()" }) return null
        return try { Parser(text).run() } catch (_: IllegalArgumentException) { null } catch (_: ArithmeticException) { null }
    }

    private class Parser(val text: String) {
        var at = 0
        fun take(c: Char): Boolean = (text.getOrNull(at) == c).also { if (it) at++ }
        fun run(): BigDecimal = sum().also { require(at == text.length) }
        fun sum(): BigDecimal {
            var value = product()
            while (true) value = when {
                take('+') -> value.add(product(), mc)
                take('-') -> value.subtract(product(), mc)
                else -> return value
            }
        }
        fun product(): BigDecimal {
            var value = unary()
            while (true) value = when {
                take('*') -> value.multiply(unary(), mc)
                take('/') -> value.divide(unary(), mc)
                else -> return value
            }
        }
        fun unary(): BigDecimal = when {
            take('+') -> unary()
            take('-') -> unary().negate(mc)
            else -> power()
        }
        fun power(): BigDecimal {
            val value = percent()
            if (!take('^')) return value
            val exponent = unary().intValueExact()
            require(exponent in -100..100)
            return value.pow(exponent, mc)
        }
        fun percent(): BigDecimal {
            var value = atom()
            while (take('%')) value = value.movePointLeft(2)
            return value
        }
        fun atom(): BigDecimal {
            if (take('(')) return sum().also { require(take(')')) }
            val start = at
            while (text.getOrNull(at)?.let { it.isDigit() || it == '.' } == true) at++
            require(at > start && at - start <= 40)
            return text.substring(start, at).toBigDecimal(mc)
        }
    }
}

internal fun BigDecimal.answerText(): String = stripTrailingZeros().let {
    if (it.scale() in -40..40) it.toPlainString() else it.toEngineeringString()
}
