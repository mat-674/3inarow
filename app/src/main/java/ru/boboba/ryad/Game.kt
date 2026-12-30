package ru.boboba.ryad

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

const val N = 8
const val TYPES = 6

enum class Phase { IDLE, SWAP, BUMP, CLEAR, FALL, RESHUFFLE, WIN, LOSE }

/** Shared by the simulator and game. Avoid existing triples while filling,
 * rather than accepting a broken board after a fixed number of random rolls. */
internal fun refillPlayable(types: IntArray, rng: Random) {
    // Reserve ABA / .A. for a legal vertical swap with randomized colors.
    val a = rng.nextInt(TYPES)
    val b = (a + rng.nextInt(1, TYPES)) % TYPES
    for (i in types.indices) {
        val col = i % N
        var v = when (i) {
            0, 2, N + 1 -> a
            1 -> b
            else -> rng.nextInt(TYPES)
        }
        while ((col >= 2 && types[i - 1] == v && types[i - 2] == v) ||
            (i >= 2 * N && types[i - N] == v && types[i - 2 * N] == v)
        ) v = (v + 1) % TYPES
        types[i] = v
    }
    // Don't always hand players the same move in the upper-left corner.
    repeat(rng.nextInt(4)) {
        for (r in 0 until N / 2) for (c in 0 until N / 2) {
            val i = r * N + c
            val j = c * N + N - 1 - r
            val k = types.lastIndex - i
            val l = types.lastIndex - j
            val tmp = types[i]
            types[i] = types[l]
            types[l] = types[k]
            types[k] = types[j]
            types[j] = tmp
        }
    }
}

/**
 * Фишка. `row/col` — логическая клетка, `x/y` — визуальная позиция
 * в единицах клеток (дробная во время анимации).
 *
 * `power` — спецфишка, заработанная за длинный ряд:
 *   0 — обычная;
 *   1 — заряженная: бьёт по всему ряду или столбцу (что выпало);
 *   2 — алмаз: свайпается с любой фишкой и сносит все фишки её типа.
 *
 * Спецфишка — это награда за мастерство, а не за удачу: чтобы её получить,
 * нужно своими руками собрать 4 или 5 в ряд. Поэтому она и не выдаётся
 * случайно, и не «подкидывается» в трудный момент.
 */
class VTile(var type: Int) {
    var row = 0
    var col = 0
    var x = 0f
    var y = 0f
    var vy = 0f
    var sx = 1f
    var sy = 1f
    var rot = 0f
    var alpha = 1f
    var spin = 0f
    var dying = false
    var born = 1f

    var power = 0
    /** Для power=1: 0 — бьёт по ряду, 1 — по столбцу. */
    var powerDir = 0
    /** Анимация «зарядки»: 0..1, плавно гаснет после появления. */
    var charge = 0f

    val isSpecial: Boolean get() = power > 0
}

/** Ряд из 3+ одинаковых фишек. */
class Group(val type: Int, val cells: IntArray, val horizontal: Boolean)

/**
 * Вся логика партии: поле, обмены, каскады, очки, фазы.
 * Ни одного импорта из android — так игру можно прогонять в юнит-тестах.
 */
