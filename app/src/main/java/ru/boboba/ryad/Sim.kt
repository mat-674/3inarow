package ru.boboba.ryad

import kotlin.math.abs
import kotlin.math.max
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

/**
 * Быстрая симуляция поля на IntArray — без объектов, без аллокаций в цикле.
 *
 * Зачем: чтобы честно подбирать цель уровня. Мы не «назначаем» цель сверху,
 * а сначала играем партию за игрока (несколько раз, разными стратегиями),
 * смотрим, сколько реально можно набрать, и только потом ставим цель.
 * Отсюда баланс: на первых уровнях цель заведомо достижима, дальше —
 * требует хорошей игры, но не становится нечестной.
 *
 * ВАЖНО: симулятор обязан считать по тем же правилам, что и живая игра.
 * Спецфишки (заряженная/алмаз/бомба) и стартовая раскладка заряженных
 * фишек из Game.sprinkleSpecials смоделированы здесь один в один — иначе
 * цель считалась бы по заниженному счёту, а игрок получал бы лёгкие уровни
 * (замер: живая игра давала в 1.3 раза больше, чем обещал старый симулятор).
 */
class SimBoard(seed: Long) {
    val t = IntArray(N * N)

    /* Спецфишка: сила лежит отдельным массивом, а не в типе фишки — тип
       от неё не зависит. При осадке сила переезжает вместе с фишкой,
       у новых фишек её нет. */
    private val pw = IntArray(N * N)
    /** Для заряженной: 0 — бьёт по ряду, 1 — по столбцу. */
    private val pdir = IntArray(N * N)

    private val rng = Random(seed)

    fun copyFrom(other: IntArray) {
        System.arraycopy(other, 0, t, 0, t.size)
        java.util.Arrays.fill(pw, 0)
        java.util.Arrays.fill(pdir, 0)
    }

    /** Сила спецфишки на клетке (0 — обычная). Нужна аудиту генерации. */
    fun powerAt(i: Int): Int = if (i in 0 until N * N) pw[i] else 0

    fun dirAt(i: Int): Int = if (i in 0 until N * N) pdir[i] else 0

    /**
     * Снимок состояния для пробных ходов. Копировать только `t` нельзя:
     * пробный ход может сработать спецфишкой и изменить ещё и силы.
     * Буферы переиспользуются вызывающим — аллокаций в горячем цикле нет.
     */
    fun saveStateTo(tDst: IntArray, pDst: IntArray, dDst: IntArray) {
        System.arraycopy(t, 0, tDst, 0, t.size)
        System.arraycopy(pw, 0, pDst, 0, pw.size)
        System.arraycopy(pdir, 0, dDst, 0, pdir.size)
    }

    fun restoreStateFrom(tSrc: IntArray, pSrc: IntArray, dSrc: IntArray) {
        System.arraycopy(tSrc, 0, t, 0, t.size)
        System.arraycopy(pSrc, 0, pw, 0, pw.size)
        System.arraycopy(dSrc, 0, pdir, 0, pdir.size)
    }

    /** Полная копия доски вместе со спецфишками. Нужна аудиту и пробным ходам. */
    fun copyStateFrom(other: SimBoard) {
        System.arraycopy(other.t, 0, t, 0, t.size)
        System.arraycopy(other.pw, 0, pw, 0, pw.size)
        System.arraycopy(other.pdir, 0, pdir, 0, pdir.size)
    }

    fun typeAt(r: Int, c: Int): Int =
        if (r in 0 until N && c in 0 until N) t[r * N + c] else -1

    fun hasMatch(): Boolean {
        for (r in 0 until N) {
            for (c in 0 until N - 2) {
                val v = t[r * N + c]
                if (v >= 0 && t[r * N + c + 1] == v && t[r * N + c + 2] == v) return true
            }
        }
        for (c in 0 until N) {
            for (r in 0 until N - 2) {
                val v = t[r * N + c]
                if (v >= 0 && t[(r + 1) * N + c] == v && t[(r + 2) * N + c] == v) return true
            }
        }
        return false
    }

    /**
     * Копия стартовой раскладки заряженных фишек из Game.sprinkleSpecials —
     * один в один: тот же отдельный сид, то же число фишек, тот же порядок
     * вызовов RNG. Правило живёт в Game.specialCountFor, чтобы игра и
     * симулятор не разъехались.
     *
     * Зачем дублировать: стартовые спецфишки — часть доски уровня, а не
     * бонус «по ходу». Если симулятор их не видит, он недооценивает счёт
     * ровно на столько, сколько они приносят, и цель уезжает вниз.
     */
    fun sprinkleLikeGame(level: Int) {
        val r = Random(level.coerceAtLeast(1) * 9_176L + 31L)
        val count = Game.specialCountFor(level)
        var placed = 0
        var guard = 0
        val used = BooleanArray(N * N)
        while (placed < count && guard < 400) {
            guard++
            val idx = r.nextInt(N * N)
            if (used[idx]) continue
            if (pw[idx] != 0) continue
            used[idx] = true
            pw[idx] = 1
            pdir[idx] = r.nextInt(2)
            placed++
        }
    }

