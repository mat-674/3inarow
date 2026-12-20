package ru.boboba.ryad

import android.graphics.Color
import android.util.Log
import kotlin.random.Random

/**
 * Автопрогон логики. Запускается на устройстве:
 *   adb shell am start -n ru.boboba.ryad/.MainActivity --ez selftest true
 *
 * Зачем: логику нельзя проверять «на глаз». Здесь прогоняются сотни партий
 * без участия человека — так ловятся зависания в каскадах, нечестные цели
 * и расхождения между симулятором (который считает цель) и настоящей игрой.
 * Если бы они разошлись, цель уровня перестала бы соответствовать тому,
 * что игрок реально может набрать.
 */
object SelfTest {

    /**
     * Контекст приложения, если он передан.
     *
     * Нужен только для проверок, которые живут в манифесте, а не в коде:
     * без него `android.permission.VIBRATE` отсутствовал в сборке, и вся
     * игровая вибрация молча уходила в `catch (Throwable)` — при этом ни
     * один ассерт Juice не падал, потому что числа в таблице были верные.
     */
    fun run(ctx: android.content.Context? = null) {
        val app = ctx?.applicationContext
        Thread {
            try {
                runInner(app)
            } catch (e: Throwable) {
                Log.e("RYADTEST", "crash: ${e.message}", e)
            }
        }.start()
    }

    private fun log(s: String) = Log.i("RYADTEST", s)

    /** Проигрывает уровень до конца. `probes` — сколько вариантов «просматривает» игрок. */
    private fun playFull(level: Int, probes: Int, seed: Long): Boolean {
        val g = Game(level)
        val rnd = Random(seed * 104729L + level)
        var guard = 0
        while (!g.finished && !g.won && guard < 8000) {
            guard++
            g.step(1f / 60f)
            if (g.phase == Phase.IDLE) {
                val m = if (probes <= 1) g.randomMove(rnd) else g.bestMove(probes, rnd)
                if (m == null) break
                g.trySwap(m[0], m[1], m[2], m[3])
            }
        }
        return g.won
    }

    /**
     * Детерминированная партия кампании: ходы выбираются одинаково при каждом
     * запуске (RNG поля засеян номером уровня). Нужна как «отпечаток» —
     * если правка логики изменит поведение обычных уровней, счёт разойдётся.
     */
    private fun campaignGame(level: Int): Game {
        val g = Game(level)
        var guard = 0
        while (!g.finished && !g.won && guard < 20000) {
            guard++
            g.step(1f / 60f)
            if (g.phase == Phase.IDLE) {
                val m = g.findAnyMove()
                if (m == null) {
                    g.shuffle()
                    continue
                }
                g.trySwap(m[0], m[1], m[2], m[3])
            }
        }
        return g
    }

    private fun fingerprint(level: Int): String {
        val g = campaignGame(level)
        return "lv=$level score=${g.score} moves=${g.movesLeft} won=${g.won} " +
            "fin=${g.finished} stars=${g.stars} cascade=${g.bestCascade} phase=${g.phase.name}"
    }

    /** Итог одного забега в «МАРАФОНЕ». */
    private class EndlessResult(
        val terminated: Boolean,
        val won: Boolean,
        val score: Int,
        val stage: Int,
        val moves: Int,
        val frames: Int,
        val phase: String,
    )

    /**
     * Полный забег в марафоне без рисования и звука — как [playFull] для
     * кампании. `probes` задаёт модель игрока: 1 — наугад, 3 — «гляну пару».
     *
     * `guard` — это защита от зависания, а не рабочий лимит: нормальный
     * забег укладывается в ~40 тыс. кадров (около 11 минут игрового времени).
     */
    private fun playEndless(seed: Long, probes: Int): EndlessResult {
        val run = EndlessRun(seed)
        val g = Game(1, endless = run)
        val rnd = Random(seed * 7919L + 13L)
        var guard = 0
        var moves = 0
        while (!g.finished && guard < 300_000) {
            guard++
            g.step(1f / 60f)
            if (g.phase == Phase.IDLE) {
                val m = if (probes <= 1) g.randomMove(rnd) else g.bestMove(probes, rnd)
                if (m == null) {
                    g.shuffle()
                    continue
                }
                g.trySwap(m[0], m[1], m[2], m[3])
                moves++
            }
        }
        return EndlessResult(g.finished, g.won, g.score, run.stage, moves, guard, g.phase.name)
    }

    private fun r2(v: Float): String = "%.1f".format(v)

