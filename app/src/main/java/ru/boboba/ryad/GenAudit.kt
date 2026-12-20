package ru.boboba.ryad

import android.util.Log
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

/**
 * Аудит генератора уровней. Запуск на устройстве:
 *
 *   adb shell am start -n ru.boboba.ryad/.MainActivity --ez genaudit true
 *
 * Хук в MainActivity (одна строка, рядом с SelfTest):
 *
 *   if (intent?.getBooleanExtra("genaudit", false) == true) GenAudit.run()
 *
 * Зачем отдельно от SelfTest: SelfTest проверяет ЛОГИКУ партии (каскады,
 * спецфишки, марафон), а здесь проверяется именно ГЕНЕРАТОР — то, что он
 * выдаёт играбельные поля, честные цели, растущую сложность и укладывается
 * в бюджет времени на телефоне. Это разные вопросы, и валить их в один
 * прогон неудобно: аудит долгий, а SelfTest должен оставаться быстрым.
 */
object GenAudit {

    /* Диапазон уровней. 200 — это не «максимальный уровень», а разумный
       горизонт: дальше кривая сложности уже вышла на плато, и проверять
       нечего. Три сложности — потому что инверсия порядка «легче < так же <
       сложнее» ловится только их совместным прогоном. */
    private const val LEVELS = 200
    /* Почему не 20. Проверка «какая доля партий дотягивает до цели» — это
       оценка доли по выборке, и на 20 партиях её шум ±10 процентных пунктов:
       уровень с честными 78% проходит порог в 70% только по везению выборки,
       а с честными 82% — иногда падает. Пока счёт был «узким», это не мешало,
       но множитель за цепочку (Game.chainMultiplier) раздвинул разброс счёта
       за партию, и 20 партий стало мало, чтобы отличить «уровень нечестный»
       от «выборка не та». 40 партий сужают шум до ±7 п.п. Стоит это примерно
       вдвое дольше, но аудит всё равно считается секунды. */
    private const val REACH_RUNS = 40
    private const val REACH_MIN_PCT = 70

    fun run() {
        Thread {
            try {
                runInner()
            } catch (e: Throwable) {
                Log.e(TAG, "crash: ${e.message}", e)
            }
        }.start()
    }

    private fun log(s: String) = Log.i(TAG, s)

    private const val TAG = "RYADGEN"

    private fun pct(a: Int, b: Int): Int = if (b <= 0) 0 else a * 100 / b

    private fun runInner() {
        var fails = 0
        val t0 = System.currentTimeMillis()
        log("=== RYADGEN audit: levels 1..$LEVELS, 3 difficulties ===")

        /* Планы считаем один раз на все проверки: генерация — самая дорогая
           часть аудита, и повторять её для каждой проверки незачем. */
        val plans = Array(LEVELS + 1) { arrayOfNulls<LevelPlan>(3) }
        for (lv in 1..LEVELS) {
            for (d in Difficulty.entries) plans[lv][d.ordinal] = LevelGen.plan(lv, d)
        }

        fails += checkValidity(plans)
        fails += checkReachability(plans)
        fails += checkDifficultyOrder(plans)
        fails += checkMonotonicity(plans)
        fails += checkPlateau(plans)
        fails += checkCost()
        fails += checkDeterminism()
        fails += checkSimGameParity()

        val dt = System.currentTimeMillis() - t0
        log("=== done in ${dt}ms ===")
        log(if (fails == 0) "ALL GEN CHECKS PASSED" else "GEN FAILURES: $fails")
    }

