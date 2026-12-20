package ru.boboba.ryad

import android.graphics.Path
import android.graphics.RectF
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/**
 * Палитра «Бумага и чернила» — две таблицы, светлая и тёмная.
 *
 * Почему поля, а не константы: тема переключается на лету, и весь код
 * отрисовки читает `C.PAPER`/`C.INK` в момент рисования. Меняется только
 * содержимое токенов, а не способ обращения к ним — ни одна строка
 * в BoardView не должна знать, какая тема сейчас активна.
 *
 * Семантика токенов в обеих темах одна и та же:
 *  - PAPER…PAPER4 — поверхности от фона к «приподнятым» плашкам;
 *  - INK — чернила: текст, рамки, заливка главных кнопок;
 *  - SOFT/MUTED — вторичный текст, засечки, контуры «пустых» звёзд;
 *  - SHADOW — затемнение под объектом (тень, скрим). Отдельный токен
 *    понадобился потому, что раньше тень рисовалась через INK: в светлой
 *    теме это одно и то же, а в тёмной INK светлый, и «тень» из светлых
 *    пятен под карточками выглядела как подсветка. Тень обязана остаться
 *    тёмной в любой теме;
 *  - FLASH — цвет вспышки-оверлея. Тоже был C.PAPER: в тёмной теме вспышка
 *    цветом тёмной бумаги не вспыхивала, а гасила экран.
 */
object C {
    /** Значения ключа "theme" в SharedPreferences. */
    const val LIGHT = 0
    const val DARK = 1
    const val SYSTEM = 2

    private class Pal(
        val paper: Int,
        val paper2: Int,
        val paper3: Int,
        val paper4: Int,
        val ink: Int,
        val soft: Int,
        val muted: Int,
        val accent: Int,
        val dim: Int,
        val shadow: Int,
        val flash: Int,
        val tile: IntArray,
    )

    private val lightPal = Pal(
        paper = 0xFFF1E9DC.toInt(),
        paper2 = 0xFFE7DDCC.toInt(),
        paper3 = 0xFFE4D9C7.toInt(),
        paper4 = 0xFFD8CBB6.toInt(),
        ink = 0xFF17130E.toInt(),
        soft = 0xFF8B7F6F.toInt(),
        muted = 0xFF9A8E7C.toInt(),
        accent = 0xFFF2B33D.toInt(),
        dim = 0x3317130E,
        shadow = 0xFF17130E.toInt(),
        flash = 0xFFF1E9DC.toInt(),
        tile = intArrayOf(
            0xFFE4572E.toInt(),
            0xFFF2B33D.toInt(),
            0xFF2E8B6F.toInt(),
            0xFF2D6CDF.toInt(),
            0xFF8B5CF6.toInt(),
            0xFFE0568B.toInt(),
        ),
    )

    /* Тёмная тема — та же бумага, только выключен свет: фон почти чёрный
       с коричневым подтоном, чернила тёплые светлые (не белые — чистый
       белый на тёмной бумаге выглядит как подсветка).
       Фишки пришлось осветлить: исходные цвета рассчитаны на светлую
       бумагу, и, например, тёмно-зелёная #2E8B6F на фоне #16120D давала
       контраст около 2:1 — фишка сливалась с полем. Оттенки и порядок
       прежние, поднята только светлота: все шесть держат не ниже 3:1
       к фону (проверяется в SelfTest, секция 9). */
    private val darkPal = Pal(
        paper = 0xFF16120D.toInt(),
        paper2 = 0xFF221C14.toInt(),
        paper3 = 0xFF2B2419.toInt(),
        paper4 = 0xFF332C20.toInt(),
        ink = 0xFFF2E9DA.toInt(),
        soft = 0xFFA99B86.toInt(),
        muted = 0xFF8F8272.toInt(),
        accent = 0xFFF2B33D.toInt(),
        dim = 0x33F2E9DA,
        shadow = 0xFF000000.toInt(),
        flash = 0xFF4A4133.toInt(),
        tile = intArrayOf(
            0xFFFF6B45.toInt(),
            0xFFF0C05A.toInt(),
            0xFF3FD0A0.toInt(),
            0xFF6A9DFF.toInt(),
            0xFFB08CFF.toInt(),
            0xFFFF86B4.toInt(),
        ),
    )

    var PAPER = lightPal.paper
        private set
    var PAPER2 = lightPal.paper2
        private set
    var PAPER3 = lightPal.paper3
        private set
    var PAPER4 = lightPal.paper4
        private set
    var INK = lightPal.ink
        private set
    var SOFT = lightPal.soft
        private set
    var MUTED = lightPal.muted
        private set
    var ACCENT = lightPal.accent
        private set
    var DIM = lightPal.dim
        private set
    var SHADOW = lightPal.shadow
        private set
    var FLASH = lightPal.flash
        private set