class Game(
    val level: Int,
    private val sfx: Sfx? = null,
    private val fx: Fx? = null,
    /** План уровня: поле, ходы и цель уже посчитаны симулятором. */
    val plan: LevelPlan = LevelGen.cached(level),
    /**
     * Не null — партия идёт в «МАРАФОНЕ»: одна доска без перезапуска,
     * цель — накопительный порог текущей ступени, вместо победы выдаются
     * ходы. null — обычная кампания; её поведение обязано остаться прежним,
     * поэтому вся ветка марафона начинается только с проверки на null.
     */
    val endless: EndlessRun? = null,
    /**
     * Переопределение RNG только для автотеста: нужно, чтобы прогонять
     * много разных партий на одном и том же уровне. На игру не влияет.
     */
    seedOverride: Long? = null,
) {
    /* В марафоне RNG берётся из сида забега, а не из номера уровня: поле
       у забега своё, и партия должна быть воспроизводима в автотесте. */
    private val rng = if (seedOverride != null) {
        Random(seedOverride)
    } else if (endless != null) {
        Random(endless.seed * 7349L + 977L)
    } else {
        Random(level * 7349L + 977L)
    }

    val cells = arrayOfNulls<VTile>(N * N)

    val totalMoves: Int

    /** Цель: в кампании — цель уровня, в марафоне — порог текущей ступени. */
    var target: Int
        private set

    var score = 0
        private set
    var movesLeft: Int
        private set

    /** Звёзды за запас ходов. Считаются в момент победы. */
    var stars = 0
        private set

    var phase = Phase.IDLE
        private set
    private var phaseT = 0f

    /** Собственное время партии — для гейта пиковых эффектов в Juice. */
    private var clock = 0f

    /**
     * Остаток «остановки мира» в секундах. Пока он больше нуля, [step] не
     * двигает ни фазы, ни часы, ни эффекты: кадр замирает целиком. Это и есть
     * hit-stop — удар без тряски экрана. Ставится из Juice.hitStopFor.
     */
    private var hitStop = 0f

    var cascade = 0
        private set
    var bestCascade = 0
        private set
    var finished = false
        private set
    var won = false
        private set

    var idleT = 0f
        private set
    var hintA = -1
        private set
    var hintB = -1
        private set

    private var sa: VTile? = null
    private var sb: VTile? = null
    private var sax = 0f
    private var say = 0f
    private var sbx = 0f
    private var sby = 0f
    private var dirX = 0f
    private var dirY = 0f

    /* Куда игрок ткнул в последнем ходе — там появляется спецфишка
       из длинного ряда. Так награда возникает под пальцем, а не
       в случайном углу группы. */
    private var lastMoveRow = 3
    private var lastMoveCol = 3

    /** Клетки со спецфишками, которые надо активировать в этом ходе. */
    private var pendingA = -1
    private var pendingB = -1
    /** По какому типу бьёт алмаз, если его свайпнули. -1 — по своему. */
    private var pendingBlastA = -1
    private var pendingBlastB = -1

    /**
     * Счётчик активаций за текущий ход — для ОЧКОВ.
     *
     * ВАЖНО: он считает записи в очереди активаций, а не сами спецфишки.
     * Одна и та же фишка может попасть туда дважды (свайпнутая + задетый
     * матч) и даже трижды (своя же клетка в зоне удара). Так задумано
     * исторически, и ровно так же считает Sim.kt, поэтому уровень-генератор
     * откалиброван именно под это число. Менять его — значит менять баланс.
     *
     * Сверху на это число накладывается множитель цепочки по
     * [distinctFired] (см. [chainMultiplier]): он не трогает одиночную
     * спецфишку, поэтому «400 за заряд» остались прежними.
     */
    private var specialsFired = 0

    /**
     * Сколько РАЗНЫХ спецфишек сработало в этом ходе — для отклика (Juice).
     *
     * Отдельно от [specialsFired], потому что это два разных вопроса:
     * «сколько записей в очереди» (очки) и «сколько фишек взорвалось»
     * (громкость). Раньше Juice получал первое и поэтому одиночный заряд
     * звучал как цепочка из двух.
     */
    var distinctFired = 0
        private set

    /** Какие типы спецфишек реально сработали в этом ходе — для подписи. */
    private var chargeFired = false
    private var bombFired = false
    private var diamondFired = false

    /**
     * Куда сообщать «поле успокоилось» — слой отрисовки пишет здесь
     * чекпоинт. Callback, а не прямая запись в prefs: Game не должен
     * знать про android.
     */
    var onCheckpoint: (() -> Unit)? = null

    private val clearing = ArrayList<VTile>(16)

    init {
        val run = endless
        if (run != null) {
            /* Ходы и цель марафона считает EndlessRun, а не план уровня.
               plan в этом режиме остаётся только формальным параметром
               конструктора (поле строится из сида забега ниже). */
            totalMoves = EndlessRun.START_MOVES
            movesLeft = totalMoves
            target = run.threshold
            generateEndlessBoard(run)
        } else {
            totalMoves = plan.moves
            movesLeft = totalMoves
            target = plan.target
            generateBoard()
        }
    }

    // ---------------------------------------------------------------- поле

    fun typeAt(r: Int, c: Int): Int =
        if (r in 0 until N && c in 0 until N) cells[r * N + c]?.type ?: -1 else -1

    fun tileAt(r: Int, c: Int): VTile? =
        if (r in 0 until N && c in 0 until N) cells[r * N + c] else null

    /** Ставит поле из плана — то самое, на котором симулятор считал цель. */
    private fun generateBoard() {
        for (i in 0 until N * N) {
            val r = i / N
            val c = i % N
            val tile = VTile(plan.board[i])
            tile.row = r
            tile.col = c
            tile.x = c.toFloat()
            tile.y = r.toFloat()
            cells[i] = tile
        }
        sprinkleSpecials()
    }

    /**
     * На старте уровня на поле уже лежат несколько заряженных фишек —
     * горизонтальных и вертикальных вперемешку.
     *
     * Зачем: первый ход перестаёт быть «поиском хоть чего-нибудь».
     * Игрок сразу видит на поле готовые инструменты и начинает думать,
     * куда их потратить, а не просто искать тройку. Это разгон, а не
     * поддавки: заряженная фишка всё равно требует свайпа, то есть хода.
     *
     * Тип фишки не меняется, поэтому ни готовых троек, ни потери ходов
     * такое размещение не создаёт.
     *
     * ВАЖНО: собственный Random, а не общий `rng`. Общий двигает
     * последовательность досыпки, и тогда поле перестаёт совпадать
     * с тем, на котором симулятор считал цель. Правило полностью
     * детерминировано от номера уровня, поэтому Sim.kt может его
     * повторить один в один.
     */
    private fun sprinkleSpecials() {
        val r = Random(level * 9_176L + 31L)
        val count = specialCountFor(level)
        var placed = 0
        var guard = 0
        val used = BooleanArray(N * N)
        while (placed < count && guard < 400) {
            guard++
            val idx = r.nextInt(N * N)
            if (used[idx]) continue
            val t = cells[idx] ?: continue
            if (t.isSpecial) continue
            used[idx] = true
            t.power = 1
            t.powerDir = r.nextInt(2)
            t.charge = 1f
            placed++
        }
    }

    companion object {
        /** Сколько заряженных фишек кладём на старте. Общее правило
         *  для игры и симулятора — держать в одном месте. */
        fun specialCountFor(level: Int): Int = (1 + level.coerceAtLeast(1) / 12).coerceIn(1, 4)

        /**
         * Потолок множителя за цепочку.
         *
         * Четыре спецфишки в одной волне — это уже событие раз в сотни
         * партий, и разрешать ему умножать волну дальше нечего: очки
         * перестают что-либо значить. Потолок нужен ещё и потому, что
         * множитель применяется ко ВСЕЙ волне, включая снос.
         */
        const val CHAIN_MUL_CAP = 4

        /**
         * Множитель волны за цепочку: одна сработавшая спецфишка — ×1,
         * каждая следующая — ещё один множитель, но не выше [CHAIN_MUL_CAP].
         *
         * Почему множитель, а не прибавка. Раньше каждая спецфишка
         * добавляла ровно свои 120 очков независимо от того, была она
         * одна или в связке, поэтому собранная руками пара зарядов давала
         * 520 против 400 за один — игрок тратил две редкие фишки и получал
         * в 1.3 раза больше. Связка должна окупать подготовку, иначе
         * выгоднее взрывать спецфишки по одной, а вся глубина поля
         * пропадает.
         *
         * Правило живёт здесь, а не в Game.beginClear, потому что ровно
         * его же обязан повторить Sim.kt: генератор уровней считает цели
         * той же формулой, и разъехавшись, они сделали бы цели нечестными.
         */
        fun chainMultiplier(distinct: Int): Int = distinct.coerceIn(1, CHAIN_MUL_CAP)
    }

    /**
     * Поле марафона строится из сида забега: в игре каждый забег начинается
     * с новой доски, а в автотесте — воспроизводимо. Готовых троек и
     * «мёртвых» полей быть не должно, иначе первый же кадр либо сам соберёт
     * ряд, либо игрок упрётся в перемешивание ещё до первого хода.
     *
     * SimBoard — тот же генератор, что у уровней кампании, поэтому поле
     * гарантированно играбельно по тем же правилам.
     */
    private fun generateEndlessBoard(run: EndlessRun) {
        val sb = SimBoard(run.seed * 31L + 7L)
        sb.fillRandom()
        if (!sb.hasMove()) sb.shuffleUntilPlayable()
        for (i in 0 until N * N) {
            val r = i / N
            val c = i % N
            val tile = VTile(sb.t[i])
            tile.row = r
            tile.col = c
            tile.x = c.toFloat()
            tile.y = r.toFloat()
            cells[i] = tile
        }
    }

    // --------------------------------------------------------------- поиск

    fun findMatches(): List<Group> {
        val out = ArrayList<Group>(8)
        for (r in 0 until N) {
            var c = 0
            while (c < N) {
                val t = typeAt(r, c)
                if (t < 0) { c++; continue }
                var e = c
                while (e + 1 < N && typeAt(r, e + 1) == t) e++
                if (e - c + 1 >= 3) {
                    val arr = IntArray(e - c + 1) { r * N + c + it }
                    out.add(Group(t, arr, true))
                }
                c = e + 1
            }
        }
        for (c in 0 until N) {
            var r = 0
            while (r < N) {
                val t = typeAt(r, c)
                if (t < 0) { r++; continue }
                var e = r
                while (e + 1 < N && typeAt(e + 1, c) == t) e++
                if (e - r + 1 >= 3) {
                    val arr = IntArray(e - r + 1) { (r + it) * N + c }
                    out.add(Group(t, arr, false))
                }
                r = e + 1
            }
        }
        return out
    }

    /** Пара клеток, обмен которых даёт ряд. null — ходов нет. */
    fun findAnyMove(): IntArray? {
        /* При наличии native-профиля поиск выполняется через общий C ABI.
           JVM fallback ниже сохраняет тот же порядок обхода и поведение. */
        if (NativeBoard.isAvailable) {
            /* A null result can mean either "no legal move" or that a device
               rejected the optional symbol after loading the library. Running
               the tiny Kotlin fallback in that case preserves correctness. */
            NativeBoard.findFirstMove(cells)?.let { return it }
        }
        for (r in 0 until N) {
            for (c in 0 until N) {
                if (c + 1 < N && swapMakesMatch(r, c, r, c + 1)) return intArrayOf(r, c, r, c + 1)
                if (r + 1 < N && swapMakesMatch(r, c, r + 1, c)) return intArrayOf(r, c, r + 1, c)
            }
        }
        return null
    }

    /** Случайный допустимый ход — для автотеста «как играет новичок». */
    fun randomMove(rnd: Random): IntArray? {
        val found = ArrayList<IntArray>(24)
        for (r in 0 until N) {
            for (c in 0 until N) {
                if (c + 1 < N && swapMakesMatch(r, c, r, c + 1)) found.add(intArrayOf(r, c, r, c + 1))
                if (r + 1 < N && swapMakesMatch(r, c, r + 1, c)) found.add(intArrayOf(r, c, r + 1, c))
            }
        }
        if (found.isEmpty()) return null
        return found[rnd.nextInt(found.size)]
    }

    /**
     * Лучший из `probes` случайно взятых ходов — модель «внимательного»
     * игрока для автотеста баланса. Оценивает ход по немедленным очкам.
     */
    fun bestMove(probes: Int, rnd: Random): IntArray? {
        val found = ArrayList<IntArray>(24)
        for (r in 0 until N) {
            for (c in 0 until N) {
                if (c + 1 < N && swapMakesMatch(r, c, r, c + 1)) found.add(intArrayOf(r, c, r, c + 1))
                if (r + 1 < N && swapMakesMatch(r, c, r + 1, c)) found.add(intArrayOf(r, c, r + 1, c))
            }
        }
        if (found.isEmpty()) return null
        if (found.size <= probes) return found[rnd.nextInt(found.size)]
        var best = found[0]
        var bestScore = -1
        repeat(probes) {
            val m = found[rnd.nextInt(found.size)]
            val score = scoreOfMove(m[0], m[1], m[2], m[3])
            if (score > bestScore) {
                bestScore = score
                best = m
            }
        }
        return best
    }

    /** Немедленные очки за ход без изменения состояния. */
    private fun scoreOfMove(r1: Int, c1: Int, r2: Int, c2: Int): Int {
        val i = r1 * N + c1
        val j = r2 * N + c2
        val a = cells[i] ?: return -1
        val b = cells[j] ?: return -1
        // активация спецфишки заведомо выгоднее обычного совпадения
        if (a.power == 3 || b.power == 3) return 1200
        if (a.power == 2 || b.power == 2) return 900
        if (a.isSpecial || b.isSpecial) return 500
        if (a.type == b.type) return -1
        val ta = a.type
        val tb = b.type
        a.type = tb
        b.type = ta
        var score = 0
        if (hasMatch()) {
            // грубая, но дешёвая оценка: сколько фишек попадёт в тройки
            for (r in 0 until N) {
                for (c in 0 until N) {
                    val t = typeAt(r, c)
                    if (t < 0) continue
                    if (c + 2 < N && typeAt(r, c + 1) == t && typeAt(r, c + 2) == t) score += 20
                    if (r + 2 < N && typeAt(r + 1, c) == t && typeAt(r + 2, c) == t) score += 20
                }
            }
        }
        a.type = ta
        b.type = tb
        return score
    }

    private fun swapMakesMatch(r1: Int, c1: Int, r2: Int, c2: Int): Boolean {
        val i = r1 * N + c1
        val j = r2 * N + c2
        val a = cells[i] ?: return false
        val b = cells[j] ?: return false
        /* Спецфишку можно свайпнуть всегда — это и есть ход. Без этой
           проверки подсказка и автошаффл не видели бы такие ходы, и игра
           могла бы решить, что ходов нет, хотя на поле лежит алмаз. */
        if (a.isSpecial || b.isSpecial) return true
        if (a.type == b.type) return false
        val ta = a.type
        val tb = b.type
        a.type = tb
        b.type = ta
        val hit = hasMatch()
        a.type = ta
        b.type = tb
        return hit
    }

    private fun hasMatch(): Boolean {
        for (r in 0 until N) {
            for (c in 0 until N - 2) {
                val t = typeAt(r, c)
                if (t >= 0 && typeAt(r, c + 1) == t && typeAt(r, c + 2) == t) return true
            }
        }
        for (c in 0 until N) {
            for (r in 0 until N - 2) {
                val t = typeAt(r, c)
                if (t >= 0 && typeAt(r + 1, c) == t && typeAt(r + 2, c) == t) return true
            }
        }
        return false
    }

    // -------------------------------------------------------------- ввод

    /** @return true если обмен принят. */
    fun trySwap(r1: Int, c1: Int, r2: Int, c2: Int): Boolean {
        if (!canAcceptInput()) return false
        if (r1 !in 0 until N || r2 !in 0 until N || c1 !in 0 until N || c2 !in 0 until N) return false
        if (abs(r1 - r2) + abs(c1 - c2) != 1) return false
        val i = r1 * N + c1
        val j = r2 * N + c2
        val a = cells[i] ?: return false
        val b = cells[j] ?: return false

        // логически меняем сразу, чтобы проверить ход
        cells[i] = b
        cells[j] = a
        /* Спецфишку можно свайпнуть с чем угодно — это её смысл.
           Алмаз вообще не требует совпадения: он и есть ход. */
        val special = a.isSpecial || b.isSpecial
        val valid = special || hasMatch()

        sa = a
        sb = b
        sax = c1.toFloat()
        say = r1.toFloat()
        sbx = c2.toFloat()
        sby = r2.toFloat()
        dirX = (c2 - c1).toFloat()
        dirY = (r2 - r1).toFloat()

        a.row = r2; a.col = c2
        b.row = r1; b.col = c1

        // куда игрок ткнул — там и появится новая спецфишка из длинного ряда
        lastMoveRow = r2
        lastMoveCol = c2
        pendingA = if (a.isSpecial) j else -1
        pendingB = if (b.isSpecial) i else -1
        /* Алмаз бьёт по типу того, с кем его свайпнули: именно этого
           игрок и ждёт, когда тащит алмаз на нужный цвет. */
        pendingBlastA = if (a.power == 2) b.type else -1
        pendingBlastB = if (b.power == 2) a.type else -1

        hintA = -1
        hintB = -1
        idleT = 0f

        if (valid) {
            movesLeft--
            setPhase(Phase.SWAP)
            sfx?.swap()
            val f = Juice.forSwap(true)
            if (f.hapticMs > 0L) sfx?.buzz(f.hapticMs, f.hapticAmp)
        } else {
            // откат логики, остаётся только визуальный «тычок»
            cells[i] = a
            cells[j] = b
            a.row = r1; a.col = c1
            b.row = r2; b.col = c2
            pendingA = -1
            pendingB = -1
            setPhase(Phase.BUMP)
            /* Именно reject, а не bump: bump — самый громкий одиночный
               звук в игре, и он звучал на неудачный свайп. Игра не должна
               наказывать за то, что игрок пробует варианты. */
            sfx?.reject()
        }
        return valid
    }

    fun select(r: Int, c: Int) {
        if (phase != Phase.IDLE || finished) return
        if (hintA >= 0) { hintA = -1; hintB = -1 }
        sfx?.tick()
    }

    /**
     * Готов ли мир принять ход прямо сейчас.
     *
     * Нужен слою ввода: во время каскада (SWAP/CLEAR/FALL) ход физически
     * невозможен, и раньше такой свайп просто молча терялся — ни возврата,
     * ни звука. Теперь BoardView видит разницу между «нельзя сейчас» и
     * «ход невалиден» и в первом случае запоминает свайп до конца анимации.
     */
    fun canAcceptInput(): Boolean = phase == Phase.IDLE && !finished && !won

    /** Перемешивает поле без потери прогресса. Вызывается сама, когда ходов нет. */
    fun shuffle() {
        if (finished) return
        if (phase != Phase.IDLE && phase != Phase.RESHUFFLE) return
        val types = IntArray(N * N)
        refillPlayable(types, rng)
        for (i in types.indices) cells[i]?.type = types[i]
        for (t in cells) {
            t?.let {
                it.sx = 0.55f
                it.sy = 0.55f
                it.born = 0.2f
            }
        }
        idleT = 0f
        hintA = -1
        hintB = -1
        sfx?.whoosh(withHaptic = false)
        val f = Juice.forShuffle()
        if (f.ringScale > 0f) fx?.ring(3.5f, 3.5f, 1.7f * f.ringScale)
        if (f.zoom > 0f) fx?.zoom(f.zoom)
        if (f.hapticMs > 0L) sfx?.buzz(f.hapticMs, f.hapticAmp)
        setPhase(Phase.IDLE)
        onCheckpoint?.invoke()
    }

    /** Ходов нет — показываем плашку и через мгновение перемешиваем сами. */
    private fun noMoves() {
        setPhase(Phase.RESHUFFLE)
        /* Через Juice, а не жёсткими числами: раньше здесь стояли
           fx.zoom(0.006f) и sfx.bump() — служебная плашка дёргала поле
           сильнее (0.006), чем следующее за ней перемешивание (0.004). */
        val f = Juice.forNoMoves()
        fx?.stamp(3.5f, 3.0f, fx.text(R.string.no_moves), 0.46f)
        if (f.zoom > 0f) fx?.zoom(f.zoom)
        sfx?.bump()
        if (f.hapticMs > 0L) sfx?.buzz(f.hapticMs, f.hapticAmp)
    }

    // --------------------------------------------------------------- шаг

    fun step(dt: Float) {
        /* Hit-stop: мир стоит 2–3 кадра. Часы партии тоже стоят — иначе гейт
           пиков «съел» бы окно на время остановки. */
        if (hitStop > 0f) {
            hitStop -= dt
            if (hitStop < 0f) hitStop = 0f
            return
        }
        fx?.step(dt)
        phaseT += dt
        clock += dt
        when (phase) {
            Phase.IDLE -> {
                idleT += dt
                /* Подсказка: сначала мягкая — фишки начинают пульсировать,
                   потом текст меняется на прямой призыв. Ходов у нас не
                   отнимает, ничего не навязывает. */
                if (idleT > 4.5f && hintA < 0) {
                    val m = findAnyMove()
                    if (m != null) {
                        hintA = m[0] * N + m[1]
                        hintB = m[2] * N + m[3]
                    }
                }
            }
            Phase.RESHUFFLE -> {
                if (phaseT > 0.85f) shuffle()
            }
            Phase.SWAP -> stepSwap(dt)
            Phase.BUMP -> stepBump(dt)
            Phase.CLEAR -> stepClear(dt)
            Phase.FALL -> stepFall(dt)
            else -> {}
        }
        relax(dt)
    }

    private fun setPhase(p: Phase) {
        phase = p
        phaseT = 0f
    }

    private fun stepSwap(dt: Float) {
        val a = sa ?: return
        val b = sb ?: return
        val dur = Timing.SWAP_MOVE
        val t = min(1f, phaseT / dur)
        val e = Ease.outCubic(t)
        val arc = sin((PI * t).toFloat()) * 0.13f
        a.x = Ease.lerp(sax, sax + dirX, e)
        a.y = Ease.lerp(say, say + dirY, e) - arc
        b.x = Ease.lerp(sbx, sbx - dirX, e)
        b.y = Ease.lerp(sby, sby - dirY, e)
        val s = 1f + sin((PI * t).toFloat()) * 0.13f
        a.sx = s
        a.sy = s
        if (t >= 1f) {
            a.x = a.col.toFloat()
            a.y = a.row.toFloat()
            b.x = b.col.toFloat()
            b.y = b.row.toFloat()
            a.sx = 1f; a.sy = 1f
            sa = null
            sb = null
            cascade = 0
            beginClear()
        }
    }

    private fun stepBump(dt: Float) {
        val a = sa ?: return
        val b = sb ?: return
        /* Возврат чуть медленнее обмена: «не пустили», а не «сломалось». */
        val dur = Timing.SWAP_INVALID_RETURN
        val t = min(1f, phaseT / dur)
        // вперёд на 0.34 и назад
        val k = if (t < 0.32f) Ease.outCubic(t / 0.32f) else 1f - Ease.inOutCubic((t - 0.32f) / 0.68f)
        val off = 0.34f * k
        a.x = sax + dirX * off
        a.y = say + dirY * off
        b.x = sbx - dirX * off
        b.y = sby - dirY * off
        a.sx = 1f - 0.09f * k
        a.sy = 1f - 0.09f * k
        b.sx = 1f - 0.05f * k
        b.sy = 1f - 0.05f * k
        if (t >= 1f) {
            a.x = a.col.toFloat(); a.y = a.row.toFloat()
            b.x = b.col.toFloat(); b.y = b.row.toFloat()
            a.sx = 1f; a.sy = 1f
            b.sx = 1f; b.sy = 1f
            sa = null
            sb = null
            setPhase(Phase.IDLE)
        }
    }

    private fun beginClear() {
        val groups = findMatches()

        /* Спецфишки, поставленные этим ходом, срабатывают только один раз —
           дальше по каскаду их уже нет. */
        val actA = pendingA
        val actB = pendingB
        pendingA = -1
        pendingB = -1
        activeA = actA
        activeB = actB
        activeBlastA = if (actA >= 0) pendingBlastA else -1
        activeBlastB = if (actB >= 0) pendingBlastB else -1
        pendingBlastA = -1
        pendingBlastB = -1

        if (groups.isEmpty() && actA < 0 && actB < 0) {
            finishChain()
            return
        }
        cascade++
        bestCascade = max(bestCascade, cascade)

        /* 1. Длинный ряд рождает спецфишку.
              Пересечение горизонтали и вертикали одного типа даёт БОМБУ.
              Это и буква Г (угол), и буква Т, и все их повороты — ловится
              одно и то же условие «есть общая клетка», поэтому отдельно
              Т разбирать не нужно.
              Пять в линию — алмаз, четыре в линию — заряженная. */
        val promote = HashMap<Int, Int>(6)
        val promoteDir = HashMap<Int, Int>(6)

        val vByCell = HashMap<Int, Group>(16)
        for (g in groups) if (!g.horizontal) for (c in g.cells) vByCell[c] = g
        val bombCells = HashSet<Int>(8)
        for (h in groups) {
            if (!h.horizontal) continue
            for (c in h.cells) {
                val v = vByCell[c] ?: continue
                if (v.type != h.type) continue
                bombCells.add(c)
                break
            }
        }
        for (c in bombCells) {
            promote[c] = 3
            promoteDir[c] = 0
        }

        for (g in groups) {
            if (g.cells.size < 4) continue
            // группа, из которой уже вышла бомба, второй награды не даёт
            if (g.cells.any { bombCells.contains(it) }) continue
            val cell = pickPromotionCell(g)
            if (cell < 0) continue
            if (promote.containsKey(cell)) continue
            promote[cell] = if (g.cells.size >= 5) 2 else 1
            promoteDir[cell] = if (g.horizontal) 0 else 1
        }

        // 2. Собираем, что сносим
        val seen = HashSet<Int>(48)
        for (g in groups) for (idx in g.cells) seen.add(idx)

        // 3. Активации: свайпнутые спецфишки и те, что попали в обычный ряд
        val queue = ArrayDeque<Int>()
        specialsFired = 0
        /* Для отклика считаем РАЗНЫЕ клетки: одна фишка может попасть в
           очередь несколько раз (см. комментарий у specialsFired). */
        val firedIdx = HashSet<Int>(8)
        chargeFired = false
        bombFired = false
        diamondFired = false
        if (actA >= 0) queue.addLast(actA)
        if (actB >= 0) queue.addLast(actB)
        for (idx in seen) {
            val t = cells[idx] ?: continue
            if (t.isSpecial) queue.addLast(idx)
        }
        while (queue.isNotEmpty()) {
            val idx = queue.removeFirst()
            val t = cells[idx] ?: continue
            if (!t.isSpecial) continue
            specialsFired++
            if (firedIdx.add(idx)) {
                when (t.power) {
                    1 -> chargeFired = true
                    2 -> diamondFired = true
                    3 -> bombFired = true
                }
            }
            for (h in blastCells(t, idx)) {
                if (seen.add(h)) {
                    val ht = cells[h] ?: continue
                    if (ht.isSpecial) queue.addLast(h)
                }
            }
        }
        distinctFired = firedIdx.size

        // 4. Клетка-источник спецфишки выживает: убираем её из сноса
        for (idx in promote.keys) seen.remove(idx)

        if (seen.isEmpty() && promote.isEmpty()) {
            finishChain()
            return
        }

        var bonus = 0
        var sumX = 0f
        var sumY = 0f
        var n = 0
        for (g in groups) bonus += (g.cells.size - 3) * 15

        clearing.clear()
        for (idx in seen) {
            val t = cells[idx] ?: continue
            t.dying = true
            t.spin = (if (rng.nextBoolean()) 1f else -1f) * (0.5f + rng.nextFloat() * 0.9f)
            clearing.add(t)
            sumX += t.x
            sumY += t.y
            n++
        }
        val cx = if (n > 0) sumX / n else 3.5f
        val cy = if (n > 0) sumY / n else 3.5f

        // 5. Ставим спецфишки на место выживших клеток
        for ((idx, p) in promote) {
            val t = cells[idx] ?: continue
            t.power = p
            t.powerDir = promoteDir[idx] ?: 0
            t.charge = 1f
            t.sx = 1.32f
            t.sy = 1.32f
            t.born = 0.55f
            // награда должна быть видна и слышна там, где она появилась
            fx?.promoteAt(t.x, t.y, C.TILE[t.type], p)
        }

        /* Очки. Снесённое спецфишкой считается вдвойне: это результат
           подготовки, а не случайности.

           Цепочка умножает ВСЮ волну: две разные спецфишки в одном
           каскаде — ×2, три — ×3, потолок в Game.chainMultiplier. До этого
           вторая спецфишка добавляла только свои 120 очков, и пара
           зарядов в одной линии давала 520 против 400 за один: связка
           почти не отличалась от одиночного взрыва, хотя стоила двух
           редких фишек. Одна спецфишка по-прежнему даёт ×1 — привычные
           400 очков за заряд не меняются. */
        val chainMul = chainMultiplier(distinctFired)
        val gain = (clearing.size * 20 * cascade + bonus + specialsFired * 120) * chainMul
        score += gain

        /* Громкость отклика берём из Juice, а не из головы: он держит
           «бюджет сока» — частое событие тихое, редкое громкое, и не даёт
           двум пиковым эффектам наложиться друг на друга. */
        val biggest = if (groups.isEmpty()) 3 else groups.maxOf { it.cells.size }
        val hasBomb = promote.containsValue(3)
        val hasDiamond = promote.containsValue(2)
        /* Что именно родилось в этом ходе. Раньше сюда приходило только
           «сколько фишек в самой длинной группе», и Г-образная пятёрка
           получала громкость обычной тройки: её самая длинная линия — три.
           Теперь тип награды передаётся явно. */
        val madeKind = when {
            hasBomb -> Juice.SPECIAL_BOMB
            hasDiamond -> Juice.SPECIAL_DIAMOND
            promote.containsValue(1) -> Juice.SPECIAL_CHARGE
            else -> Juice.SPECIAL_NONE
        }
        var j = Juice.forMatchEx(biggest, cascade, clearing.size, madeKind)
        if (distinctFired > 0) {
            /* Громкость — по числу РАЗНЫХ сработавших спецфишек и по тому,
               какие именно сработали. Раньше сюда приходил specialsFired
               (записи в очереди) и флаг «родилась бомба», из-за чего одиночный
               заряд звучал как цепочка, а бомба и алмаз, задетые матчем,
               звучали как заряд. */
            j = Juice.forSpecialFire(
                distinctFired, bombFired, diamondFired, cascade, clearing.size,
            )
        }
        val peak = j.intensity >= Juice.PEAK_LEVEL
        val k = if (!peak) 1f else Juice.claimPeakScale(clock, j.intensity)
        if (k > 0f) {
            if (j.ringScale > 0f) fx?.ring(cx, cy, 1.7f * j.ringScale * k)
            if (j.flashAlpha > 0f) fx?.flash(j.flashAlpha * k)
            fx?.zoom(j.zoom * k)
        }
        /* Отклонённый гейтом пик приглушается не только визуально, но и на
           слух: иначе событие получается несогласованным — «видно слабо,
           слышно как обычно». 0.30 c — примерно длина пикового звука, чтобы
           приглушение не повисло дольше самого события. */
        if (k < 1f) sfx?.duck(k, 0.30f)
        fx?.burst(clearing.map { Triple(it.x, it.y, it.type) }, cascade, j.particlesPerTile)
        fx?.popup(cx, cy, "+$gain", 0.34f * j.popupScale.coerceAtLeast(0.8f), C.INK)
        // штамп комбо — по центру поля, а не над группой: иначе он
        // наезжает на всплывающие очки и оба текста становятся нечитаемыми
        if (cascade > 1) fx?.stamp(3.5f, 3.5f, "×$cascade", 0.62f)
        /* Подпись — по тому, ЧТО СРАБОТАЛО, а не по тому, что родилось.
           До правки «БОМБА!» появлялась ровно тогда, когда бомба не взрывалась,
           а свайп заряда подписывался «АЛМАЗ!». */
        if (fx != null && distinctFired > 0) {
            val label = when {
                /* Множитель — в подписи, а не только в цифре: игрок должен
                   видеть, что цепочка УМНОЖИЛА волну, а не просто добавила
                   сотню очков. */
                distinctFired >= 2 -> "${fx.text(R.string.chain)} ×$chainMul!"
                diamondFired -> fx.text(R.string.diamond)
                bombFired -> fx.text(R.string.bomb)
                chargeFired -> fx.text(R.string.line)
                else -> fx.text(R.string.blast)
            }
            fx.stamp(3.5f, 2.4f, label, 0.5f)
        } else if (fx != null && madeKind != Juice.SPECIAL_NONE) {
            /* Рождение спецфишки — отдельное событие, и подписывается оно
               отдельно: до правки это была единственная причина появления
               «БОМБА!», хотя ничего не взрывалось. */
            val born = when (madeKind) {
                Juice.SPECIAL_BOMB -> R.string.bomb
                Juice.SPECIAL_DIAMOND -> R.string.diamond
                else -> R.string.charge
            }
            val first = promote.keys.firstOrNull()
            val bx = if (first != null) (first % N).toFloat() + 0.5f else 3.5f
            val by = if (first != null) (first / N).toFloat() + 0.5f else 2.4f
            fx.stamp(bx, by, fx.text(born), 0.42f)
        }

        sfx?.pop(cascade, if (groups.isEmpty()) 0 else groups[0].type, j.pitchSemitones)
        if (madeKind != Juice.SPECIAL_NONE) sfx?.promote(madeKind)
        if (cascade > 1) sfx?.cascade(cascade)
        if (distinctFired > 0) sfx?.blast(distinctFired)
        if (j.hapticMs > 0L) sfx?.buzz(j.hapticMs, j.hapticAmp)
        /* Hit-stop: поле замирает на 2–3 кадра в момент удара. Тряски экрана
           нет по философии игры, а вес события нужен — это единственный
           крупный приём «сока», которого в игре не было. */
        hitStop = Juice.hitStopFor(j.intensity, distinctFired)

        setPhase(Phase.CLEAR)
    }

    /* Индексы спецфишек, сработавших в текущем разрешении хода. Нужны,
       чтобы алмаз знал, по какому типу бить. */
    private var activeA = -1
    private var activeB = -1
    private var activeBlastA = -1
    private var activeBlastB = -1

    /**
     * Куда бить спецфишке.
     * Заряженная — весь ряд или столбец, смотря как её собрали.
     * Алмаз — все фишки одного типа: того, с которым его свайпнули.
     * Бомба — квадрат 3×3 вокруг себя.
     */
    private fun blastCells(t: VTile, idx: Int): IntArray {
        val r = idx / N
        val c = idx % N
        return when (t.power) {
            1 -> if (t.powerDir == 0) {
                IntArray(N) { r * N + it }
            } else {
                IntArray(N) { it * N + c }
            }
            3 -> {
                val out = ArrayList<Int>(9)
                for (dr in -1..1) {
                    for (dc in -1..1) {
                        val rr = r + dr
                        val cc = c + dc
                        if (rr in 0 until N && cc in 0 until N) out.add(rr * N + cc)
                    }
                }
                out.toIntArray()
            }
            else -> {
                val target = blastTypeFor(idx, t)
                val out = ArrayList<Int>(24)
                /* Алмаз сносит и собственную клетку: он одноразовый. Пока
                   `if (k == idx) continue` оставлял его на поле, одним
                   алмазом можно было вычищать тип за типом до конца партии —
                   фишка выглядела израсходованной, но оставалась рабочей. */
                out.add(idx)
                for (k in 0 until N * N) {
                    if (k == idx) continue
                    val o = cells[k] ?: continue
                    if (o.type == target) out.add(k)
                }
                out.toIntArray()
            }
        }
    }

    private fun blastTypeFor(idx: Int, t: VTile): Int = when (idx) {
        activeA -> if (activeBlastA >= 0) activeBlastA else t.type
        activeB -> if (activeBlastB >= 0) activeBlastB else t.type
        else -> t.type
    }

    /**
     * Какую клетку группы превратить в спецфишку. Берём ближайшую к месту
     * хода — награда должна появиться под пальцем. Уже заряженную клетку
     * не трогаем: она должна сработать, а не превратиться.
     */
    private fun pickPromotionCell(g: Group): Int {
        var best = -1
        var bestD = Int.MAX_VALUE
        for (idx in g.cells) {
            val r = idx / N
            val c = idx % N
            val d = abs(r - lastMoveRow) + abs(c - lastMoveCol)
            if (d < bestD) {
                bestD = d
                best = idx
            }
        }
        val t = cells[best]
        if (t != null && t.isSpecial) {
            for (idx in g.cells) {
                val o = cells[idx]
                if (o != null && !o.isSpecial) return idx
            }
            return -1
        }
        return best
    }

    private fun stepClear(dt: Float) {
        /* Ступени каскада: каждая следующая волна схлопывается быстрее.
           Раньше здесь стояло жёсткое 0.32 c на любую волну, поэтому ход из
           трёх каскадов занимал больше двух секунд только на CLEAR (замерено:
           CLEAR — половина времени хода). Timing.cascadeStep держит пол
           0.12 c, чтобы волна оставалась отдельным читаемым событием. */
        val dur = Timing.cascadeStep(cascade)
        val stagger = Timing.cascadeStagger(cascade)
        for (i in clearing.indices) {
            val t = clearing[i]
            /* Небольшая задержка по порядку: фишки схлопываются волной,
               а не все разом. И амплитуда роста маленькая — иначе соседние
               фишки раздуваются и слипаются в одну кляксу. */
            val lag = i * stagger
            val p = ((phaseT - lag) / dur).coerceIn(0f, 1f)
            if (p <= 0f) continue
            val grow = if (p < 0.22f) p / 0.22f else 1f
            val shrink = if (p <= 0.22f) 1f else (1f - (p - 0.22f) / 0.78f).pow(1.7f)
            val s = (1f + 0.13f * Ease.outCubic(grow)) * shrink
            t.sx = s
            t.sy = s
            t.rot = t.spin * p * 0.30f
            t.alpha = 1f - Ease.smoothstep(0.5f, 1f, p)
        }
        if (phaseT >= dur + clearing.size * stagger) {
            for (t in clearing) {
                val idx = t.row * N + t.col
                if (idx in cells.indices && cells[idx] === t) cells[idx] = null
            }
            clearing.clear()
            beginFall()
        }
    }

    private fun beginFall() {
        var spawned = 0
        for (c in 0 until N) {
            var write = N - 1
            for (r in N - 1 downTo 0) {
                val t = cells[r * N + c]
                if (t != null) {
                    if (write != r) {
                        cells[write * N + c] = t
                        cells[r * N + c] = null
                        t.row = write
                    }
                    write--
                }
            }
            var above = 0
            for (r in write downTo 0) {
                val t = VTile(rng.nextInt(TYPES))
                t.row = r
                t.col = c
                t.x = c.toFloat()
                t.y = -1f - above
                t.born = 0f
                cells[r * N + c] = t
                above++
                spawned++
            }
        }
        fallT = 0f
        setPhase(Phase.FALL)
        if (spawned > 0) sfx?.drop()
    }

    private var fallT = 0f

    private fun stepFall(dt: Float) {
        fallT += dt
        val g = 62f
        var moving = false
        for (i in 0 until N * N) {
            val t = cells[i] ?: continue
            val ty = t.row.toFloat()
            if (t.y < ty - 0.0005f || abs(t.vy) > 0.55f) {
                moving = true
                t.vy += g * dt
                t.y += t.vy * dt
                if (t.y >= ty) {
                    val impact = t.vy
                    t.y = ty
                    /* Squash&stretch — самая «прыгучая» часть анимации,
                       поэтому при reduceMotion её выключаем целиком. */
                    val squash = if (Juice.reduceMotion) 0f else 1f
                    if (impact > 5.5f) {
                        t.vy = -impact * 0.20f
                        val k = min(0.26f, impact * 0.017f) * squash
                        t.sx = 1f + k
                        t.sy = 1f - k
                        if (impact > 8f) sfx?.land()
                    } else {
                        t.vy = 0f
                        val k = min(0.20f, impact * 0.016f) * squash
                        t.sx = 1f + k
                        t.sy = 1f - k
                    }
                }
            }
        }
        if (!moving || fallT > 1.6f) {
            for (i in 0 until N * N) {
                val t = cells[i] ?: continue
                t.y = t.row.toFloat()
                t.vy = 0f
            }
            if (hasMatch()) {
                beginClear()
            } else {
                finishChain()
            }
        }
    }

    private fun finishChain() {
        cascade = 0
        specialsFired = 0
        activeA = -1
        activeB = -1
        activeBlastA = -1
        activeBlastB = -1
        val run = endless
        if (run != null) {
            finishChainEndless(run)
            return
        }
        if (score >= target && !won) {
            won = true
            /* Звёзды — за запас ходов, а не за абсолютный счёт:
               это награда за эффективность, и она не превращается
               в валюту. Следующий уровень звёздами не блокируется. */
            val spare = movesLeft.toFloat() / totalMoves.coerceAtLeast(1)
            stars = when {
                spare >= 0.30f -> 3
                spare >= 0.10f -> 2
                else -> 1
            }
            setPhase(Phase.WIN)
            val f = Juice.forWin(stars)
            fx?.confetti(f.particlesPerTile)
            if (f.flashAlpha > 0f) fx?.flash(f.flashAlpha)
            if (f.zoom > 0f) fx?.zoom(f.zoom)
            if (f.ringScale > 0f) fx?.ring(3.5f, 3.5f, 1.7f * f.ringScale)
            sfx?.win()
            /* Тактильный канал победы — из Juice, а не зашитый в Sfx: паттерн
               должен совпадать с тем, что описано в лестнице. */
            sfx?.buzzPattern(Juice.winPatternMs(), Juice.winPatternAmps())
            return
        }
        if (movesLeft <= 0) {
            finished = true
            setPhase(Phase.LOSE)
            sfx?.lose()
            val f = Juice.forLose()
            if (f.hapticMs > 0L) sfx?.buzz(f.hapticMs, f.hapticAmp)
            return
        }
        setPhase(Phase.IDLE)
        idleT = 0f
        // Never save a dead board: shuffle() checkpoints the playable replacement.
        if (findAnyMove() == null) noMoves() else onCheckpoint?.invoke()
    }

    /**
     * Конец каскада в марафоне. Отличий от кампании три:
     *  - вместо победы — переход на следующую ступень (порог накопительный,
     *    поэтому счёт не сбрасывается, а растёт дальше);
     *  - за ступень выдаются ходы, и только когда они кончились, забег
     *    завершается (`finished`), а `won` остаётся false — это не победа
     *    над уровнем, а конец забега;
     *  - `won` не выставляется никогда: карточку результата марафона
     *    рисует отдельная ветка, и она не должна попасть в «ПРОЙДЕН».
     *
     * Цикл, а не один if: один каскад может перескочить сразу две ступени
     * (на ранних порогах это реально). Показываем одну отметку о последней
     * ступени и сумму выданных ходов — иначе на поле окажется три штампа
     * друг поверх друга.
     */
    private fun finishChainEndless(run: EndlessRun) {
        var granted = 0
        var ups = 0
        /* Потолок на всякий случай: порог строго растёт, так что цикл
           конечен и без него, но зависание в каскаде — это ровно тот класс
           багов, который автотест обязан ловить, а не «вроде не бывает». */
        while (score >= target && ups < 64) {
            granted += run.advance()
            target = run.threshold
            ups++
        }
        if (ups > 0) {
            movesLeft += granted
            stageUp(run.stage, granted, ups)
        }
        if (movesLeft <= 0) {
            finished = true
            setPhase(Phase.LOSE)
            /* Звук конца забега решает слой отрисовки: он один знает,
               побит ли рекорд. Отсюда «проигрыш» не играем — марафон
               не проигран, он просто закончился. */
            return
        }
        setPhase(Phase.IDLE)
        idleT = 0f
        onCheckpoint?.invoke()
        if (findAnyMove() == null) noMoves()
    }

    /**
     * Момент перехода на новую ступень. Громкость берём из Juice: ступень —
     * событие редкое, но не пиковое. Вспышку разрешаем только там, где Juice
     * её даёт (высокие ступени), и только через claimPeak — иначе она
     * наложится на вспышку каскада, который эту ступень и принёс.
     */
    private fun stageUp(stage: Int, granted: Int, ups: Int) {
        val f = Juice.forStageUp(stage)
        /* Разносим штамп и попап по вертикали и уводим их из ЦЕНТРА поля.
           Центр занят штампом комбо «×N», а он живёт ещё ~0.6 c после
           последнего каскада — то есть ровно в момент перехода ступени.
           Раньше оба текста оказывались в одной точке, и бумажная обводка
           штампа «ЭТАП» съедала попап «+N ХОДОВ» целиком. */
        fx?.stamp(3.5f, 1.2f, "${fx.text(R.string.stage)} $stage", 0.62f)
        fx?.popupHalo(3.5f, 6.2f, "+${fx.moves(granted)}", 0.40f, C.INK)
        /* Вспышку и зум выше порога пика пропускаем через бюджет Juice:
           ступень обычно приходит сразу после каскада, и два пика подряд
           дают «двойную вспышку» вместо одного читаемого события.
           Через claimPeakScale, как в beginClear: отклонённый пик должен быть
           ПРИГЛУШЁННЫМ, а не исчезнуть — иначе один ход даёт два разных
           поведения гейта, и событие «слышно, но не видно». */
        if (f.intensity >= Juice.PEAK_LEVEL) {
            val k = Juice.claimPeakScale(clock, f.intensity)
            if (f.flashAlpha > 0f) fx?.flash(f.flashAlpha * k)
            if (f.zoom > 0f) fx?.zoom(f.zoom * k)
            /* Приглушение — на всех каналах, а не только на визуальном. */
            if (k < 1f) sfx?.duck(k, 0.30f)
        } else if (f.zoom > 0f) {
            fx?.zoom(f.zoom)
        }
        sfx?.stageUp(stage, ups)
        if (f.hapticMs > 0L) sfx?.buzz(f.hapticMs, f.hapticAmp)
    }

    private fun relax(dt: Float) {
        val k = min(1f, dt * 15f)
        for (i in 0 until N * N) {
            val t = cells[i] ?: continue
            if (t.dying) continue
            t.sx += (1f - t.sx) * k
            t.sy += (1f - t.sy) * k
            t.rot += (0f - t.rot) * k
            t.alpha = 1f
            if (t.born < 1f) t.born = min(1f, t.born + dt * 6f)
            // кольцо появления спецфишки живёт ~0.45 с и гаснет
            if (t.charge > 0f) t.charge = max(0f, t.charge - dt * 2.2f)
            if (phase != Phase.SWAP && phase != Phase.BUMP && phase != Phase.FALL) {
                t.x += (t.col - t.x) * k
                t.y += (t.row - t.y) * k
            }
        }
        if (phase == Phase.WIN || phase == Phase.LOSE) {
            // ничего не двигаем, победа уже показана
        }
    }

    /** Для отладочной проверки: сколько очков сейчас за ход. */
    fun debugAveragePerMove(): Float = if (totalMoves - movesLeft > 0) score.toFloat() / (totalMoves - movesLeft) else 0f

    // ---------------------------------------------------------- чекпоинт

    /*
     * Сохранение партии «как есть». Нужно, чтобы закрытие приложения —
     * в том числе выгрузка из памяти системой — не отнимало прогресс.
     * Пишем на каждом ходу, в момент, когда каскад доиграл и поле
     * успокоилось: в середине анимации логическое состояние ещё «врёт».
     *
     * Формат — одна строка без библиотек сериализации:
     *   level|difficulty|score|movesLeft|target|endlessStage|64 символа поля
     * Каждая фишка — один символ: (тип + сила*8 + направление*32) + 33.
     * Пустая клетка — '~'. Разделитель '|' в этот диапазон не попадает,
     * поэтому разбор однозначный.
     */

    /** @return пустую строку, если сохранять нечего (партия уже кончена). */
    fun saveState(): String {
        if (finished || won) return ""
        if (phase != Phase.IDLE) return ""
        val sb = StringBuilder(96)
        sb.append(level).append('|')
        sb.append(plan.difficulty.delta).append('|')
        sb.append(score).append('|')
        sb.append(movesLeft).append('|')
        sb.append(target).append('|')
        sb.append(endless?.stage ?: 0).append('|')
        for (i in 0 until N * N) {
            val t = cells[i]
            if (t == null) {
                sb.append('~')
            } else {
                sb.append((t.type + t.power * 8 + t.powerDir * 32 + 33).toChar())
            }
        }
        return sb.toString()
    }

    /**
     * Накладывает сохранённое состояние на уже построенную партию.
     * @return false, если строка битая — тогда остаёмся на свежем поле,
     *   а не показываем игроку сломанную доску.
     */
    fun applyState(s: String): Boolean {
        val c = parseCkpt(s) ?: return false
        val parsed = arrayOfNulls<VTile>(N * N)
        for (i in 0 until N * N) {
            val v = c.body[i].code - 33
            val t = VTile(v % 8)
            t.power = (v % 32) / 8
            t.powerDir = v / 32
            t.row = i / N
            t.col = i % N
            t.x = t.col.toFloat()
            t.y = t.row.toFloat()
            parsed[i] = t
        }
        // всё распарсилось — только теперь трогаем партию
        for (i in 0 until N * N) cells[i] = parsed[i]
        score = c.score
        movesLeft = c.movesLeft
        target = c.target
        if (endless != null && c.endlessStage > 0) endless.restore(c.endlessStage)
        idleT = 0f
        hintA = -1
        hintB = -1
        setPhase(Phase.IDLE)
        // Older builds could checkpoint just before a reshuffle.
        if (hasMatch() || findAnyMove() == null) shuffle()
        return true
    }
}