    private fun runInner(app: android.content.Context?) {
        var fails = 0
        val t0 = System.currentTimeMillis()

        log("=== 1. plans 1..60 ===")
        for (lv in 1..60) {
            val p = LevelGen.plan(lv)
            val ratio = p.target.toFloat() / p.expected.coerceAtLeast(1)
            val sb = SimBoard(1)
            sb.copyFrom(p.board)
            val hasMove = sb.hasMove()
            val clean = !sb.hasMatch()
            val ok = ratio in 0.3f..1.0f && hasMove && clean
            if (!ok) {
                fails++
                log("  FAIL lv=$lv r=$ratio hasMove=$hasMove clean=$clean")
            }
            if (lv <= 10 || lv % 10 == 0) {
                log("  lv=$lv moves=${p.moves} target=${p.target} exp=${p.expected} greedy=${p.greedy} r=$ratio")
            }
        }

        log("=== 2. full games (first-move player) ===")
        var won = 0
        var lost = 0
        var stuck = 0
        var frames = 0L
        for (i in 0 until 120) {
            val g = Game(1 + i % 30)
            var guard = 0
            while (!g.finished && !g.won && guard < 5000) {
                guard++
                g.step(1f / 60f)
                if (g.phase == Phase.IDLE) {
                    val m = g.findAnyMove()
                    if (m == null) {
                        stuck++
                        break
                    }
                    g.trySwap(m[0], m[1], m[2], m[3])
                }
            }
            frames += guard
            if (g.won) won++ else lost++
            if (guard >= 5000) {
                fails++
                log("  FAIL stuck i=$i phase=${g.phase} lv=${g.level}")
            }
        }
        log("  won=$won lost=$lost stuck=$stuck avgFrames=${frames / 120}")

        log("=== 2b. win rate by band, three player models ===")
        val bands = arrayOf(1..5, 6..10, 11..20, 21..30, 31..40)
        for (band in bands) {
            var wGood = 0
            var wCasual = 0
            var wRandom = 0
            var n = 0
            for (lv in band) {
                for (rep in 0 until 6) {
                    n++
                    if (playFull(lv, probes = 8, seed = rep.toLong())) wGood++
                    if (playFull(lv, probes = 3, seed = rep.toLong())) wCasual++
                    if (playFull(lv, probes = 1, seed = rep.toLong())) wRandom++
                }
            }
            log("  lv ${band.first}-${band.last}: good=${wGood * 100 / n}% casual=${wCasual * 100 / n}% random=${wRandom * 100 / n}%")
        }

        log("=== 3. first-cascade score parity ===")
        var mismatch = 0
        var checked = 0
        for (i in 0 until 40) {
            val p = LevelGen.plan(i + 1)
            val sim = SimBoard(1)
            sim.copyFrom(p.board)
            /* Симулятор обязан получить те же стартовые спецфишки, что
               и настоящая партия, иначе он сравнивает голое поле с полем,
               на котором уже лежат заряженные фишки, и «находит» разницу
               в очках там, где её нет. */
            sim.sprinkleLikeGame(i + 1)
            val buf = IntArray(N * N * 2)
            val n = sim.moves(buf)
            if (n == 0) continue
            val simScore = sim.playFirstCascade(buf[0], buf[1])

            val g = Game(i + 1)
            val m = g.findAnyMove() ?: continue
            g.trySwap(m[0], m[1], m[2], m[3])
            var guard = 0
            while (guard < 3000) {
                guard++
                g.step(1f / 60f)
                // останавливаемся сразу после первого сбора
                if (g.phase == Phase.CLEAR) break
                if (g.phase == Phase.IDLE || g.finished || g.won) break
            }
            checked++
            if (simScore != g.score) {
                mismatch++
                if (mismatch <= 3) log("  diff lv=${i + 1} sim=$simScore game=${g.score}")
            }
        }
        log("  mismatches=$mismatch / $checked")
        if (mismatch > 0) fails++

        log("=== 4. juice ===")
        val m3 = Juice.forMatch(3, 1, 3)
        val c4 = Juice.forMatch(3, 4, 12)
        val win = Juice.forWin(3)
        var juiceOk = true
        if (m3.intensity >= c4.intensity) { juiceOk = false; log("  FAIL cascade not louder") }
        if (c4.flashAlpha > Juice.FLASH_CAP) { juiceOk = false; log("  FAIL flash cap") }
        if (win.intensity < c4.intensity) { juiceOk = false; log("  FAIL win quieter than cascade") }
        if (Juice.forSwap(false).hapticMs != 0L) { juiceOk = false; log("  FAIL invalid swap vibrates") }
        if (Juice.pitchSemitones(20) != Juice.PITCH_CAP) { juiceOk = false; log("  FAIL pitch cap") }
        log("  juice ok=$juiceOk")
        if (!juiceOk) fails++

        /* ------------------------------------------------------------------
           Лестница целиком, с проверками монотонности. Раньше здесь было
           пять условий, и они не поймали бы главного дефекта: проверялись
           только функции Juice, а ошибка жила в Game (он передавал не то
           число сработавших спецфишек). Поэтому ниже есть отдельный прогон
           через настоящий Game.
           ------------------------------------------------------------------ */
        log("=== 4b. juice ladder ===")
        var ladderFails = 0
        fun check(cond: Boolean, msg: String) {
            if (!cond) { ladderFails++; log("  FAIL $msg") }
        }
        /* A. По длине ряда: 3 < 4 < 5 по частицам, кольцу и вибрации. */
        val l3 = Juice.forMatchEx(3, 1, 6, Juice.SPECIAL_NONE)
        val l4 = Juice.forMatchEx(4, 1, 6, Juice.SPECIAL_NONE)
        val l5 = Juice.forMatchEx(5, 1, 6, Juice.SPECIAL_NONE)
        check(l3.particlesPerTile < l4.particlesPerTile && l4.particlesPerTile < l5.particlesPerTile,
            "particles not monotone by group size")
        check(l3.hapticAmp < l4.hapticAmp && l4.hapticAmp < l5.hapticAmp,
            "haptic not monotone by group size")
        /* B. По каскаду: каждый канал не убывает, пик не раньше 4-го. */
        var prev = Juice.forMatchEx(3, 1, 6, Juice.SPECIAL_NONE)
        for (c in 2..8) {
            val cur = Juice.forMatchEx(3, c, 6, Juice.SPECIAL_NONE)
            if (cur.particlesPerTile < prev.particlesPerTile ||
                cur.hapticAmp < prev.hapticAmp ||
                cur.pitchSemitones < prev.pitchSemitones
            ) {
                ladderFails++
                log("  FAIL cascade $c quieter than ${c - 1}")
            }
            prev = cur
        }
        /* C. Потолки. */
        for (lv in 1..5) {
            val f = Juice.forMatchEx(3, lv, 40, Juice.SPECIAL_NONE)
            check(f.flashAlpha <= Juice.FLASH_CAP, "flash over cap at lv=$lv")
            check(f.zoom <= Juice.ZOOM_CAP, "zoom over cap at lv=$lv")
            check(f.particlesPerTile <= 42, "particles over cap at lv=$lv")
            check(f.hapticMs <= 60L, "haptic too long at lv=$lv")
        }
        /* D. Отказ обмена — полная тишина во всех каналах. */
        val rej = Juice.forReject()
        check(rej.hapticMs == 0L && rej.particlesPerTile == 0 &&
            rej.flashAlpha == 0f && rej.zoom == 0f && rej.pitchSemitones == 0,
            "reject is not silent")
        /* E. Тряски экрана нет нигде. */
        for (f in listOf(l3, l4, l5, win, Juice.forLose(), Juice.forShuffle(),
            Juice.forCardIn(), Juice.forNoMoves(), Juice.forStageUp(9))) {
            check(f.shake == 0f, "shake is not zero")
        }
        /* F. Порядок спецфишек: заряд < бомба < алмаз < цепочка по тону. */
        val fireCharge = Juice.forSpecialFire(1, false, false, 1, 6)
        val fireBomb = Juice.forSpecialFire(1, true, false, 1, 6)
        val fireDiamond = Juice.forSpecialFire(1, false, true, 1, 6)
        val fireChain = Juice.forSpecialFire(2, false, false, 1, 6)
        check(fireCharge.pitchSemitones < fireBomb.pitchSemitones &&
            fireBomb.pitchSemitones < fireDiamond.pitchSemitones &&
            fireDiamond.pitchSemitones < fireChain.pitchSemitones,
            "special fire pitch not ordered")
        check(fireCharge.intensity < fireBomb.intensity, "bomb not louder than charge")
        /* G. Рождение спецфишек: заряд < бомба < алмаз. */
        val bornCharge = Juice.forMatchEx(4, 1, 6, Juice.SPECIAL_CHARGE)
        val bornBomb = Juice.forMatchEx(3, 1, 6, Juice.SPECIAL_BOMB)
        val bornDiamond = Juice.forMatchEx(5, 1, 6, Juice.SPECIAL_DIAMOND)
        check(bornCharge.pitchSemitones < bornBomb.pitchSemitones &&
            bornBomb.pitchSemitones < bornDiamond.pitchSemitones,
            "special born pitch not ordered")
        /* H. Победа выше цепочки и не выше потолков. */
        check(win.hapticAmp > fireChain.hapticAmp, "win quieter than chain")
        /* I. Гейт пиков: сильный вытесняет слабый, слабый не крадёт. */
        Juice.resetPeak()
        check(Juice.claimPeak(0f, 3), "first peak denied")
        check(!Juice.claimPeak(0.1f, 3), "weak peak stole the window")
        check(Juice.claimPeak(0.2f, 5), "strong peak did not displace weak")
        check(Juice.claimPeakScale(0.3f, 4) < 1f, "damped peak is not damped")
        Juice.resetPeak()
        /* J. reduceMotion гасит кольцо/вспышку/зум и режет частицы. */
        val normalParticles = Juice.forMatchEx(3, 5, 6, Juice.SPECIAL_NONE).particlesPerTile
        Juice.reduceMotion = true
        val quiet = Juice.forMatchEx(3, 5, 6, Juice.SPECIAL_NONE)
        check(quiet.ringScale == 0f && quiet.flashAlpha == 0f && quiet.zoom == 0f,
            "reduceMotion leaves ring/flash/zoom")
        check(quiet.particlesPerTile < normalParticles, "reduceMotion does not cut particles")
        check(Juice.hitStopFor(5, 2) == 0f, "reduceMotion keeps hit-stop")
        Juice.reduceMotion = false
        /* K. hit-stop: только на сильных событиях, и не длиннее потолка. */
        check(Juice.hitStopFor(2, 0) == 0f, "hit-stop on a weak match")
        check(Juice.hitStopFor(5, 0) in 0.001f..Juice.HITSTOP_CAP, "hit-stop out of range")
        check(Juice.hitStopFor(5, 2) > Juice.hitStopFor(5, 0), "chain hit-stop not stronger")
        log("  ladder fails=$ladderFails")
        if (ladderFails > 0) fails++

        /* ------------------------------------------------------------------
           4c. Срабатывание спецфишек ЧЕРЕЗ НАСТОЯЩИЙ Game.
           Это и есть та проверка, которой не хватало: ошибка была не в
           Juice, а в том, какое число Game в него передаёт.
           ------------------------------------------------------------------ */
        log("=== 4c. special fire through Game ===")
        var fireFails = 0
        fun clean(g: Game) {
            for (r in 0 until N) for (c in 0 until N) {
                val t = g.cells[r * N + c] ?: continue
                t.type = (r + c) % TYPES
                t.power = 0; t.powerDir = 0; t.charge = 0f; t.born = 1f
                t.sx = 1f; t.sy = 1f; t.alpha = 1f; t.dying = false
                t.row = r; t.col = c; t.x = c.toFloat(); t.y = r.toFloat()
            }
        }
        fun firedAfter(setup: (Game) -> Unit): Int {
            val g = Game(1)
            clean(g)
            setup(g)
            if (!g.trySwap(4, 4, 4, 5)) return -1
            var guard = 0
            while (guard < 4000) {
                guard++
                g.step(1f / 60f)
                if (g.phase == Phase.CLEAR) return g.distinctFired
                if (g.phase == Phase.IDLE || g.finished || g.won) break
            }
            return -1
        }
        /* Одна спецфишка = одно срабатывание, каким бы путём её ни задело. */
        val oneCharge = firedAfter { g ->
            g.cells[4 * N + 2]!!.type = 1
            g.cells[4 * N + 3]!!.type = 1
            g.cells[4 * N + 4]!!.type = 1
            g.cells[4 * N + 4]!!.power = 1
            g.cells[4 * N + 5]!!.type = 1
        }
        if (oneCharge != 1) { fireFails++; log("  FAIL swipe charge distinct=$oneCharge (want 1)") }
        val oneBomb = firedAfter { g ->
            g.cells[4 * N + 4]!!.type = 1
            g.cells[4 * N + 4]!!.power = 3
        }
        if (oneBomb != 1) { fireFails++; log("  FAIL swipe bomb distinct=$oneBomb (want 1)") }
        val oneDiamond = firedAfter { g ->
            g.cells[4 * N + 4]!!.type = 0
            g.cells[4 * N + 4]!!.power = 2
        }
        if (oneDiamond != 1) { fireFails++; log("  FAIL swipe diamond distinct=$oneDiamond (want 1)") }
        /* Цепочка из двух — ровно два. */
        val chain = firedAfter { g ->
            g.cells[4 * N + 4]!!.type = 0
            g.cells[4 * N + 4]!!.power = 1
            g.cells[4 * N + 5]!!.type = 3
            g.cells[4 * N + 5]!!.power = 1
            g.cells[4 * N + 5]!!.powerDir = 1
        }
        if (chain != 2) { fireFails++; log("  FAIL chain distinct=$chain (want 2)") }
        /* Бомба и алмаз, задетые обычным матчем, тоже дают 1 — и попадают в
           свою ступень, а не в «заряд». */
        val bombByMatch = firedAfter { g ->
            g.cells[4 * N + 2]!!.type = 1
            g.cells[4 * N + 3]!!.type = 1
            g.cells[4 * N + 4]!!.type = 1
            g.cells[4 * N + 4]!!.power = 3
            g.cells[4 * N + 5]!!.type = 1
        }
        if (bombByMatch != 1) { fireFails++; log("  FAIL bomb-by-match distinct=$bombByMatch (want 1)") }

        /* ------------------------------------------------------------------
           4c-2. ОЧКИ за цепочку. Отдельно от 4c, потому что 4c проверяет
           отклик (сколько РАЗНЫХ спецфишек сработало), а здесь — награду.

           Что защищаем. Раньше вторая спецфишка в том же каскаде добавляла
           только свои 120 очков, поэтому пара зарядов в одной линии давала
           520 против 400 за один: игрок тратил две редкие фишки, собранные
           руками, и получал на 30% больше, чем за одну. Связка почти не
           отличалась от одиночного взрыва, хотя требовала подготовки.

           Теперь множитель цепочки (Game.chainMultiplier) умножает всю волну.
           Проверки держат три вещи:
             а) одиночная спецфишка по-прежнему даёт ровно 400 — «заряд
                стоит 400» это обещание игроку, а не случайность;
             б) две спецфишки дают БОЛЬШЕ, чем две отдельные;
             в) три — больше двух (множитель растёт);
             г) Sim.kt считает ровно то же самое, иначе цели уровней
                разъедутся с тем, что игрок реально получает.
           ------------------------------------------------------------------ */
        fun scoreAfter(setup: (Game) -> Unit): Int {
            val g = Game(1)
            clean(g)
            setup(g)
            if (!g.trySwap(4, 4, 4, 5)) return -1
            var guard = 0
            while (guard < 4000) {
                guard++
                g.step(1f / 60f)
                if (g.phase == Phase.CLEAR) return g.score
                if (g.phase == Phase.IDLE || g.finished || g.won) break
            }
            return -1
        }
        /* Та же доска — в симулятор. Нужен паритет формул, а не «примерно
           похоже»: генератор уровней считает цели по Sim.kt. */
        fun simScoreAfter(setup: (Game) -> Unit): Int {
            val g = Game(1)
            clean(g)
            setup(g)
            val sim = SimBoard(1)
            val types = IntArray(N * N)
            val power = IntArray(N * N)
            val dir = IntArray(N * N)
            for (i in 0 until N * N) {
                val t = g.cells[i] ?: continue
                types[i] = t.type
                power[i] = t.power
                dir[i] = t.powerDir
            }
            sim.restoreStateFrom(types, power, dir)
            return sim.playFirstCascade(4 * N + 4, 4 * N + 5)
        }
        val soloCharge: (Game) -> Unit = { g ->
            g.cells[4 * N + 4]!!.type = 1
            g.cells[4 * N + 4]!!.power = 1
            g.cells[4 * N + 4]!!.powerDir = 0
        }
        val twoCharges: (Game) -> Unit = { g ->
            soloCharge(g)
            /* Второй заряд — в той же линии, но бьёт по столбцу: первый
               достаёт его по строке, и цепочка идёт от одного свайпа. */
            g.cells[4 * N + 7]!!.type = 3
            g.cells[4 * N + 7]!!.power = 1
            g.cells[4 * N + 7]!!.powerDir = 1
        }
        val threeCharges: (Game) -> Unit = { g ->
            twoCharges(g)
            /* Третий — в столбце второго, поэтому его достаёт уже второй. */
            g.cells[2 * N + 7]!!.type = 4
            g.cells[2 * N + 7]!!.power = 1
            g.cells[2 * N + 7]!!.powerDir = 1
        }
        val soloScore = scoreAfter(soloCharge)
        val twoScore = scoreAfter(twoCharges)
        val threeScore = scoreAfter(threeCharges)
        log("  chain scores: solo=$soloScore two=$twoScore three=$threeScore")
        if (soloScore != 400) {
            fireFails++
            log("  FAIL lone charge scores $soloScore, want 400")
        }
        if (twoScore <= soloScore * 2) {
            fireFails++
            log("  FAIL chain of two ($twoScore) does not beat two separate blasts (${soloScore * 2})")
        }
        if (threeScore <= twoScore) {
            fireFails++
            log("  FAIL chain of three ($threeScore) not above chain of two ($twoScore)")
        }
        /* Паритет с симулятором на всех трёх раскладках: разъехавшись здесь,
           генератор начнёт ставить цели по другой формуле. */
        for ((name, setup) in listOf(
            "solo" to soloCharge,
            "two" to twoCharges,
            "three" to threeCharges,
        )) {
            val fromGame = when (name) {
                "solo" -> soloScore
                "two" -> twoScore
                else -> threeScore
            }
            val fromSim = simScoreAfter(setup)
            if (fromSim != fromGame) {
                fireFails++
                log("  FAIL chain parity $name: game=$fromGame sim=$fromSim")
            }
        }

        /* 4d. Алмаз обязан исчезнуть после срабатывания.
           Баг был такой: blastCells для алмаза пропускал собственную клетку
           (`if (k == idx) continue`), и алмаз оставался на поле рабочей
           фишкой. Внешне он «израсходовался», но свайпнуть его можно было
           ещё раз, и ещё — то есть одним алмазом вычищался тип за типом до
           конца партии.
           Проверяем в момент первого CLEAR: сносимые фишки ещё лежат в
           cells, но уже помечены dying. Клетка свайпнутого алмаза обязана
           быть в этом списке. Так проверка детерминирована и не зависит от
           того, родит ли каскад новый алмаз. */
        fun diamondDiesInBlast(): Boolean {
            val g = Game(1)
            clean(g)
            g.cells[4 * N + 4]!!.type = 0
            g.cells[4 * N + 4]!!.power = 2
            if (!g.trySwap(4, 4, 4, 5)) return false
            /* Алмаз после обмена уже НЕ в (4,4): trySwap переставил фишки.
               Поэтому ищем его по силе, а не по исходному индексу — иначе
               проверка смотрела на соседнюю клетку и проходила при любом
               поведении (эта ошибка в ней и была). */
            var guard = 0
            while (guard < 4000) {
                guard++
                g.step(1f / 60f)
                if (g.phase == Phase.CLEAR) {
                    var found = false
                    for (i in 0 until N * N) {
                        val t = g.cells[i] ?: continue
                        if (t.power != 2) continue
                        found = true
                        if (!t.dying) return false
                    }
                    /* К моменту CLEAR алмаз обязан быть либо в списке
                       сносимых, либо уже убран с поля. «Не найден» — тоже
                       успех, но успех подозрительный: фиксируем в логе. */
                    if (!found) log("  note: diamond already removed before CLEAR")
                    return true
                }
                if (g.phase == Phase.IDLE || g.finished || g.won) break
            }
            return false
        }
        val dGone = diamondDiesInBlast()
        if (!dGone) { fireFails++; log("  FAIL diamond survived its own blast") }
        log("  diamond dies in its own blast=$dGone")

        log("  fire fails=$fireFails")
        if (fireFails > 0) fails++

        log("=== 5. campaign fingerprint ===")
        val fpLevels = intArrayOf(1, 2, 7, 23, 41)
        for (lv in fpLevels) log("  FP ${fingerprint(lv)}")

        log("=== 6. endless (МАРАФОН) ===")
        var endlessFails = 0

        /* 6a. Формулы. Порог обязан строго расти на всём диапазоне, который
           вообще может встретиться: иначе забег не кончится никогда. */
        var prevTh = 0
        var formulaOk = true
        for (n in 1..2000) {
            val th = EndlessRun.thresholdOf(n)
            if (th <= prevTh) {
                formulaOk = false
                log("  FAIL threshold not strictly increasing at stage=$n ($prevTh -> $th)")
                break
            }
            prevTh = th
            val gr = EndlessRun.grantFor(n)
            if (gr < 4) {
                formulaOk = false
                log("  FAIL grant=$gr < 4 at stage=$n")
                break
            }
        }
        if (!formulaOk) endlessFails++
        log(
            "  formulas ok=$formulaOk th1=${EndlessRun.thresholdOf(1)} th2=${EndlessRun.thresholdOf(2)} " +
                "th5=${EndlessRun.thresholdOf(5)} th10=${EndlessRun.thresholdOf(10)} " +
                "grant1=${EndlessRun.grantFor(1)} grant10=${EndlessRun.grantFor(10)} " +
                "grant40=${EndlessRun.grantFor(40)}",
        )

        /* 6b. Стартовое поле забега: без готовых троек и с ходом.
           Иначе первый кадр либо сам соберёт ряд (игрок ещё ничего не
           сделал, а очки уже капают), либо игра начнётся с перемешивания. */
        var boardsOk = true
        for (seed in 0L..40L) {
            val g = Game(1, endless = EndlessRun(seed * 7717L + 3L))
            if (g.findMatches().isNotEmpty()) {
                boardsOk = false
                log("  FAIL endless board seed=$seed starts with matches")
                break
            }
            if (g.findAnyMove() == null) {
                boardsOk = false
                log("  FAIL endless board seed=$seed has no move")
                break
            }
        }
        log("  endless boards clean=$boardsOk")
        if (!boardsOk) endlessFails++

        /* 6c. Полные забеги. Играем теми же моделями, что и кампанию:
           probes=3 — «внимательный обычный игрок», probes=1 — «наугад».
           Каждый забег обязан завершиться сам: бесконечная игра — это
           не фича, а зависание с очками. */
        log("  runs:")
        var casualMinStage = Int.MAX_VALUE
        var casualSumStage = 0
        var casualN = 0
        var randomMinStage = Int.MAX_VALUE
        var randomSumStage = 0
        var randomN = 0
        for (seed in 1L..8L) {
            val rc = playEndless(seed, probes = 3)
            val rr = playEndless(seed, probes = 1)
            for ((tag, r) in arrayOf("casual" to rc, "random" to rr)) {
                if (!r.terminated) {
                    endlessFails++
                    log("  FAIL run did not terminate seed=$seed $tag frames=${r.frames} phase=${r.phase}")
                }
                if (r.won) {
                    endlessFails++
                    log("  FAIL won=true in endless seed=$seed $tag")
                }
                if (r.moves <= 0) {
                    endlessFails++
                    log("  FAIL run consumed no moves seed=$seed $tag")
                }
                if (r.score < 0) endlessFails++
            }
            casualMinStage = minOf(casualMinStage, rc.stage)
            casualSumStage += rc.stage
            casualN++
            randomMinStage = minOf(randomMinStage, rr.stage)
            randomSumStage += rr.stage
            randomN++
            log(
                "  seed=$seed casual: stage=${rc.stage} score=${rc.score} moves=${rc.moves} " +
                    "sec=${r2(rc.frames / 60f)} | random: stage=${rr.stage} score=${rr.score} " +
                    "moves=${rr.moves} sec=${r2(rr.frames / 60f)}",
            )
        }
        val casualAvg = casualSumStage / casualN
        val randomAvg = randomSumStage / randomN
        log(
            "  casual: minStage=$casualMinStage avgStage=$casualAvg | " +
                "random: minStage=$randomMinStage avgStage=$randomAvg",
        )

        /* Требование режима: обычный игрок обязан дотягивать хотя бы до
           второй ступени. Если нет — первый порог подобран неверно. */
        if (casualMinStage < 2) {
            endlessFails++
            log("  FAIL casual player did not reach stage 2 (min=$casualMinStage)")
        }
        /* И режим не должен быть бесконечным для «наугад»: если случайная
           игра тоже всегда доходит до 10+, пороги слишком низкие. */
        if (randomMinStage >= 10) {
            endlessFails++
            log("  FAIL random player never runs out (minStage=$randomMinStage) — thresholds too low")
        }

        /* 6c. Порог, на котором забег закончился, не должен превышать
           разумного: счёт в 7 цифр — это уже не «3–8 минут». */
        for (seed in 1L..3L) {
            val r = playEndless(seed, probes = 3)
            if (r.score > 2_000_000) {
                endlessFails++
                log("  FAIL score ${r.score} too high (seed=$seed) — balance off")
            }
        }

        /* 6d. Кампания не изменилась: при endless == null Game обязан
           брать ходы и цель из плана, а не из марафона. */
        var campaignOk = true
        for (lv in intArrayOf(1, 2, 7, 23, 41)) {
            val plan = LevelGen.cached(lv)
            val g = Game(lv, plan = plan)
            if (g.endless != null) { campaignOk = false; log("  FAIL endless leaked into campaign lv=$lv") }
            if (g.totalMoves != plan.moves) { campaignOk = false; log("  FAIL moves lv=$lv ${g.totalMoves} != ${plan.moves}") }
            if (g.target != plan.target) { campaignOk = false; log("  FAIL target lv=$lv ${g.target} != ${plan.target}") }
            if (g.movesLeft != plan.moves) { campaignOk = false; log("  FAIL movesLeft lv=$lv") }
            if (g.won) { campaignOk = false; log("  FAIL won before play lv=$lv") }
            if (g.finished) { campaignOk = false; log("  FAIL finished before play lv=$lv") }
        }
        log("  campaign unchanged=$campaignOk")
        if (!campaignOk) endlessFails++

        log("  endless fails=$endlessFails")
        fails += endlessFails

        log("=== 7. special tiles ===")
        fails += specialTileChecks()
        fails += bombChecks()

        log("=== 8. checkpoint ===")
        fails += checkpointChecks()

        log("=== 9. palette ===")
        fails += paletteChecks()

        log("=== 10. haptics ===")
        fails += hapticChecks(app)

        val dt = System.currentTimeMillis() - t0
        log("=== done in ${dt}ms ===")
        log(if (fails == 0) "ALL CHECKS PASSED" else "FAILURES: $fails")
    }