    /**
     * 1. Валидность поля. Проверяем ровно то, что увидит игрок на первом
     * кадре: нет готовых троек (иначе очки капают до первого хода),
     * есть хотя бы один ход (иначе игра начнётся с перемешивания) и все
     * 64 клетки в диапазоне типов (иначе отрисовка упадёт).
     */
    private fun checkValidity(plans: Array<Array<LevelPlan?>>): Int {
        var fails = 0
        var badClean = 0
        var badMove = 0
        var badRange = 0
        for (lv in 1..LEVELS) {
            for (d in Difficulty.entries) {
                val p = plans[lv][d.ordinal] ?: continue
                val sb = SimBoard(1)
                sb.copyFrom(p.board)
                var rangeOk = p.board.size == N * N
                if (rangeOk) {
                    for (v in p.board) if (v < 0 || v >= TYPES) { rangeOk = false; break }
                }
                if (!rangeOk) { badRange++; fails++; log("  FAIL range lv=$lv $d") }
                if (sb.hasMatch()) { badClean++; fails++; if (badClean <= 5) log("  FAIL preexisting match lv=$lv $d") }
                if (!sb.hasMove()) { badMove++; fails++; if (badMove <= 5) log("  FAIL no legal move lv=$lv $d") }
            }
        }
        log("1. validity: preexistingMatches=$badClean noMove=$badMove outOfRange=$badRange over ${LEVELS * 3} boards")
        return fails
    }

    /**
     * 2. Достижимость цели. Играем партию моделью «обычный игрок» (probes=3)
     * REACH_RUNS раз на той же доске и с теми же правилами, по которым цель
     * считалась, и смотрим, какая доля партий дотягивает до цели.
     *
     * Порог 70%: цель должна быть достижима в большинстве партий, иначе это
     * не цель, а лотерея. Печатаем худшие уровни, а не только счётчик —
     * иначе непонятно, что чинить.
     */
    private fun checkReachability(plans: Array<Array<LevelPlan?>>): Int {
        var fails = 0
        val worst = ArrayList<String>(8)
        var sumPct = 0
        var n = 0
        var below = 0
        for (lv in 1..LEVELS) {
            val p = plans[lv][Difficulty.SAME.ordinal] ?: continue
            var win = 0
            for (k in 0 until REACH_RUNS) {
                if (LevelGen.simulate(p, probes = 3, seed = k * 7919L + 1L) >= p.target) win++
            }
            val rate = pct(win, REACH_RUNS)
            sumPct += rate
            n++
            if (rate < REACH_MIN_PCT) {
                below++
                fails++
                if (worst.size < 8) worst.add("lv=$lv ${rate}% (target=${p.target} exp=${p.expected})")
            }
        }
        log("2. reachability (casual, $REACH_RUNS runs): avg=${if (n > 0) sumPct / n else 0}% levelsBelow${REACH_MIN_PCT}%= $below")
        for (w in worst) log("   worst: $w")
        return fails
    }

    /**
     * 3. Порядок сложностей. Для одного уровня должно быть
     * target(ЛЕГЧЕ) < target(ТАК ЖЕ) < target(СЛОЖНЕЕ), а ходов — наоборот.
     * Это единственная ручка сложности, которую игрок видит и трогает сам,
     * поэтому её порядок обязан быть строгим на всём диапазоне.
     */
    private fun checkDifficultyOrder(plans: Array<Array<LevelPlan?>>): Int {
        var fails = 0
        var badTarget = 0
        var badMoves = 0
        for (lv in 1..LEVELS) {
            val e = plans[lv][Difficulty.EASIER.ordinal] ?: continue
            val s = plans[lv][Difficulty.SAME.ordinal] ?: continue
            val h = plans[lv][Difficulty.HARDER.ordinal] ?: continue
            if (!(e.target < s.target && s.target < h.target)) {
                badTarget++
                fails++
                if (badTarget <= 6) log("  FAIL target order lv=$lv easier=${e.target} same=${s.target} harder=${h.target}")
            }
            if (!(e.moves > s.moves && s.moves > h.moves)) {
                badMoves++
                fails++
                if (badMoves <= 6) log("  FAIL moves order lv=$lv easier=${e.moves} same=${s.moves} harder=${h.moves}")
            }
        }
        log("3. difficulty order: targetInversions=$badTarget movesInversions=$badMoves over $LEVELS levels")
        return fails
    }

