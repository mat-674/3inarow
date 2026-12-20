package ru.boboba.ryad

/**
 * Сложность следующего уровня — выбор игрока, а не скрытая подкрутка.
 *
 * Три состояния: легче / так же / сложнее предыдущего. Это не «режим
 * сложности» с отдельной веткой контента, а сдвиг уже существующих
 * параметров генерации: цели и числа ходов.
 *
 * Почему именно так, а не адаптивная сложность «под игрока»: скрытая
 * подстройка — это ровно тот приём, которым коммерческие игры удерживают
 * внимание. Здесь ручка на виду, игрок сам решает, и результат сразу
 * отражается в цифрах на экране. Самоопределение в выборе вызова —
 * то, что нужно для удовольствия; навязанный баланс — нет.
 */
enum class Difficulty(val delta: Int, val label: Int) {
    EASIER(-1, R.string.easier),
    SAME(0, R.string.normal),
    HARDER(1, R.string.harder);

    companion object {
        fun of(delta: Int): Difficulty =
            entries.firstOrNull { it.delta == delta } ?: SAME

        /** Следующая по кругу — для переключения одним тапом. */
        fun next(current: Difficulty): Difficulty = when (current) {
            EASIER -> SAME
            SAME -> HARDER
            HARDER -> EASIER
        }
    }
}

/**
 * Как выбор сложности превращается в параметры уровня.
 *
 * Запас по цели и запас по ходам двигаем в разные стороны: «сложнее» —
 * цель выше и ходов меньше, «легче» — наоборот. Меняем обе ручки сразу,
 * потому что сдвиг только одной даёт слабо заметную разницу: цель +18%
 * при том же числе ходов ощущается почти так же.
 */
object DifficultyTuning {

    /** Множитель доли цели. 1.0 — как в обычном плане. */
    fun targetFactor(d: Difficulty): Float = when (d) {
        Difficulty.EASIER -> 0.82f
        Difficulty.SAME -> 1.0f
        Difficulty.HARDER -> 1.18f
    }

    /** Прибавка к числу ходов. */
    fun movesBonus(d: Difficulty): Int = when (d) {
        Difficulty.EASIER -> 2
        Difficulty.SAME -> 0
        Difficulty.HARDER -> -2
    }

    /** Ниже 18 ходов уровень перестаёт быть игрой в «подумать». */
    const val MIN_MOVES = 18

    fun applyMoves(base: Int, d: Difficulty): Int =
        (base + movesBonus(d)).coerceAtLeast(MIN_MOVES)

    fun applyTarget(base: Int, d: Difficulty): Int {
        val v = base * targetFactor(d)
        return (v / 50f).toInt() * 50
    }
}
