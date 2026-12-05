package dev.phoneagent.app.tools

import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.security.SecureRandom
import java.util.Locale
import kotlin.math.PI
import kotlin.math.E
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

object LocalUtilitiesHelper {
    private val rng = SecureRandom()

    fun evaluateMath(expression: String): Result<Double> = runCatching {
        val clean = expression.trim()
        require(clean.isNotEmpty() && clean.length <= 512) { "Expression is empty or too long" }
        MathParser(clean).parse()
    }

    private enum class UnitCategory {
        LENGTH,
        MASS,
        TEMPERATURE,
        VOLUME,
        SPEED,
        AREA,
        DATA,
        TIME,
        ENERGY,
        PRESSURE,
        ANGLE,
    }

    private data class UnitSpec(val category: UnitCategory, val toBaseFactor: Double)

    private val UNITS: Map<String, UnitSpec> = mapOf(
        // Length -> meters
        "m" to UnitSpec(UnitCategory.LENGTH, 1.0),
        "meter" to UnitSpec(UnitCategory.LENGTH, 1.0),
        "meters" to UnitSpec(UnitCategory.LENGTH, 1.0),
        "km" to UnitSpec(UnitCategory.LENGTH, 1000.0),
        "kilometer" to UnitSpec(UnitCategory.LENGTH, 1000.0),
        "kilometers" to UnitSpec(UnitCategory.LENGTH, 1000.0),
        "cm" to UnitSpec(UnitCategory.LENGTH, 0.01),
        "mm" to UnitSpec(UnitCategory.LENGTH, 0.001),
        "mi" to UnitSpec(UnitCategory.LENGTH, 1609.344),
        "mile" to UnitSpec(UnitCategory.LENGTH, 1609.344),
        "miles" to UnitSpec(UnitCategory.LENGTH, 1609.344),
        "yd" to UnitSpec(UnitCategory.LENGTH, 0.9144),
        "yard" to UnitSpec(UnitCategory.LENGTH, 0.9144),
        "yards" to UnitSpec(UnitCategory.LENGTH, 0.9144),
        "ft" to UnitSpec(UnitCategory.LENGTH, 0.3048),
        "foot" to UnitSpec(UnitCategory.LENGTH, 0.3048),
        "feet" to UnitSpec(UnitCategory.LENGTH, 0.3048),
        "in" to UnitSpec(UnitCategory.LENGTH, 0.0254),
        "inch" to UnitSpec(UnitCategory.LENGTH, 0.0254),
        "inches" to UnitSpec(UnitCategory.LENGTH, 0.0254),
        "nmi" to UnitSpec(UnitCategory.LENGTH, 1852.0),

        // Mass -> kilograms
        "kg" to UnitSpec(UnitCategory.MASS, 1.0),
        "kilogram" to UnitSpec(UnitCategory.MASS, 1.0),
        "kilograms" to UnitSpec(UnitCategory.MASS, 1.0),
        "g" to UnitSpec(UnitCategory.MASS, 0.001),
        "gram" to UnitSpec(UnitCategory.MASS, 0.001),
        "grams" to UnitSpec(UnitCategory.MASS, 0.001),
        "mg" to UnitSpec(UnitCategory.MASS, 1e-6),
        "lb" to UnitSpec(UnitCategory.MASS, 0.45359237),
        "lbs" to UnitSpec(UnitCategory.MASS, 0.45359237),
        "pound" to UnitSpec(UnitCategory.MASS, 0.45359237),
        "pounds" to UnitSpec(UnitCategory.MASS, 0.45359237),
        "oz" to UnitSpec(UnitCategory.MASS, 0.028349523125),
        "ounce" to UnitSpec(UnitCategory.MASS, 0.028349523125),
        "ounces" to UnitSpec(UnitCategory.MASS, 0.028349523125),
        "ton" to UnitSpec(UnitCategory.MASS, 907.18474),
        "tonne" to UnitSpec(UnitCategory.MASS, 1000.0),

        // Temperature (special handling)
        "c" to UnitSpec(UnitCategory.TEMPERATURE, 1.0),
        "celsius" to UnitSpec(UnitCategory.TEMPERATURE, 1.0),
        "f" to UnitSpec(UnitCategory.TEMPERATURE, 1.0),
        "fahrenheit" to UnitSpec(UnitCategory.TEMPERATURE, 1.0),
        "k" to UnitSpec(UnitCategory.TEMPERATURE, 1.0),
        "kelvin" to UnitSpec(UnitCategory.TEMPERATURE, 1.0),

        // Volume -> liters
        "l" to UnitSpec(UnitCategory.VOLUME, 1.0),
        "liter" to UnitSpec(UnitCategory.VOLUME, 1.0),
        "liters" to UnitSpec(UnitCategory.VOLUME, 1.0),
        "ml" to UnitSpec(UnitCategory.VOLUME, 0.001),
        "gal" to UnitSpec(UnitCategory.VOLUME, 3.785411784),
        "gallon" to UnitSpec(UnitCategory.VOLUME, 3.785411784),
        "gallons" to UnitSpec(UnitCategory.VOLUME, 3.785411784),
        "qt" to UnitSpec(UnitCategory.VOLUME, 0.946352946),
        "pt" to UnitSpec(UnitCategory.VOLUME, 0.473176473),
        "cup" to UnitSpec(UnitCategory.VOLUME, 0.2365882365),
        "cups" to UnitSpec(UnitCategory.VOLUME, 0.2365882365),
        "floz" to UnitSpec(UnitCategory.VOLUME, 0.0295735296),
        "tbsp" to UnitSpec(UnitCategory.VOLUME, 0.0147867648),
        "tsp" to UnitSpec(UnitCategory.VOLUME, 0.0049289216),

        // Speed -> m/s
        "m/s" to UnitSpec(UnitCategory.SPEED, 1.0),
        "mps" to UnitSpec(UnitCategory.SPEED, 1.0),
        "km/h" to UnitSpec(UnitCategory.SPEED, 1.0 / 3.6),
        "kmh" to UnitSpec(UnitCategory.SPEED, 1.0 / 3.6),
        "kph" to UnitSpec(UnitCategory.SPEED, 1.0 / 3.6),
        "mph" to UnitSpec(UnitCategory.SPEED, 0.44704),
        "knot" to UnitSpec(UnitCategory.SPEED, 0.514444),
        "knots" to UnitSpec(UnitCategory.SPEED, 0.514444),

        // Area -> m^2
        "m2" to UnitSpec(UnitCategory.AREA, 1.0),
        "sqm" to UnitSpec(UnitCategory.AREA, 1.0),
        "km2" to UnitSpec(UnitCategory.AREA, 1_000_000.0),
        "sqkm" to UnitSpec(UnitCategory.AREA, 1_000_000.0),
        "sqft" to UnitSpec(UnitCategory.AREA, 0.09290304),
        "ft2" to UnitSpec(UnitCategory.AREA, 0.09290304),
        "acre" to UnitSpec(UnitCategory.AREA, 4046.8564224),
        "acres" to UnitSpec(UnitCategory.AREA, 4046.8564224),
        "ha" to UnitSpec(UnitCategory.AREA, 10_000.0),
        "hectare" to UnitSpec(UnitCategory.AREA, 10_000.0),

        // Data (IEC/SI decimal bytes -> bytes)
        "b" to UnitSpec(UnitCategory.DATA, 1.0),
        "byte" to UnitSpec(UnitCategory.DATA, 1.0),
        "bytes" to UnitSpec(UnitCategory.DATA, 1.0),
        "kb" to UnitSpec(UnitCategory.DATA, 1024.0),
        "mb" to UnitSpec(UnitCategory.DATA, 1024.0 * 1024.0),
        "gb" to UnitSpec(UnitCategory.DATA, 1024.0 * 1024.0 * 1024.0),
        "tb" to UnitSpec(UnitCategory.DATA, 1024.0 * 1024.0 * 1024.0 * 1024.0),
        "bit" to UnitSpec(UnitCategory.DATA, 0.125),

        // Time -> seconds
        "ms" to UnitSpec(UnitCategory.TIME, 0.001),
        "s" to UnitSpec(UnitCategory.TIME, 1.0),
        "sec" to UnitSpec(UnitCategory.TIME, 1.0),
        "second" to UnitSpec(UnitCategory.TIME, 1.0),
        "seconds" to UnitSpec(UnitCategory.TIME, 1.0),
        "min" to UnitSpec(UnitCategory.TIME, 60.0),
        "minute" to UnitSpec(UnitCategory.TIME, 60.0),
        "minutes" to UnitSpec(UnitCategory.TIME, 60.0),
        "h" to UnitSpec(UnitCategory.TIME, 3600.0),
        "hr" to UnitSpec(UnitCategory.TIME, 3600.0),
        "hour" to UnitSpec(UnitCategory.TIME, 3600.0),
        "hours" to UnitSpec(UnitCategory.TIME, 3600.0),
        "day" to UnitSpec(UnitCategory.TIME, 86400.0),
        "days" to UnitSpec(UnitCategory.TIME, 86400.0),
        "week" to UnitSpec(UnitCategory.TIME, 604800.0),
        "weeks" to UnitSpec(UnitCategory.TIME, 604800.0),

        // Energy -> joules
        "j" to UnitSpec(UnitCategory.ENERGY, 1.0),
        "kj" to UnitSpec(UnitCategory.ENERGY, 1000.0),
        "cal" to UnitSpec(UnitCategory.ENERGY, 4.184),
        "kcal" to UnitSpec(UnitCategory.ENERGY, 4184.0),
        "wh" to UnitSpec(UnitCategory.ENERGY, 3600.0),
        "kwh" to UnitSpec(UnitCategory.ENERGY, 3_600_000.0),

        // Pressure -> pascal
        "pa" to UnitSpec(UnitCategory.PRESSURE, 1.0),
        "kpa" to UnitSpec(UnitCategory.PRESSURE, 1000.0),
        "bar" to UnitSpec(UnitCategory.PRESSURE, 100_000.0),
        "psi" to UnitSpec(UnitCategory.PRESSURE, 6894.757293),
        "atm" to UnitSpec(UnitCategory.PRESSURE, 101_325.0),

        // Angle -> degrees
        "deg" to UnitSpec(UnitCategory.ANGLE, 1.0),
        "degree" to UnitSpec(UnitCategory.ANGLE, 1.0),
        "degrees" to UnitSpec(UnitCategory.ANGLE, 1.0),
        "rad" to UnitSpec(UnitCategory.ANGLE, 180.0 / PI),
        "radian" to UnitSpec(UnitCategory.ANGLE, 180.0 / PI),
        "radians" to UnitSpec(UnitCategory.ANGLE, 180.0 / PI),
    )