    /**
     * 4. Монотонность по уровням.
     *
     * Здесь важно не перепутать три разные вещи:
     *
     *  а) КРИВАЯ СЛОЖНОСТИ shareFor(lv) — требование к игроку в чистом виде.
     *     Она обязана расти строго. Это структурная проверка: если кто-то
     *     поправит формулу и она перестанет расти, здесь это видно сразу.
     *
     *  б) ФАКТИЧЕСКАЯ доля target/expected. Она отличается от (а) на шум
     *     доски и на округление цели до 50 очков. Округление само по себе
     *     даёт ±25 очков, то есть на цели в 3000 это ±0.8% — поэтому
     *     требовать от (б) строгой монотонности бессмысленно: там всегда
     *     будет дрожание в пределах процента. Проверяем, что (б) СЛЕДУЕТ
     *     за (а) с разумным допуском, а не что оно монотонно.
     *
     *  в) АБСОЛЮТНАЯ ЦЕЛЬ в очках. Она зависит ещё и от того, сколько
     *     набирается на конкретной доске, а доски различаются на ±13%
     *     (замер: p90/p10 = 1.13 при 121 прогоне). Это свойство процедурной
     *     генерации, а не ошибка: на «бедной» доске и цель ниже — иначе
     *     уровень был бы нечестным. Помечаем только выбросы.
     */
    private fun checkMonotonicity(plans: Array<Array<LevelPlan?>>): Int {
        var fails = 0

        /* (а) Структурная проверка: кривая сложности растёт строго. */
        var curveDrops = 0
        var prevCurve = 0f
        for (lv in 1..LEVELS) {
            val c = LevelGen.shareFor(lv)
            if (prevCurve > 0f && c <= prevCurve) {
                curveDrops++
                fails++
                if (curveDrops <= 5) {
                    log("  FAIL difficulty curve not growing lv=$lv share=${"%.4f".format(java.util.Locale.US, c)} prev=${"%.4f".format(java.util.Locale.US, prevCurve)}")
                }
            }
            prevCurve = c
        }
        val c1 = LevelGen.shareFor(1)
        val c30 = LevelGen.shareFor(30)
        val c200 = LevelGen.shareFor(200)

        /* (б) Фактическая доля должна следовать за кривой. */
        var trackFails = 0
        var worstTrack = 0f
        var worstTrackLv = 0
        var trackN = 0
        var trackSum = 0f
        for (lv in 1..LEVELS) {
            val p = plans[lv][Difficulty.SAME.ordinal] ?: continue
            val want = LevelGen.shareFor(lv)
            val got = p.target.toFloat() / p.expected.coerceAtLeast(1)
            // допуск: шум доски (±13%) + округление цели до 50 очков
            val rel = abs(got - want) / want
            trackSum += rel
            trackN++
            if (rel > worstTrack) { worstTrack = rel; worstTrackLv = lv }
            if (rel > 0.20f) {
                trackFails++
                fails++
                if (trackFails <= 5) {
                    log("  FAIL target off curve lv=$lv want=${"%.3f".format(java.util.Locale.US, want)} got=${"%.3f".format(java.util.Locale.US, got)}")
                }
            }
        }

        /* (в) Абсолютная цель: печатаем и ищем только выбросы. */
        val t = IntArray(LEVELS + 1)
        for (lv in 1..LEVELS) t[lv] = plans[lv][Difficulty.SAME.ordinal]?.target ?: 0
        val w = IntArray(9)
        var worstDev = 0.0
        var worstLv = 0
        var over = 0
        for (lv in 1..LEVELS) {
            val lo = max(1, lv - 4)
            val hi = min(LEVELS, lv + 4)
            var c = 0
            for (i in lo..hi) { w[c++] = t[i] }
            // вставками: окно маленькое, и так не аллоцируем в цикле
            for (i in 1 until c) {
                val v = w[i]
                var j = i - 1
                while (j >= 0 && w[j] > v) { w[j + 1] = w[j]; j-- }
                w[j + 1] = v
            }
            val med = w[c / 2]
            if (med <= 0) continue
            val dev = (med - t[lv]).toDouble() / med
            if (dev > 0.25) {
                over++
                fails++
                log("  FAIL absolute target outlier lv=$lv target=${t[lv]} localMedian=$med dev=${(dev * 100).toInt()}%")
            }
            if (dev > worstDev) { worstDev = dev; worstLv = lv }
        }

        /* (г) Долгосрочный тренд: последняя полоса выше первой. */
        var firstSum = 0L
        var lastSum = 0L
        for (lv in 1..30) firstSum += t[lv]
        for (lv in (LEVELS - 29)..LEVELS) lastSum += t[lv]
        val trendUp = lastSum > firstSum
        if (!trendUp) {
            fails++
            log("  FAIL no long-term growth: first30avg=${firstSum / 30} last30avg=${lastSum / 30}")
        }

        log(
            "4. monotonicity: t1=${t[1]} t10=${t[10]} t30=${t[30]} t60=${t[60]} t100=${t[100]} " +
                "t150=${t[150]} t200=${t[200]}",
        )
        log(
            "   curve: shareFor 1=${"%.3f".format(java.util.Locale.US, c1)} -> " +
                "30=${"%.3f".format(java.util.Locale.US, c30)} -> 200=${"%.3f".format(java.util.Locale.US, c200)} " +
                "(drops=$curveDrops) | tracking: meanErr=${(trackSum / trackN.coerceAtLeast(1) * 100).toInt()}% " +
                "worst=${(worstTrack * 100).toInt()}% at lv=$worstTrackLv, over20%=$trackFails",
        )
        log(
            "   absolute target: worst local dip=${(worstDev * 100).toInt()}% at lv=$worstLv, outliersOver25%=$over | " +
                "trend first30avg=${firstSum / 30} -> last30avg=${lastSum / 30}",
        )
        return fails
    }