    /** Шесть фишек. Массив один и тот же, меняется только содержимое:
     *  так ссылка на него остаётся валидной в эффектах и в кэше. */
    val TILE = IntArray(6) { lightPal.tile[it] }

    /** Активна тёмная палитра. */
    var dark = false
        private set

    /**
     * Чистый доступ к таблицам — для проверки контрастов в SelfTest.
     *
     * Почему отдельные функции, а не переключение живой палитры: SelfTest
     * идёт в фоновом потоке, и setDark() из него перекрашивал бы экран
     * прямо под отрисовкой; а если проверка упала бы между переключением
     * и возвратом, палитра осталась бы перевёрнутой до перезапуска.
     */
    fun paperOf(dark: Boolean) = if (dark) darkPal.paper else lightPal.paper

    fun inkOf(dark: Boolean) = if (dark) darkPal.ink else lightPal.ink

    fun tileOf(dark: Boolean, i: Int) = if (dark) darkPal.tile[i] else lightPal.tile[i]

    /**
     * Переключить палитру. Вызывается только из BoardView при смене темы:
     * палитра — глобальное состояние, и менять её из отрисовки нельзя.
     */
    fun setDark(d: Boolean) {
        if (d == dark) return
        val p = if (d) darkPal else lightPal
        PAPER = p.paper
        PAPER2 = p.paper2
        PAPER3 = p.paper3
        PAPER4 = p.paper4
        INK = p.ink
        SOFT = p.soft
        MUTED = p.muted
        ACCENT = p.accent
        DIM = p.dim
        SHADOW = p.shadow
        FLASH = p.flash
        for (i in TILE.indices) TILE[i] = p.tile[i]
        dark = d
    }
}

object Ease {
    fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

    fun outCubic(t: Float): Float {
        val u = 1f - t
        return 1f - u * u * u
    }

    fun inOutCubic(t: Float): Float =
        if (t < 0.5f) 4f * t * t * t else 1f - (-2f * t + 2f).pow(3) / 2f

    fun outBack(t: Float): Float {
        val c1 = 1.70158f
        val c3 = c1 + 1f
        val u = t - 1f
        return 1f + c3 * u * u * u + c1 * u * u
    }

    fun outElastic(t: Float): Float {
        if (t <= 0f) return 0f
        if (t >= 1f) return 1f
        val c4 = (2.0 * PI / 3.0).toFloat()
        return 2f.pow(-10f * t) * sin((t * 10f - 0.75f) * c4) + 1f
    }

    fun smoothstep(a: Float, b: Float, x: Float): Float {
        if (b <= a) return if (x < a) 0f else 1f
        val t = ((x - a) / (b - a)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    fun pop(t: Float): Float = if (t < 0.5f) outCubic(t * 2f) * 1.12f else 1.12f - 0.12f * ((t - 0.5f) * 2f)
}

/**
 * Шесть фигур в системе координат 100×100.
 * Разные по форме, а не только по цвету — поле читается и при цветовой слепоте.
 */
object Art {
    val paths: Array<Path> = arrayOf(
        // 0 треугольник
        Path().apply {
            moveTo(50f, 14f); lineTo(85f, 80f); lineTo(15f, 80f); close()
        },
        // 1 квадрат
        Path().apply {
            addRoundRect(RectF(17f, 17f, 83f, 83f), 13f, 13f, Path.Direction.CW)
        },
        // 2 круг
        Path().apply {
            addCircle(50f, 50f, 33f, Path.Direction.CW)
        },
        // 3 шестиугольник
        Path().apply {
            moveTo(50f, 9f); lineTo(85f, 29.5f); lineTo(85f, 70.5f)
            lineTo(50f, 91f); lineTo(15f, 70.5f); lineTo(15f, 29.5f); close()
        },
        // 4 искра
        Path().apply {
            moveTo(50f, 7f)
            cubicTo(57f, 34f, 66f, 43f, 93f, 50f)
            cubicTo(66f, 57f, 57f, 66f, 50f, 93f)
            cubicTo(43f, 66f, 34f, 57f, 7f, 50f)
            cubicTo(34f, 43f, 43f, 34f, 50f, 7f)
            close()
        },
        // 5 кольцо (рисуется обводкой)
        Path().apply {
            addCircle(50f, 50f, 30f, Path.Direction.CW)
        },
    )

    const val RING_TYPE = 5
    const val RING_STROKE = 15f
}