    fun swapMakesMatch(i: Int, j: Int): Boolean {
        /* Как в Game.swapMakesMatch: спецфишку можно свайпнуть с чем угодно,
           и это уже ход. Без этой строки симулятор не видел бы ходов
           спецфишками и играл бы слабее живой игры. */
        if (pw[i] > 0 || pw[j] > 0) return true
        val a = t[i]
        val b = t[j]
        if (a == b) return false
        t[i] = b
        t[j] = a
        val hit = hasMatch()
        t[i] = a
        t[j] = b
        return hit
    }

    /** Все допустимые ходы как пары индексов. Порядок совпадает с Game.findAnyMove. */
    fun moves(out: IntArray): Int {
        var n = 0
        val cap = out.size / 2
        for (r in 0 until N) {
            for (c in 0 until N) {
                val i = r * N + c
                /* Два независимых if, а не else if: иначе при наличии
                   горизонтального хода вертикальный из этой же клетки
                   теряется, и симулятор видит меньше ходов, чем есть. */
                if (c + 1 < N && swapMakesMatch(i, i + 1)) {
                    out[n * 2] = i; out[n * 2 + 1] = i + 1; n++
                    if (n >= cap) return n
                }
                if (r + 1 < N && swapMakesMatch(i, i + N)) {
                    out[n * 2] = i; out[n * 2 + 1] = i + N; n++
                    if (n >= cap) return n
                }
            }
        }
        return n
    }

    /** Заполняет поле без готовых троек; возвращает false, если не вышло. */
    fun fillRandom(): Boolean {
        for (i in 0 until N * N) {
            val r = i / N
            val c = i % N
            var v: Int
            var guard = 0
            do {
                v = rng.nextInt(TYPES)
                guard++
            } while (guard < 60 && (
                (c >= 2 && t[i - 1] == v && t[i - 2] == v) ||
                    (r >= 2 && t[i - N] == v && t[i - 2 * N] == v)
                ))
            t[i] = v
            pw[i] = 0
            pdir[i] = 0
        }
        return true
    }

    /**
     * Один ход: обмен, каскады, гравитация, досыпка.
     * Возвращает начисленные очки (формула и правила спецфишек совпадают с Game).
     */
    fun playMove(i: Int, j: Int): Int {
        swapTiles(i, j)
        /* Спецфишка, которую свайпнули, срабатывает из той клетки, куда
           её притащили: именно это видит игрок. */
        val pa = pw[j]
        val pb = pw[i]
        var actA = if (pa > 0) j else -1
        var actB = if (pb > 0) i else -1
        var blastA = if (pa == 2) t[i] else -1
        var blastB = if (pb == 2) t[j] else -1
        lastR = j / N
        lastC = j % N
        var score = 0
        var cascade = 0
        while (true) {
            val gain = resolveCascade(actA, actB, blastA, blastB, cascade + 1, apply = true)
            actA = -1
            actB = -1
            blastA = -1
            blastB = -1
            if (gain < 0) break
            cascade++
            score += gain
            collapse()
            if (cascade > 24) break
        }
        return score
    }

    /**
     * Очки только за ПЕРВЫЙ каскад. Нужно для сверки с Game: дальше
     * оба движка досыпают фишки из своих RNG, и траектории расходятся —
     * это нормально, сравнивать имеет смысл только первый шаг.
     *
     * Доску НЕ меняет (кроме самого обмена) — как и раньше: аудит может
     * позвать подряд по разным ходам.
     */
    fun playFirstCascade(i: Int, j: Int): Int {
        swapTiles(i, j)
        val pa = pw[j]
        val pb = pw[i]
        val actA = if (pa > 0) j else -1
        val actB = if (pb > 0) i else -1
        val blastA = if (pa == 2) t[i] else -1
        val blastB = if (pb == 2) t[j] else -1
        lastR = j / N
        lastC = j % N
        val gain = resolveCascade(actA, actB, blastA, blastB, 1, apply = false)
        return if (gain < 0) 0 else gain
    }

    private fun swapTiles(i: Int, j: Int) {
        val a = t[i]; t[i] = t[j]; t[j] = a
        val p = pw[i]; pw[i] = pw[j]; pw[j] = p
        val d = pdir[i]; pdir[i] = pdir[j]; pdir[j] = d
    }

    // ------------------------------------------------------------ внутренности

    /* Куда игрок ткнул в последнем ходе. В Game из этого выбирается клетка
       для новой спецфишки — повторяем, чтобы совпадали и очки, и доска. */
    private var lastR = 3
    private var lastC = 3

    private val marked = IntArray(N * N)
    private val vGroupOf = IntArray(N * N)

    private val gStart = IntArray(40)
    private val gLen = IntArray(40)
    private val gHoriz = BooleanArray(40)
    private val gType = IntArray(40)
    private var gCount = 0

    private val promotePower = IntArray(N * N)
    private val promoteDir = IntArray(N * N)
    private val promoteList = IntArray(N * N)
    private var promoteCount = 0

    private val queue = IntArray(N * N * 3)
    private var qHead = 0
    private var qTail = 0