    /**
     * 5. Плато. Раньше после 30-го уровня доля цели замирала на 0.80 и
     * сложность переставала расти: то же число от того же счёта при том же
     * числе ходов. Здесь измеряем, растёт ли реальное требование к игроку —
     * то есть доля target/expected — по полосам уровней. Если последние
     * полосы не отличаются, это плато, и его надо чинить, а не описывать.
     */
    private fun checkPlateau(plans: Array<Array<LevelPlan?>>): Int {
        val bands = arrayOf(1..30, 31..60, 61..100, 101..150, 151..200)
        log("5. plateau (band | avg moves | avg target | avg expected | target/expected | avg casual winrate)")
        var prevShare = -1f
        var flat = 0
        for (band in bands) {
            var sumMoves = 0
            var sumTarget = 0
            var sumExp = 0
            var sumWin = 0
            var n = 0
            for (lv in band) {
                val p = plans[lv][Difficulty.SAME.ordinal] ?: continue
                sumMoves += p.moves
                sumTarget += p.target
                sumExp += p.expected
                var win = 0
                for (k in 0 until 6) {
                    if (LevelGen.simulate(p, probes = 3, seed = k * 7919L + 1L) >= p.target) win++
                }
                sumWin += pct(win, 6)
                n++
            }
            if (n == 0) continue
            val share = sumTarget.toFloat() / sumExp.coerceAtLeast(1)
            val grows = share > prevShare + 0.002f
            if (prevShare >= 0f && !grows) flat++
            prevShare = share
            log(
                "   ${band.first}-${band.last} | ${sumMoves / n} | ${sumTarget / n} | ${sumExp / n} | " +
                    "sh=" + "%.3f".format(java.util.Locale.US, share) +
                    " | casualWin=" + (sumWin / n) + "%",
            )
        }
        log("   flatBands=$flat (must be 0: every next band must be more demanding)")
        return flat
    }

    /**
     * 6. Стоимость. Генерация идёт в фоновом потоке на телефоне, и если она
     * не укладывается в кадр-другой, переход между уровнями ощущается как
     * зависание. Бюджет — 150 мс на уровень; печатаем min/avg/max, потому что
     * среднее скрывает выбросы, а именно выбросы и видит игрок.
     *
     * Меряем на уровнях, которых аудит ещё НЕ касался (1000+), иначе замер
     * бессмысленный: планы 1..200 уже посчитаны, все кэши горячие, и любая
     * генерация вернулась бы за 0 мс. Игрок же платит за ХОЛОДНЫЙ расчёт.
     */
    private fun checkCost(): Int {
        // прогреваем JIT на заведомо чужих уровнях, чтобы не мерить разогрев
        for (lv in 2001..2020) LevelGen.plan(lv, Difficulty.SAME)
        var minMs = Int.MAX_VALUE
        var maxMs = 0
        var sum = 0L
        var overBudget = 0
        val n = 60
        for (i in 0 until n) {
            val lv = 1000 + i * 3
            val t0 = System.nanoTime()
            LevelGen.plan(lv, Difficulty.SAME)
            val ms = ((System.nanoTime() - t0) / 1_000_000L).toInt()
            if (ms < minMs) minMs = ms
            if (ms > maxMs) maxMs = ms
            sum += ms
            if (ms > 150) { overBudget++; log("  FAIL slow lv=$lv ${ms}ms > 150ms") }
        }
        log("6. cost (cold, levels 1000+): min=${minMs}ms avg=${sum / n}ms max=${maxMs}ms overBudget=$overBudget/$n (budget 150ms)")
        return overBudget
    }