    fun convertUnit(value: Double, fromUnit: String, toUnit: String): Result<Double> = runCatching {
        val fromKey = normalizeUnit(fromUnit)
        val toKey = normalizeUnit(toUnit)
        val fromSpec = UNITS[fromKey] ?: error("Unknown unit: $fromUnit")
        val toSpec = UNITS[toKey] ?: error("Unknown unit: $toUnit")
        require(fromSpec.category == toSpec.category) {
            "Incompatible unit categories: $fromUnit vs $toUnit"
        }
        if (fromSpec.category == UnitCategory.TEMPERATURE) {
            val celsius = when (fromKey) {
                "c", "celsius" -> value
                "f", "fahrenheit" -> (value - 32.0) * 5.0 / 9.0
                "k", "kelvin" -> value - 273.15
                else -> error("Unsupported temperature unit")
            }
            when (toKey) {
                "c", "celsius" -> celsius
                "f", "fahrenheit" -> celsius * 9.0 / 5.0 + 32.0
                "k", "kelvin" -> celsius + 273.15
                else -> error("Unsupported temperature unit")
            }
        } else {
            val baseValue = value * fromSpec.toBaseFactor
            baseValue / toSpec.toBaseFactor
        }
    }

    private fun normalizeUnit(raw: String): String =
        raw.trim().lowercase(Locale.US)
            .replace("°", "")
            .replace("²", "2")
            .replace(" ", "")