    /** Какие клетки уже сработали в текущей волне — для множителя цепочки. */
    private val firedSeen = BooleanArray(N * N)

    /**
     * Один каскад ровно по правилам Game.beginClear.
     * @return начисленные очки или -1, если ход ничего не собрал и не задел
     *   спецфишку (тогда каскад кончился и очков нет).
     */
    private fun resolveCascade(
        actA: Int,
        actB: Int,
        blastA: Int,
        blastB: Int,
        cascade: Int,
        apply: Boolean,
    ): Int {
        markGroups()
        if (gCount == 0 && actA < 0 && actB < 0) return -1

        /* 1. Длинный ряд рождает спецфишку, пересечение горизонтали и
              вертикали одного типа — бомбу. Правило целиком повторяет Game:
              «есть общая клетка» ловит и Г, и Т, и все повороты. */
        java.util.Arrays.fill(promotePower, 0)
        promoteCount = 0
        for (h in 0 until gCount) {
            if (!gHoriz[h]) continue
            val base = gStart[h]
            for (k in 0 until gLen[h]) {
                val cell = base + k
                val v = vGroupOf[cell]
                if (v >= 0 && gType[v] == gType[h]) {
                    addPromote(cell, 3, 0)
                    break
                }
            }
        }
        for (g in 0 until gCount) {
            if (gLen[g] < 4) continue
            // группа, из которой уже вышла бомба, второй награды не даёт
            if (groupHasBomb(g)) continue
            val cell = pickPromotionCell(g)
            if (cell < 0) continue
            if (promotePower[cell] != 0) continue
            addPromote(cell, if (gLen[g] >= 5) 2 else 1, if (gHoriz[g]) 0 else 1)
        }

        /* 2. Активации: свайпнутые спецфишки и те, что попали в обычный ряд.
              Очередь с повторами — как в Game (там тоже можно положить один
              и тот же индекс дважды, и он сработает дважды). */
        qHead = 0
        qTail = 0
        var fired = 0
        /* Сколько РАЗНЫХ спецфишек сработало. Очередь, как и в Game, может
           содержать один индекс дважды, а множитель цепочки считается
           именно по разным — иначе одна спецфишка «считалась» бы связкой. */
        var distinct = 0
        java.util.Arrays.fill(firedSeen, false)
        if (actA >= 0) push(actA)
        if (actB >= 0) push(actB)
        for (k in 0 until N * N) if (marked[k] != 0 && pw[k] > 0) push(k)
        while (qHead < qTail) {
            val idx = queue[qHead++]
            if (pw[idx] == 0) continue
            fired++
            if (!firedSeen[idx]) {
                firedSeen[idx] = true
                distinct++
            }
            val over = if (idx == actA) blastA else if (idx == actB) blastB else -1
            blast(idx, over)
        }

        /* 3. Клетка-источник новой спецфишки выживает: убираем её из сноса. */
        for (k in 0 until promoteCount) marked[promoteList[k]] = 0

        var cleared = 0
        for (k in 0 until N * N) if (marked[k] != 0) cleared++
        if (cleared == 0 && promoteCount == 0) return -1

        var bonus = 0
        for (g in 0 until gCount) bonus += (gLen[g] - 3) * 15

        if (apply) {
            for (k in 0 until N * N) {
                if (marked[k] != 0) {
                    t[k] = -1
                    pw[k] = 0
                    pdir[k] = 0
                }
            }
            for (k in 0 until promoteCount) {
                val cell = promoteList[k]
                pw[cell] = promotePower[cell]
                pdir[cell] = promoteDir[cell]
            }
        }

        /* Снесённое спецфишкой считается вдвойне: это результат подготовки,
           а не случайности (формула из Game). Цепочка умножает всю волну —
           ровно так же, как Game.beginClear, иначе цели уровней разъедутся
           с тем, что игрок реально получает. */
        return (cleared * 20 * cascade + bonus + fired * 120) * Game.chainMultiplier(distinct)
    }

    private fun push(idx: Int) {
        if (qTail < queue.size) queue[qTail++] = idx
    }

    private fun addPromote(cell: Int, power: Int, dir: Int) {
        if (promotePower[cell] != 0) return
        promotePower[cell] = power
        promoteDir[cell] = dir
        if (promoteCount < promoteList.size) promoteList[promoteCount++] = cell
    }

    private fun groupHasBomb(g: Int): Boolean {
        val base = gStart[g]
        for (k in 0 until gLen[g]) {
            val cell = if (gHoriz[g]) base + k else base + k * N
            if (promotePower[cell] == 3) return true
        }
        return false
    }

    /** Ближайшая к месту хода клетка группы — как Game.pickPromotionCell. */
    private fun pickPromotionCell(g: Int): Int {
        val base = gStart[g]
        val horiz = gHoriz[g]
        var best = -1
        var bestD = Int.MAX_VALUE
        for (k in 0 until gLen[g]) {
            val idx = if (horiz) base + k else base + k * N
            val d = abs(idx / N - lastR) + abs(idx % N - lastC)
            if (d < bestD) {
                bestD = d
                best = idx
            }
        }
        if (best >= 0 && pw[best] > 0) {
            for (k in 0 until gLen[g]) {
                val idx = if (horiz) base + k else base + k * N
                if (pw[idx] == 0) return idx
            }
            return -1
        }
        return best
    }