/**
 * Разобранный чекпоинт. Отдельный тип, а не массив чисел, потому что по
 * нему принимается решение «продолжать партию или начинать заново», и
 * читать это решение нужно без знания формата строки (см. BoardView).
 */
class Ckpt(
    /** Уровень, которому принадлежит партия. Меню сравнивает его со «фронтиром». */
    val level: Int,
    /** Сложность, с которой партия игралась: по ней строится тот же план. */
    val difficulty: Int,
    val score: Int,
    val movesLeft: Int,
    val target: Int,
    /** Ступень марафона; 0 — обычная кампания. */
    val endlessStage: Int,
    /** 64 символа поля — уже проверенной длины. */
    val body: String,
)

/**
 * Разбор строки чекпоинта (формат см. в [Game.saveState]).
 * @return null, если строка битая или чужого формата: вызывающий решает,
 *   начинать заново или просто выбросить сохранение.
 */
fun parseCkpt(s: String): Ckpt? {
    val p = s.split('|')
    if (p.size != 7) return null
    val body = p[6]
    if (body.length != N * N) return null
    for (ch in body) {
        val value = ch.code - 33
        if (value !in 0..61 || value % 8 >= TYPES) return null
    }
    return Ckpt(
        level = p[0].toIntOrNull() ?: return null,
        difficulty = p[1].toIntOrNull() ?: return null,
        score = p[2].toIntOrNull() ?: return null,
        movesLeft = p[3].toIntOrNull() ?: return null,
        target = p[4].toIntOrNull() ?: return null,
        endlessStage = p[5].toIntOrNull() ?: return null,
        body = body,
    ).takeIf {
        it.level > 0 && it.difficulty in -1..1 && it.score >= 0 && it.movesLeft > 0 &&
            it.target > it.score && it.endlessStage >= 0
    }
}