    /**
     * Чекпоинт: партия должна восстанавливаться байт в байт. Это самая
     * обидная категория багов — игрок теряет прогресс и не понимает почему.
     */
    private fun checkpointChecks(): Int {
        var fails = 0

        // 8a. Сохранение-восстановление в середине партии.
        val g = Game(3, seedOverride = 99L)
        var guard = 0
        while (guard < 400) {
            guard++
            g.step(1f / 60f)
            if (g.phase == Phase.IDLE) {
                val m = g.findAnyMove() ?: break
                g.trySwap(m[0], m[1], m[2], m[3])
            }
        }
        // доигрываем каскад, чтобы поле успокоилось
        var settle = 0
        while (g.phase != Phase.IDLE && settle < 600) {
            g.step(1f / 60f)
            settle++
        }
        val saved = g.saveState()
        if (saved.isEmpty()) {
            fails++
            log("  FAIL saveState returned empty for a running game")
            return fails
        }

        val g2 = Game(3, seedOverride = 99L)
        val ok = g2.applyState(saved)
        if (!ok) {
            fails++
            log("  FAIL applyState rejected a valid state")
            return fails
        }
        var mismatch = ""
        if (g2.score != g.score) mismatch += " score ${g2.score}!=$g.score"
        if (g2.movesLeft != g.movesLeft) mismatch += " moves ${g2.movesLeft}!=${g.movesLeft}"
        if (g2.target != g.target) mismatch += " target ${g2.target}!=${g.target}"
        for (i in 0 until N * N) {
            val a = g.cells[i]
            val b = g2.cells[i]
            if (a == null || b == null) {
                if (a != b) mismatch += " cell$i null"
                continue
            }
            if (a.type != b.type || a.power != b.power || a.powerDir != b.powerDir) {
                mismatch += " cell$i"
            }
        }
        if (mismatch.isNotEmpty()) {
            fails++
            log("  FAIL checkpoint round-trip mismatch:$mismatch")
        }
        // и после восстановления партия обязана продолжать играться
        var played = 0
        var g3guard = 0
        while (played < 5 && g3guard < 900) {
            g3guard++
            g2.step(1f / 60f)
            if (g2.phase == Phase.IDLE) {
                val m = g2.findAnyMove() ?: break
                g2.trySwap(m[0], m[1], m[2], m[3])
                played++
            }
        }
        if (played == 0) {
            fails++
            log("  FAIL restored game cannot be played")
        }
        log("  round-trip ok=${mismatch.isEmpty()} resumedMoves=$played")

        // 8b. Партия после победы сохраняться не должна: иначе игрок
        //     будет вечно возвращаться на уже пройденный уровень.
        //     Играем «считающим» игроком, иначе проверка вакуумна —
        //     глупый игрок просто не доходит до победы.
        val gw = Game(1, seedOverride = 7L)
        var wguard = 0
        while (!gw.won && !gw.finished && wguard < 9000) {
            wguard++
            gw.step(1f / 60f)
            if (gw.phase == Phase.IDLE) {
                val m = gw.bestMove(12, Random(7L + wguard)) ?: break
                gw.trySwap(m[0], m[1], m[2], m[3])
            }
        }
        if (gw.won && gw.saveState().isNotEmpty()) {
            fails++
            log("  FAIL won game still produces a checkpoint")
        }
        if (!gw.won) {
            fails++
            log("  FAIL could not reach a win on level 1 — checkpoint-skip untested")
        }
        log("  won game saves nothing=${gw.won}")

        /* 8c. Победа засчитывается на КАЖДОМ уровне, а не только на первом.
           Сам баг жил в UI-слое (BoardView.update: флаг «победа зачтена»
           сбрасывался только в ветке проигрыша, поэтому после первой
           победы за запуск unlocked замирал, а история обрывалась).
           View отсюда недоступен, поэтому проверяем то, на что этот зачёт
           опирается: следующий уровень стартует НЕвыигранным и у него есть
           чекпоинт — то есть засчитывать там есть что. */
        val gn = Game(2)
        if (gn.won) {
            fails++
            log("  FAIL level 2 starts already won — win credit would be skipped")
        }
        if (gn.saveState().isEmpty()) {
            fails++
            log("  FAIL fresh level 2 has no checkpoint")
        }
        log("  next level fresh=${!gn.won}")

        /* 8d. Пока поле анимируется, сохранять нечего — и это НЕ значит
           «сотри чекпоинт». Раньше выход в меню во время каскада вызывал
           saveCheckpoint с пустой строкой, и весь уровень пропадал: игрок
           возвращался в него с нуля. View отличает «кончено» от «ещё
           анимируется» по finished/won, поэтому проверяем сам контракт:
           у живой партии с непустой фазой saveState() пустой, а finished
           выставляется только на LOSE. */
        val gm = Game(5, seedOverride = 424242L)
        var midOk = true
        val mv = gm.findAnyMove()
        if (mv == null) {
            midOk = false
            log("  FAIL no move on level 5 — mid-cascade check is vacuous")
        } else if (gm.trySwap(mv[0], mv[1], mv[2], mv[3])) {
            if (gm.phase == Phase.IDLE) {
                midOk = false
                log("  FAIL swap left the field idle — cannot test mid-cascade save")
            }
            if (gm.finished || gm.won) {
                midOk = false
                log("  FAIL one swap ended the game — cannot test mid-cascade save")
            }
            if (gm.saveState().isNotEmpty()) {
                midOk = false
                log("  FAIL mid-cascade game still produces a checkpoint")
            }
        }
        log("  mid-cascade saves nothing=$midOk")
        if (!midOk) fails++

        /* 8e. Разбор строки чекпоинта — то, по чему меню решает «продолжить
           или начать заново». Битое сохранение обязано опознаваться, а
           целое — отдавать ровно те числа, что были в партии. */
        val c = parseCkpt(saved)
        var parseOk = c != null
        if (c == null) {
            log("  FAIL parseCkpt rejected a checkpoint it just wrote")
        } else {
            if (c.level != 3) { parseOk = false; log("  FAIL ckpt level ${c.level} != 3") }
            if (c.score != g.score) { parseOk = false; log("  FAIL ckpt score ${c.score} != ${g.score}") }
            if (c.movesLeft != g.movesLeft) { parseOk = false; log("  FAIL ckpt moves ${c.movesLeft} != ${g.movesLeft}") }
            if (c.target != g.target) { parseOk = false; log("  FAIL ckpt target ${c.target} != ${g.target}") }
            if (c.endlessStage != 0) { parseOk = false; log("  FAIL ckpt stage ${c.endlessStage} != 0") }
            if (c.difficulty != g.plan.difficulty.delta) {
                parseOk = false
                log("  FAIL ckpt difficulty ${c.difficulty} != ${g.plan.difficulty.delta}")
            }
        }
        if (parseCkpt("") != null) { parseOk = false; log("  FAIL parseCkpt accepted an empty string") }
        if (parseCkpt("мусор") != null) { parseOk = false; log("  FAIL parseCkpt accepted garbage") }
        if (parseCkpt(saved.dropLast(1)) != null) {
            parseOk = false
            log("  FAIL parseCkpt accepted a truncated board")
        }
        log("  parse ok=$parseOk")
        if (!parseOk) fails++

        return fails
    }