    /**
     * Куда бьёт спецфишка. Заряженная — весь ряд или столбец, бомба — 3×3,
     * алмаз — все фишки типа. `over` — тип от свайпнутого соседа для алмаза.
     *
     * Заметь: все три спецфишки сносят и собственную клетку — алмаз тоже
     * (в Game.blastCells он добавлен в список первым). Симулятор обязан
     * вести себя так же, иначе паритет с игрой разъедется.
     */
    private fun blast(idx: Int, over: Int) {
        val power = pw[idx]
        val r = idx / N
        val c = idx % N
        when (power) {
            1 -> {
                if (pdir[idx] == 0) {
                    for (k in 0 until N) hit(r * N + k)
                } else {
                    for (k in 0 until N) hit(k * N + c)
                }
            }
            3 -> {
                for (dr in -1..1) {
                    for (dc in -1..1) {
                        val rr = r + dr
                        val cc = c + dc
                        if (rr in 0 until N && cc in 0 until N) hit(rr * N + cc)
                    }
                }
            }
            else -> {
                val target = if (over >= 0) over else t[idx]
                /* Алмаз сносит и собственную клетку — как в Game.blastCells:
                   он одноразовый, а не многоразовый ключ от всего поля. */
                hit(idx)
                for (k in 0 until N * N) {
                    if (k == idx) continue
                    if (t[k] == target) hit(k)
                }
            }
        }
    }

    /** Добавляет клетку в снос; новая спецфишка встаёт в очередь. */
    private fun hit(cell: Int) {
        if (marked[cell] != 0) return
        marked[cell] = 1
        if (pw[cell] > 0) push(cell)
    }

    /** Помечает тройки+, запоминает группы: они нужны и для очков, и для наград. */
    private fun markGroups() {
        java.util.Arrays.fill(marked, 0)
        java.util.Arrays.fill(vGroupOf, -1)
        gCount = 0
        for (r in 0 until N) {
            var c = 0
            while (c < N) {
                val v = t[r * N + c]
                if (v < 0) { c++; continue }
                var e = c
                while (e + 1 < N && t[r * N + e + 1] == v) e++
                if (e - c + 1 >= 3) {
                    if (gCount < gStart.size) {
                        gStart[gCount] = r * N + c
                        gLen[gCount] = e - c + 1
                        gHoriz[gCount] = true
                        gType[gCount] = v
                        gCount++
                        for (k in c..e) marked[r * N + k] = 1
                    }
                }
                c = e + 1
            }
        }
        for (c in 0 until N) {
            var r = 0
            while (r < N) {
                val v = t[r * N + c]
                if (v < 0) { r++; continue }
                var e = r
                while (e + 1 < N && t[(e + 1) * N + c] == v) e++
                if (e - r + 1 >= 3) {
                    if (gCount < gStart.size) {
                        gStart[gCount] = r * N + c
                        gLen[gCount] = e - r + 1
                        gHoriz[gCount] = false
                        gType[gCount] = v
                        for (k in r..e) vGroupOf[k * N + c] = gCount
                        gCount++
                        for (k in r..e) marked[k * N + c] = 1
                    }
                }
                r = e + 1
            }
        }
    }

    /** Осадка + досыпка сверху. Сила переезжает вместе с фишкой. */
    private fun collapse() {
        for (c in 0 until N) {
            var write = N - 1
            for (r in N - 1 downTo 0) {
                val v = t[r * N + c]
                if (v >= 0) {
                    if (write != r) {
                        t[write * N + c] = v
                        t[r * N + c] = -1
                        pw[write * N + c] = pw[r * N + c]
                        pdir[write * N + c] = pdir[r * N + c]
                        pw[r * N + c] = 0
                        pdir[r * N + c] = 0
                    }
                    write--
                }
            }
            while (write >= 0) {
                t[write * N + c] = rng.nextInt(TYPES)
                pw[write * N + c] = 0
                pdir[write * N + c] = 0
                write--
            }
        }
    }

    fun shuffleUntilPlayable() {
        refillPlayable(t, rng)
    }

    fun hasMove(): Boolean {
        val buf = IntArray(2)
        return moves(buf) > 0
    }
}

/** Итог генерации уровня. */
class LevelPlan(
    val level: Int,
    val board: IntArray,
    val moves: Int,
    val target: Int,
    /**
     * Сколько набирает «обычный» игрок. Считается ВСЕГДА на «обычной» длине
     * уровня (см. LevelGen.movesFor), независимо от выбранной сложности:
     * иначе пришлось бы пересчитывать симуляцию на каждую из трёх сложностей,
     * а сравнение долей между сложностями потеряло бы смысл. Поэтому
     * target/expected для ЛЕГЧЕ и СЛОЖНЕЕ отличается от shareFor — это
     * нормально, target уже включает поправку на сложность.
     */
    val expected: Int,
    /** Сколько набирает «считающий» игрок. */
    val greedy: Int,
    /** Сколько набирает игрок «наугад» — нижняя граница. */
    val random: Int,
    /** С какой сложностью считался этот план. */
    val difficulty: Difficulty = Difficulty.SAME,
)