    fun randomUtility(
        mode: String,
        count: Int = 1,
        sides: Int = 6,
        min: Int = 1,
        max: Int = 100,
        choices: List<String> = emptyList(),
    ): ToolExecutionResult {
        val cleanMode = mode.trim().lowercase(Locale.US)
        return when (cleanMode) {
            "coin", "flip", "coin_flip" -> {
                val n = count.coerceIn(1, 20)
                val flips = List(n) { if (rng.nextBoolean()) "Heads" else "Tails" }
                ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject {
                        put("flips", buildJsonArray { flips.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } })
                    },
                    displaySummary = "Coin flip: ${flips.joinToString(", ")}",
                    usedBackend = "Local",
                )
            }

            "dice", "roll" -> {
                val n = count.coerceIn(1, 30)
                val s = sides.coerceIn(2, 1000)
                val rolls = List(n) { rng.nextInt(s) + 1 }
                val total = rolls.sum()
                ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject {
                        put("sides", s)
                        put("rolls", buildJsonArray { rolls.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } })
                        put("total", total)
                    },
                    displaySummary = "Rolled ${n}d$s: ${rolls.joinToString(", ")} (total $total)",
                    usedBackend = "Local",
                )
            }

            "number", "range", "random_number" -> {
                val low = minOf(min, max)
                val high = maxOf(min, max)
                val span = (high.toLong() - low.toLong() + 1L).coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
                val value = low + rng.nextInt(span)
                ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject {
                        put("min", low)
                        put("max", high)
                        put("value", value)
                    },
                    displaySummary = "Random ($low..$high): $value",
                    usedBackend = "Local",
                )
            }

            "pick", "choose", "shuffle" -> {
                val cleanChoices = choices.map { it.trim() }.filter { it.isNotEmpty() }
                if (cleanChoices.isEmpty()) {
                    return ToolExecutionResult(
                        ok = false,
                        output = buildJsonObject { put("error", "Provide a non-empty list of choices") },
                        displaySummary = "No choices provided",
                        usedBackend = "Local",
                    )
                }
                val shuffled = cleanChoices.shuffled(rng)
                val picked = shuffled.first()
                ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject {
                        put("picked", picked)
                        put("shuffled", buildJsonArray { shuffled.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } })
                    },
                    displaySummary = if (cleanMode == "shuffle") {
                        "Shuffled: ${shuffled.joinToString(", ")}"
                    } else {
                        "Picked: $picked"
                    },
                    usedBackend = "Local",
                )
            }

            else -> ToolExecutionResult(
                ok = false,
                output = buildJsonObject { put("error", "Unsupported random mode: $mode (use coin, dice, number, pick, shuffle)") },
                displaySummary = "Unsupported random mode: $mode",
                usedBackend = "Local",
            )
        }
    }

    private class MathParser(private val s: String) {
        private var pos = -1
        private var ch = 0

        fun parse(): Double {
            nextChar()
            val x = parseExpression()
            require(pos >= s.length) { "Unexpected character '${ch.toChar()}' at position $pos" }
            require(!x.isNaN() && !x.isInfinite()) { "Math error (division by zero or out of range)" }
            return x
        }

        private fun nextChar() {
            ch = if (++pos < s.length) s[pos].code else -1
        }

        private fun eat(charToEat: Int): Boolean {
            while (ch == ' '.code) nextChar()
            if (ch == charToEat) {
                nextChar()
                return true
            }
            return false
        }

        private fun parseExpression(): Double {
            var x = parseTerm()
            while (true) {
                when {
                    eat('+'.code) -> x += parseTerm()
                    eat('-'.code) -> x -= parseTerm()
                    else -> return x
                }
            }
        }

        private fun parseTerm(): Double {
            var x = parseFactor()
            while (true) {
                when {
                    eat('*'.code) -> x *= parseFactor()
                    eat('/'.code) -> x /= parseFactor()
                    eat('%'.code) -> x %= parseFactor()
                    else -> return x
                }
            }
        }

        private fun parseFactor(): Double {
            if (eat('+'.code)) return parseFactor()
            if (eat('-'.code)) return -parseFactor()
            var x: Double
            val startPos = pos
            if (eat('('.code)) {
                x = parseExpression()
                require(eat(')'.code)) { "Missing closing ')'" }
            } else if (ch in '0'.code..'9'.code || ch == '.'.code) {
                while (ch in '0'.code..'9'.code || ch == '.'.code) nextChar()
                x = s.substring(startPos, pos).toDouble()
            } else if (ch in 'a'.code..'z'.code || ch in 'A'.code..'Z'.code) {
                while (ch in 'a'.code..'z'.code || ch in 'A'.code..'Z'.code || ch in '0'.code..'9'.code) nextChar()
                val name = s.substring(startPos, pos).lowercase(Locale.US)
                if (name == "pi") {
                    x = PI
                } else if (name == "e") {
                    x = E
                } else {
                    require(eat('('.code)) { "Expected '(' after function $name" }
                    val arg = parseExpression()
                    require(eat(')'.code)) { "Missing ')' after $name(" }
                    x = when (name) {
                        "sqrt" -> sqrt(arg)
                        "sin" -> sin(Math.toRadians(arg))
                        "cos" -> cos(Math.toRadians(arg))
                        "tan" -> tan(Math.toRadians(arg))
                        "abs" -> abs(arg)
                        "ln" -> ln(arg)
                        "log" -> log10(arg)
                        "round" -> round(arg)
                        "floor" -> floor(arg)
                        "ceil" -> ceil(arg)
                        else -> error("Unknown function: $name")
                    }
                }
            } else {
                error("Unexpected character: '${if (ch >= 0) ch.toChar() else '?'}'")
            }
            if (eat('^'.code)) x = x.pow(parseFactor())
            return x
        }
    }
}