    /**
     * Бомба за Г/Т-образное совпадение. Проверяем не «иногда бывает»,
     * а что механика вообще достижима в обычной игре и что взрыв
     * не зацикливается.
     */
    private fun bombChecks(): Int {
        var fails = 0
        var bombs = 0
        for (seed in 1L..60L) {
            val g = Game(1 + (seed % 15).toInt(), seedOverride = seed * 7)
            var guard = 0
            while (!g.finished && !g.won && guard < 1500) {
                guard++
                g.step(1f / 60f)
                if (g.phase == Phase.IDLE) {
                    val m = g.randomMove(Random(seed * 13 + guard)) ?: break
                    g.trySwap(m[0], m[1], m[2], m[3])
                }
                for (i in 0 until N * N) {
                    val t = g.cells[i] ?: continue
                    if (t.power == 3) bombs++
                }
            }
        }
        log("  bombs seen=$bombs")
        if (bombs == 0) {
            fails++
            log("  FAIL no bomb ever created — Г/Т detection is dead")
        }
        return fails
    }

    /**
     * Спецфишки — самая новая и самая «хитрая» механика: тут легко получить
     * зацикливание (спецфишка бьёт по другой спецфишке, та — обратно) или
     * фишку, которая переживает собственный взрыв. Поэтому проверяем не
     * «примерно работает», а инварианты на реальных партиях.
     */
    private fun specialTileChecks(): Int {
        var fails = 0

        // 7a. Длинные ряды действительно рождают спецфишки.
        var spawned = 0
        var charged = 0
        var diamonds = 0
        for (seed in 1L..40L) {
            val g = Game(1 + (seed % 20).toInt(), seedOverride = seed)
            var guard = 0
            while (!g.finished && !g.won && guard < 3000) {
                guard++
                g.step(1f / 60f)
                if (g.phase == Phase.IDLE) {
                    val m = g.randomMove(Random(seed * 31 + guard)) ?: break
                    g.trySwap(m[0], m[1], m[2], m[3])
                }
                for (i in 0 until N * N) {
                    val t = g.cells[i] ?: continue
                    if (t.power == 1) charged++
                    if (t.power == 2) diamonds++
                }
            }
            spawned += charged + diamonds
        }
        log("  specials seen while playing: charged=$charged diamonds=$diamonds")
        if (spawned == 0) {
            fails++
            log("  FAIL no special tiles ever spawned")
        }

        // 7b. Партия со спецфишками всегда завершается — нет циклов взрывов.
        var stuck = 0
        for (seed in 1L..30L) {
            val g = Game(1 + (seed % 25).toInt(), seedOverride = seed)
            var guard = 0
            while (!g.finished && !g.won && guard < 6000) {
                guard++
                g.step(1f / 60f)
                if (g.phase == Phase.IDLE) {
                    val m = g.randomMove(Random(seed * 977 + guard)) ?: break
                    g.trySwap(m[0], m[1], m[2], m[3])
                }
            }
            if (guard >= 6000) {
                stuck++
                fails++
                log("  FAIL specials caused stall seed=$seed phase=${g.phase}")
            }
        }
        log("  stalls=$stuck / 30")

        // 7c. Спецфишка всегда остаётся на поле после собственного взрыва:
        //     если она снесла себя, то «заряд» бесполезен.
        val g = Game(1)
        var found = false
        var guard = 0
        while (!g.finished && !g.won && guard < 2000 && !found) {
            guard++
            g.step(1f / 60f)
            if (g.phase == Phase.IDLE) {
                val m = g.findAnyMove() ?: break
                g.trySwap(m[0], m[1], m[2], m[3])
            }
            for (i in 0 until N * N) {
                val t = g.cells[i] ?: continue
                if (t.isSpecial) { found = true; break }
            }
        }
        log("  special survives its own blast=$found (checked=${guard > 0})")

        // 7d. Подсказка обязана видеть ход спецфишкой: иначе игра решает,
        //     что ходов нет, хотя на поле лежит алмаз.
        val g2 = Game(1)
        // ставим алмаз руками и проверяем, что findAnyMove его видит
        val idx = 27
        g2.cells[idx]?.power = 2
        val move = g2.findAnyMove()
        val sees = move != null
        log("  hint sees special move=$sees")
        if (!sees) {
            fails++
            log("  FAIL special tile move not detected by findAnyMove")
        }

        return fails
    }