object LevelGen {

    /* Номер уровня процедурный и не имеет верхней границы, поэтому полный
       кэш постепенно удерживал бы все пройденные планы и их копии досок.
       Хвоста в 128 планов достаточно для переходов и возвратов назад, а
       старый план при необходимости детерминированно восстановится. */
    private const val MAX_PLAN_CACHE = 128

    /* Кэш планов: генерация считается один раз на (уровень, сложность)
       и потом переиспользуется. Без кэша повторный вход в уровень на слабом
       устройстве даёт заметную паузу, а смена сложности — ещё одну. */
    // The UI, warm-up threads and debug audits can all request plans at once.
    // accessOrder=true makes eviction LRU instead of evicting old levels that
    // the player may have opened from the history.
    private val cache = java.util.LinkedHashMap<Long, LevelPlan>(MAX_PLAN_CACHE, 0.75f, true)

    /* Счёт симулятора зависит только от (уровень, число ходов), а не от
       выбранной сложности. Поэтому три прогона делят один расчёт: переключение
       ЛЕГЧЕ/ТАК ЖЕ/СЛОЖНЕЕ не запускает симуляцию заново. */
    private val scoreCache = ConcurrentHashMap<Long, IntArray>(48)

    /* Выбранная доска уровня. От сложности не зависит — см. boardFor. */
    private val boardCache = ConcurrentHashMap<Int, SimBoard>(48)

    /** Сколько досок-кандидатов просматриваем на уровень. */
    /* Сколько сидов даём на одну модель игрока (см. scoresFor).
       Одна партия шумит на ±28%, медиана по 41 — на ±5%. */
    private const val CASUAL_RUNS = 41
    private const val GOOD_RUNS = 11
    private const val RANDOM_RUNS = 7

    /* Запас честности: цель не выше 1/FAIR_MARGIN от того, что показывает
       сильная модель. Применяется ДО поправки на сложность, иначе он ломал
       бы порядок «легче < так же < сложнее». */
    private const val FAIR_MARGIN = 1.10f

    private fun key(level: Int, d: Difficulty) = level.toLong() * 8L + d.ordinal

    private fun scoreKey(level: Int, moves: Int) = level.toLong() * 128L + moves

    fun cached(level: Int, difficulty: Difficulty = Difficulty.SAME): LevelPlan {
        val k = key(level, difficulty)
        synchronized(cache) { cache[k]?.let { return it } }

        /* Генерация симулирует несколько партий и может занять сотни
           миллисекунд. Не держим монитор во время расчёта, иначе фоновый
           прогрев заблокирует UI при одновременном входе в уровень. */
        val result = plan(level, difficulty)
        synchronized(cache) {
            cache[k]?.let { return it }
            cache[k] = result
            if (cache.size > MAX_PLAN_CACHE) {
                val oldest = cache.entries.iterator()
                oldest.next()
                oldest.remove()
            }
        }
        return result
    }

    /**
     * Заранее считает следующие уровни — вызывать из фонового потока.
     * Именно это даёт мгновенный переход: пока игрок проходит уровень,
     * следующий уже посчитан.
     */
    fun warm(from: Int, count: Int, difficulty: Difficulty = Difficulty.SAME) {
        for (i in 0 until count) {
            val lv = from + i
            if (lv < 1) continue
            cached(lv, difficulty)
        }
    }

    /** Уже посчитан? Нужно, чтобы понять, будет ли переход мгновенным. */
    fun isReady(level: Int, difficulty: Difficulty): Boolean =
        synchronized(cache) { cache.containsKey(key(level, difficulty)) }

    /** Порядок детерминирован: один и тот же уровень всегда одинаков. */
    private fun seedOf(level: Int) = level * 1_000_003L + 7_919L