    /**
     * 7. Детерминизм. Один и тот же уровень и та же сложность обязаны всегда
     * давать один и тот же план: иначе у двух игроков на 40-м уровне разные
     * цели, а сохранение партии перестаёт совпадать с пересчётом.
     *
     * Сравниваем и доску, и все числа. Кэш при этом обходим — зовём plan(),
     * а не cached(), иначе проверяли бы кэш, а не генератор.
     */
    private fun checkDeterminism(): Int {
        var fails = 0
        var checked = 0
        for (lv in intArrayOf(1, 2, 7, 23, 41, 77, 120, 200)) {
            for (d in Difficulty.entries) {
                val a = LevelGen.plan(lv, d)
                val b = LevelGen.plan(lv, d)
                checked++
                var same = a.target == b.target && a.moves == b.moves &&
                    a.expected == b.expected && a.greedy == b.greedy && a.random == b.random &&
                    a.board.size == b.board.size
                if (same) {
                    for (i in a.board.indices) if (a.board[i] != b.board[i]) { same = false; break }
                }
                if (!same) {
                    fails++
                    log("  FAIL nondeterministic lv=$lv $d target=${a.target}/${b.target} moves=${a.moves}/${b.moves}")
                }
            }
        }
        log("7. determinism: $checked plans re-generated, mismatches=$fails")
        return fails
    }

    /**
     * Дополнительно: симулятор обязан считать по тем же правилам, что игра.
     * Это и есть гарантия, что цель соответствует реальности. Проверяем
     * очки первого каскада на всех уровнях диапазона — если правила
     * разъедутся (например, спецфишка сработает не так), здесь это видно
     * сразу, а не через «игроки жалуются, что цель нечестная».
     */
    private fun checkSimGameParity(): Int {
        var fails = 0
        var mismatch = 0
        var checked = 0
        val buf = IntArray(N * N * 2)
        for (lv in 1..LEVELS) {
            val p = LevelGen.cached(lv, Difficulty.SAME)
            val sim = SimBoard(1)
            sim.copyFrom(p.board)
            sim.sprinkleLikeGame(lv)
            val n = sim.moves(buf)
            if (n == 0) continue

            val g = Game(lv, plan = p)
            val m = g.findAnyMove() ?: continue
            // ходы должны совпадать по порядку: обе стороны обходят поле одинаково
            if (buf[0] != m[0] * N + m[1] || buf[1] != m[2] * N + m[3]) {
                mismatch++
                if (mismatch <= 3) log("  FAIL move order lv=$lv sim=${buf[0]},${buf[1]} game=${m[0] * N + m[1]},${m[2] * N + m[3]}")
            }
            val simScore = sim.playFirstCascade(m[0] * N + m[1], m[2] * N + m[3])
            g.trySwap(m[0], m[1], m[2], m[3])
            var guard = 0
            while (guard < 3000) {
                guard++
                g.step(1f / 60f)
                if (g.phase == Phase.CLEAR) break
                if (g.phase == Phase.IDLE || g.finished || g.won) break
            }
            checked++
            if (simScore != g.score) {
                mismatch++
                if (mismatch <= 5) log("  FAIL first-cascade lv=$lv sim=$simScore game=${g.score}")
            }
        }
        if (mismatch > 0) fails++
        log("8. sim/game parity (first cascade): mismatches=$mismatch / $checked")
        return fails
    }
}