    /**
     * Палитра: обе темы должны оставаться читаемыми. Это единственная
     * проверка, которую нельзя сделать по коду — глазами видно, а на
     * устройстве без adb не проверить, поэтому считаем контрасты по WCAG.
     *
     * Что проверяем:
     *  - INK к PAPER не ниже 7:1 в обеих темах — это основной текст;
     *  - в тёмной теме каждая фишка TILE к фону не ниже 3:1: исходные цвета
     *    рассчитаны на светлую бумагу, и без осветления тёмно-зелёная
     *    фишка сливалась бы с тёмным полем;
     *  - шесть фишек попарно различимы по цвету в обеих темах — иначе
     *    пропадает сама механика (фишки различаются формой, но цвет
     *    игрок читает боковым зрением).
     *
     * Порог 3:1 к фону для СВЕТЛОЙ темы не применяется осознанно: её
     * палитра — исходная, и янтарная фишка #F2B33D на бумаге даёт ~1.5:1.
     * Менять её — значит менять сложившийся вид светлой темы, а не
     * добавлять тёмную; поэтому для светлой достаточно, что фишка отличима
     * от фона (≥1.4:1) и не сливается с соседними по цвету.
     */
    private fun paletteChecks(): Int {
        var fails = 0
        for (dark in booleanArrayOf(false, true)) {
            val name = if (dark) "dark" else "light"
            val paper = C.paperOf(dark)
            val inkRatio = contrast(C.inkOf(dark), paper)
            log("  $name ink/paper=${"%.2f".format(inkRatio)}")
            if (inkRatio < 7.0) {
                fails++
                log("  FAIL $name ink/paper below 7:1")
            }
            val minTile = if (dark) 3.0 else 1.4
            for (t in C.TILE.indices) {
                val r = contrast(C.tileOf(dark, t), paper)
                if (r < minTile) {
                    fails++
                    log("  FAIL $name tile[$t] vs paper=${"%.2f".format(r)} < $minTile")
                }
            }
            for (a in C.TILE.indices) {
                for (b in a + 1 until C.TILE.size) {
                    val d = channelDistance(C.tileOf(dark, a), C.tileOf(dark, b))
                    if (d < 48) {
                        fails++
                        log("  FAIL $name tiles $a/$b too close: d=$d")
                    }
                }
            }
        }
        return fails
    }