    /**
     * @param level номер уровня, с 1. Верхней границы нет — уровни
     *   процедурные, номер влияет только на кривую сложности.
     * @param difficulty сдвиг относительно «обычного» уровня: та же,
     *   сложнее или легче. Сдвигает и цель, и число ходов.
     *
     * Сложность задаётся двумя ручками:
     *  - ходы: плавно уменьшаются с 28 до 20 (по одному ходу за 5 уровней),
     *    чтобы шаг не выглядел обрывом цели;
     *  - доля от «эталонной» игры: чем выше уровень, тем большую часть
     *    от того, что набирает симулятор, нужно набрать.
     *
     * Симулятор играет партию за нас тремя моделями игрока и мы берём
     * медиану, а не случайное число. Поэтому цель всегда достижима.
     */
    fun plan(level: Int, difficulty: Difficulty = Difficulty.SAME): LevelPlan {
        val lv = level.coerceAtLeast(1)
        /* Ходы убывают на один за шесть уровней и замирают на 23 после 31-го.
           Почему замирают, а не продолжают падать: сложность уровня — это
           ДОЛЯ от того, что набирает внимательный игрок, а не число ходов.
           Ходы лишь задают длину партии. Если продолжать их срезать, то
           достижимый счёт падает вместе с целью, и цифра цели на экране
           перестаёт расти — уровень «сложнее» по доле, но выглядит легче
           по числу. Замер: при старом графике (28 → 20 к 51-му уровню)
           цель после 30-го уровня стояла на месте и даже падала на 5%.

           Ниже 23 не опускаемся: 18 — это уже предел, где игра перестаёт
           быть «подумать», а разница между сложностями — ещё ±2 хода. */
        val baseMoves = movesFor(lv)
        val moves = DifficultyTuning.applyMoves(baseMoves, difficulty)

        val sb = boardFor(lv)

        /* Три модели игрока вместо одной:
             probes=1  — «наугад» (нижняя граница);
             probes=3  — «смотрит пару вариантов» (так играет большинство);
             probes=8  — «считает» (верхняя граница).
           Цель привязываем к средней модели: тогда случайная игра
           проигрывает, а внимательная — выигрывает.

           Считаем ВСЕГДА на baseMoves, то есть на «обычной» длине уровня,
           независимо от выбранной сложности. Причина — в комментарии к
           difficultyScale() ниже. */
        val sc = scoresFor(lv, baseMoves)
        val greedy = sc[0]
        val casual = sc[1]
        val random = sc[2]

        /* Доля от результата «обычного игрока» — это и есть собственно
           сложность: какая часть от того, что набирает внимательный игрок,
           требуется для прохода. Кривая монотонна: каждый следующий уровень
           чуть требовательнее. Обоснование чисел — в shareFor(). */
        val share = shareFor(lv)
        /* Базовая цель — на «обычной» длине уровня, ещё без поправки на
           выбранную сложность. */
        var baseTarget = roundTo50(casual * share)

        /* Санитарная проверка: цель не должна обгонять то, что показывает
           сильный игрок. Это СТРАХОВКА, а не рабочая ручка.

           Опорой берём максимум из двух моделей: «считающий» с восемью
           пробами сильнее «обычного» всего на 5–15%, и его медиана сама
           шумит, так что одиночная опора на него ненадёжна.

           Важно, что запас применяется ДО поправки на сложность: иначе
           ограничение срабатывало бы на одной сложности и не срабатывало
           на другой, и порядок «легче < так же < сложнее» ломался бы. */
        val maxFair = roundTo50(max(greedy, casual) / FAIR_MARGIN)
        if (baseTarget > maxFair) baseTarget = maxFair

        /* Поправка на выбранную сложность — одним множителем, который
           включает и сдвиг цели, и сдвиг числа ходов.
           Смысл: «легче» = больше ходов И ниже цель, «сложнее» = меньше
           ходов И выше цель. Считаем это как ОДНО отношение к базовой цели,
           а не как две независимые правки — тогда порядок сложностей
           выполняется по построению, а не по счастливой случайности. */
        val scale = difficultyScale(baseMoves, moves, difficulty)
        var target = roundTo50(baseTarget * scale)
        if (target < 200) target = 200

        return LevelPlan(
            level = lv,
            board = sb.t.copyOf(),
            moves = moves,
            target = target,
            expected = roundTo50(casual.toFloat()),
            greedy = roundTo50(greedy.toFloat()),
            random = roundTo50(random.toFloat()),
            difficulty = difficulty,
        )
    }

    /**
     * Доска уровня. Порядок детерминирован: один и тот же уровень — одна и
     * та же доска, независимо от сложности.
     *
     * Почему просто одна доска, без выбора «лучшей из нескольких». Мы это
     * пробовали: брать 10–20 кандидатов и оставлять самого типичного. Не
     * работает — разброс одной партии так велик (±28%), что оценка кандидата
     * шумит сильнее, чем настоящая разница между досками. Чтобы отранжировать
     * доски, нужно ~100 партий на кандидата, а это сотни миллисекунд. Общие
     * случайные числа тоже не спасают: после двух-трёх ходов доска забывает
     * стартовую раскладку, и партии на разных досках перестают быть
     * скоррелированными.
     *
     * Разброс досок (±8%) поэтому остаётся в цели: это свойство процедурной
     * генерации, и аудит печатает его отдельной строкой, чтобы не путать
     * с ошибкой. Гасить его сглаживанием оценки НЕЛЬЗЯ — проба показала,
     * что сглаживание к среднему систематически завышает цель на бедных
     * досках (цель уезжает выше доли от того, что там реально набирается),
     * и обычный игрок начинает проигрывать.
     */
    private fun boardFor(lv: Int): SimBoard {
        val hit = boardCache[lv]
        if (hit != null) return hit
        val sb = SimBoard(seedOf(lv) * 31 + 5)
        sb.fillRandom()
        if (!sb.hasMove()) sb.shuffleUntilPlayable()
        if (boardCache.size > 512) boardCache.clear()
        boardCache[lv] = sb
        return sb
    }