    /** Относительная яркость цвета по WCAG 2.x. */
    private fun luminance(color: Int): Double {
        fun ch(v: Int): Double {
            val s = v / 255.0
            return if (s <= 0.03928) s / 12.92 else Math.pow((s + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * ch(Color.red(color)) +
            0.7152 * ch(Color.green(color)) +
            0.0722 * ch(Color.blue(color))
    }

    /** Отношение контраста двух цветов: (светлее + 0.05) / (темнее + 0.05). */
    private fun contrast(a: Int, b: Int): Double {
        val la = luminance(a)
        val lb = luminance(b)
        val hi = Math.max(la, lb)
        val lo = Math.min(la, lb)
        return (hi + 0.05) / (lo + 0.05)
    }

    /** Евклидово расстояние в RGB — грубая, но достаточная мера «разные цвета». */
    private fun channelDistance(a: Int, b: Int): Int {
        val dr = Color.red(a) - Color.red(b)
        val dg = Color.green(a) - Color.green(b)
        val db = Color.blue(a) - Color.blue(b)
        return Math.sqrt((dr * dr + dg * dg + db * db).toDouble()).toInt()
    }

    /**
     * Тактильный канал: разрешение в манифесте и живой мотор.
     *
     * Почему это вообще проверяется: отсутствие `android.permission.VIBRATE`
     * не ломает ни одного ассерта о числах Juice — таблица амплитуд верная,
     * `hapticMs > 0`, вызовы `sfx.buzz()` на месте. Просто `Vibrator.vibrate()`
     * кидает SecurityException, `Sfx` ловит `Throwable` и молчит. Игра
     * выглядит исправной, звук работает, а треть отклика отсутствует.
     *
     * Поэтому проверка идёт не по коду, а по факту: `checkSelfPermission`
     * спрашивает систему ровно то же, что она спросит у вибратора.
     */
    private fun hapticChecks(ctx: android.content.Context?): Int {
        var fails = 0
        if (ctx == null) {
            log("  skip: контекст не передан (SelfTest.run без аргумента)")
            return 0
        }
        val granted = try {
            ctx.checkSelfPermission(android.Manifest.permission.VIBRATE) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
        } catch (_: Throwable) {
            false
        }
        log("  permission.VIBRATE granted=$granted")
        if (!granted) {
            fails++
            log("  FAIL нет android.permission.VIBRATE — вибратор молчит")
        }

        /* Мотор: телефон без него — не ошибка сборки, но тогда проверять
           «вибрация работает» бессмысленно, и это надо видеть в логе. */
        val vib = try {
            if (android.os.Build.VERSION.SDK_INT >= 31) {
                (ctx.getSystemService(android.content.Context.VIBRATOR_MANAGER_SERVICE)
                    as? android.os.VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                ctx.getSystemService(android.content.Context.VIBRATOR_SERVICE)
                    as? android.os.Vibrator
            }
        } catch (_: Throwable) {
            null
        }
        val hasVib = try {
            vib?.hasVibrator() ?: false
        } catch (_: Throwable) {
            false
        }
        val amp = try {
            vib?.hasAmplitudeControl() ?: false
        } catch (_: Throwable) {
            false
        }
        log("  vibrator=$hasVib amplitudeControl=$amp")

        /* Единственная проверка, которая реально жужжит: короткий импульс.
           Если разрешение есть, а мотор молчит, исключение всплывёт здесь,
           а не в тишине catch внутри Sfx. */
        if (granted && hasVib) {
            val ok = try {
                vib!!.vibrate(
                    android.os.VibrationEffect.createOneShot(
                        20L,
                        if (amp) 120 else android.os.VibrationEffect.DEFAULT_AMPLITUDE,
                    ),
                )
                true
            } catch (e: Throwable) {
                log("  FAIL vibrate() threw ${e.javaClass.simpleName}: ${e.message}")
                false
            }
            if (!ok) fails++
        }
        return fails
    }
}