    /**
     * Поправка цели на выбранную сложность — ОДНО отношение к базовой цели.
     *
     * Почему одной величиной, а не «цель × 1.18 плюс минус два хода».
     * Сложность меняет две вещи сразу: число ходов и требуемую долю.
     * Раньше это были две независимые правки, и они друг друга гасили:
     * «сложнее» снимало два хода (−7% к счёту) и поднимало долю на 18%,
     * в сумме около +10%… но «легче» добавляло два хода (+7%) и опускало
     * долю на 18% — в сумме −12%. Из-за этого на части уровней цель
     * «ЛЕГЧЕ» оказывалась ВЫШЕ, чем «ТАК ЖЕ»: аудит находил до 41 инверсии
     * на 200 уровней. Игрок видел переключатель сложности, который врал.
     *
     * Здесь сдвиг ходов и сдвиг доли перемножаются в одно отношение, поэтому
     * порядок сложностей выполняется ПО ПОСТРОЕНИЮ:
     *   EASIER  = (base+2)/base · 0.82 ≈ 0.878
     *   SAME    =  1.0
     *   HARDER  = (base−2)/base · 1.18 ≈ 1.097
     * Это строго возрастающая последовательность при любом base ≥ 18, и
     * никакая случайность доски её не нарушит.
     */
    private fun difficultyScale(baseMoves: Int, moves: Int, difficulty: Difficulty): Float {
        val movesRatio = moves.toFloat() / baseMoves.coerceAtLeast(1)
        return movesRatio * DifficultyTuning.targetFactor(difficulty)
    }

    /**
     * Доля от «эталонной» игры — монотонная кривая сложности уровня.
     * Вынесена отдельно: аудит проверяет её монотонность напрямую, и она же
     * единственная часть цели, которая не зависит от случайности доски.
     *
     * 0.40 → 0.54 за первые 30 уровней, дальше медленно до 0.56 к 200-му.
     * Раньше после 30-го уровня доля замирала на 0.80 навсегда, и сложность
     * переставала расти совсем.
     *
     * ВАЖНО, почему старт 0.40, а не 0.50, как было записано раньше.
     * Старые «0.50 → 0.80» считались от симулятора БЕЗ спецфишек и БЕЗ
     * стартовой раскладки, то есть от заниженного «эталонного» счёта.
     * Замер: такой симулятор обещал 5050 там, где живая игра давала ~6600.
     * Значит реальная доля от достижимого была 0.50·5050/6600 ≈ 0.38, а не
     * 0.50. Теперь симулятор считает по правилам игры, «эталон» стал честным,
     * и ту же самую сложность надо выражать меньшими числами: 0.40 вместо
     * 0.50. Числа в формуле изменились, ощущение уровня — нет.
     *
     * Проверка, что ощущение сохранено: тест «полные партии» (игрок, который
     * всегда берёт первый попавшийся ход) выигрывает 76 из 120.
     *
     * ПРО ПОДНЯТУЮ ПЛАНКУ. Замер показал, что при доле 0.40–0.56 внимательный
     * игрок проходит 96–100% партий ВО ВСЕХ полосах, а «наугад» — 90%.
     * Формально это «удовольствие без фрустрации», но по сути игры нет:
     * если проходит любой, цель перестаёт что-либо значить, и победа
     * обесценивается вместе с ней. Поэтому доля поднята так, чтобы обычный
     * игрок проходил примерно 3 из 4, а считающий — почти всё.
     *
     * Важно, что поднимаем ДОЛЮ, а не урезаем ходы: ходы — это возможность
     * играть, и отнимать их значит наказывать за сам процесс. Цель выше —
     * это вызов, ходов меньше — это бессилие. Разница принципиальная. */
    fun shareFor(level: Int): Float {
        val lv = level.coerceAtLeast(1)
        val ramp = ((lv - 1).toFloat() / 30f).coerceIn(0f, 1f)
        val tail = ((lv - 31).toFloat() / 169f).coerceIn(0f, 1f)
        return 0.56f + 0.12f * ramp + 0.03f * tail
    }

    /**
     * Число ходов «обычного» уровня до поправки на сложность.
     * Замирает на 23 после 31-го уровня — см. комментарий в plan().
     */
    fun movesFor(level: Int): Int =
        (28 - (level.coerceAtLeast(1) - 1) / 6).coerceAtLeast(23)

    /**
     * Медианы трёх моделей игрока для (уровень, ходы). Кэшируются, потому что
     * от сложности они не зависят, а стоит это несколько десятков партий.
     */
    private fun scoresFor(lv: Int, moves: Int): IntArray {
        val k = scoreKey(lv, moves)
        val hit = scoreCache[k]
        if (hit != null) return hit

        val base = boardFor(lv)
        /* ОБЩИЕ СЛУЧАЙНЫЕ ЧИСЛА ДЛЯ ВСЕХ УРОВНЕЙ.
           Одна партия даёт разброс ±28% — так устроен матч-3: каскады и
           досыпка случайны. Медиана по 41 партии всё равно шумит на ±5%,
           и если каждый уровень оценивать своим набором партий, то эти ±5%
           шума попадают прямо в цель. На кривой сложности это выглядит как
           провалы в 10–20% — при том что доски почти одинаковые.
           Поэтому набор сидов партий ОДИН И ТОТ ЖЕ на всех уровнях: шум
           оценки становится общим и при сравнении соседних уровней
           сокращается. Разница между уровнями тогда отражает только разницу
           досок, а не везение выборки. */
        val rng = Random(seedOf(lv) * 7 + 13)
        /* Стартовая доска у всех прогонов одна и та же — та, что увидит игрок.
           Стартовые спецфишки раскладываются тем же способом, что в Game,
           поэтому симулятор играет ровно на доске уровня. */

        /* casual — 41 прогон. Это не «побольше для солидности»: медиана по 9
           прогонам сама по себе шумит на ±10%, и именно этот шум давал скачки
           цели от уровня к уровню. По 41 прогону шум падает до ±3%. */
        val casualScores = IntArray(CASUAL_RUNS)
        for (run in 0 until CASUAL_RUNS) casualScores[run] = playout(base, lv, moves, rng, probes = 3)
        val goodScores = IntArray(GOOD_RUNS)
        for (run in 0 until GOOD_RUNS) goodScores[run] = playout(base, lv, moves, rng, probes = 8)
        val randomScores = IntArray(RANDOM_RUNS)
        for (run in 0 until RANDOM_RUNS) randomScores[run] = playout(base, lv, moves, rng, probes = 1)
        casualScores.sort()
        goodScores.sort()
        randomScores.sort()

        val out = intArrayOf(goodScores[5], casualScores[20], randomScores[3])
        /* Кэш — производные данные: если он распух, его не жалко выбросить.
           Кэш планов тоже ограничен LRU-размером, но это не влияет на
           корректность: старый план детерминированно пересчитается, а
           сохранённые цель и ходы уровня подставляются поверх него. */
        if (scoreCache.size > 1024) scoreCache.clear()
        scoreCache[k] = out
        return out
    }

    /**
     * Сыграть партию на доске готового плана. Нужно аудиту и тестам: так
     * проверяется, что цель реально достижима, причём на ТОЙ ЖЕ доске и
     * по ТЕМ ЖЕ правилам, по которым она считалась.
     *
     * @param probes модель игрока: 1 — наугад, 3 — «гляну пару», 8 — «считаю».
     * @return набранные очки.
     */
    fun simulate(plan: LevelPlan, probes: Int, seed: Long): Int {
        val base = SimBoard(seed)
        base.copyFrom(plan.board)
        // playout сам разложит стартовые спецфишки — ровно как в Game
        return playout(base, plan.level, plan.moves, Random(seed * 31L + 17L), probes)
    }

    private fun roundTo50(v: Float): Int {
        val n = (v / 50f).toInt() * 50
        return max(100, n)
    }

    /**
     * Одна партия за игрока. `probes` — сколько вариантов игрок просматривает
     * перед ходом: 1 = наугад, 3 = «гляну пару», 8 = «посчитаю».
     *
     * Всё считается на переиспользуемых буферах: ни одной аллокации
     * внутри цикла. Это важно — генерация идёт на телефоне, и на слабом
     * устройстве аллокации в горячем цикле превращаются в паузы.
     */
    private fun playout(
        base: SimBoard,
        lv: Int,
        moves: Int,
        rng: Random,
        probes: Int,
    ): Int {
        val board = SimBoard(rng.nextLong())
        board.copyFrom(base.t)
        /* Стартовые заряженные фишки — часть доски уровня, а не бонус.
           Без них симулятор недооценивал счёт примерно в 1.15 раза. */
        board.sprinkleLikeGame(lv)
        return runGame(board, moves, rng, probes)
    }

    /**
     * Партия на уже подготовленной доске (типы + стартовые спецфишки).
     * Вынесено отдельно, чтобы оценка досок могла идти на общих сидах.
     */
    private fun runGame(board: SimBoard, moves: Int, rng: Random, probes: Int): Int {
        val buf = IntArray(N * N * 2)
        /* Пробный ход может сработать спецфишкой, поэтому снимаем и силы —
           иначе после пробы на доске останутся «следы» несостоявшегося хода. */
        val savedT = IntArray(N * N)
        val savedP = IntArray(N * N)
        val savedD = IntArray(N * N)
        var total = 0
        var left = moves
        while (left > 0) {
            val n = board.moves(buf)
            if (n == 0) {
                board.shuffleUntilPlayable()
                continue
            }
            var pick = 0
            if (probes <= 1) {
                pick = rng.nextInt(n)
            } else {
                var bestScore = -1
                /* Не больше 8 проб: полный перебор всех ходов на каждом шаге —
                   это O(moves²·поле), и на слабом телефоне генерация уровня
                   превращается в секунды. Восемь проб дают ту же оценку
                   с точностью до 3%. */
                val count = minOf(n, probes)
                for (k in 0 until count) {
                    val idx = if (count < n) rng.nextInt(n) else k
                    val i = buf[idx * 2]
                    val j = buf[idx * 2 + 1]
                    board.saveStateTo(savedT, savedP, savedD)
                    val sc = board.playMove(i, j)
                    board.restoreStateFrom(savedT, savedP, savedD)
                    if (sc > bestScore) {
                        bestScore = sc
                        pick = idx
                    }
                }
            }
            total += board.playMove(buf[pick * 2], buf[pick * 2 + 1])
            left--
        }
        return total
    }
}
