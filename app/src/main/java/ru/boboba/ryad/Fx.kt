package ru.boboba.ryad

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

class Particle {
    var x = 0f
    var y = 0f
    var vx = 0f
    var vy = 0f
    var life = 0f
    var max = 1f
    var size = 0.09f
    var color = 0
    var rot = 0f
    var rotV = 0f
    var shape = 0
    var grav = 9f
    var drag = 1.4f
    var alive = false
}

class Ring {
    var x = 0f
    var y = 0f
    var life = 0f
    var max = 1f
    var to = 2f
    var width = 0.05f
    var color = 0
    var alive = false
}

class Popup {
    var x = 0f
    var y = 0f
    var life = 0f
    var max = 1f
    var text = ""
    var size = 0.3f
    var color = 0
    var kind = 0 // 0 — очки, 1 — штамп «×N», 2 — большой штамп
    /** Бумажная обводка под текстом. Нужна там, где текст ложится на фишки. */
    var halo = false
    var alive = false
}

/**
 * Весь слой «сока»: частицы, кольца, всплывающие цифры, зум.
 * Координаты — в единицах клеток, размеры — в долях клетки.
 * Так эффекты не зависят от разрешения экрана.
 *
 * Тряски экрана здесь нет и не должно быть: в сетчатой головоломке она
 * мешает читать поле (и это прямо запрещено дизайн-философией игры).
 *
 * reduceMotion соблюдается ЗДЕСЬ, а не только в Juice: раньше флаг знал
 * только Juice, поэтому жёстко зашитые в Game вызовы fx.zoom(0.006f) при
 * «нет ходов» и fx.ring(...) при перемешивании продолжали дёргать картинку
 * при включённом «ДВИЖЕНИЕ · МЕНЬШЕ». Теперь любой путь через Fx уважает
 * настройку, включая будущие вызовы.
 */
class Fx(val text: (Int) -> String, val moves: (Int) -> String) {
    private val rnd = Random(1234567)

    val particles = Array(520) { Particle() }
    val rings = Array(24) { Ring() }
    val popups = Array(40) { Popup() }

    var zoomPunch = 0f
        private set
    var flash = 0f
        private set

    private var t = 0f

    fun zoom(a: Float) {
        if (Juice.reduceMotion || a <= 0f) return
        zoomPunch = max(zoomPunch, min(a, Juice.ZOOM_CAP))
    }

    fun flash(a: Float) {
        if (Juice.reduceMotion || a <= 0f) return
        flash = max(flash, min(a, Juice.FLASH_CAP))
    }

    private fun freeParticle(): Particle? {
        for (p in particles) if (!p.alive) return p
        return null
    }

    private fun freeCount(): Int {
        var n = 0
        for (p in particles) if (!p.alive) n++
        return n
    }

    /**
     * Взрыв из каждой убранной фишки. `perTile` задаёт плотность из Juice.
     *
     * Пул — 520 частиц на всё. Раньше плотность не проверялась, и когда
     * сносило пол-поля (или в кадре уже висело конфетти), `freeParticle()`
     * возвращал null, а `burst` выходил по `return` — то есть хвост взрыва
     * молча пропадал, причём тем сильнее, чем больше фишек сгорело. Теперь
     * плотность делится на число фишек заранее: искр меньше, но они есть
     * у каждой фишки.
     */
    fun burst(tiles: List<Triple<Float, Float, Int>>, cascade: Int, perTile: Int = 6) {
        if (tiles.isEmpty()) return
        val free = freeCount()
        if (free <= 0) return
        /* Потолок поднят с 14 до 40: при 14 плотность 24 (ур.4) и 32 (ур.5)
           обрезалась до одного и того же числа, и вся верхняя половина
           лестницы частиц была плоской — матч-5 выглядел ровно как матч-4,
           каскад 5 — как каскад 3. Пул защищён делением ниже. */
        val want = perTile.coerceIn(1, 42)
        val n = min(want, max(1, free / tiles.size))
        val speed = if (Juice.reduceMotion) 0.62f else 1f
        val life = if (Juice.reduceMotion) 0.75f else 1f
        val heat = 1f + 0.06f * (cascade - 1).coerceIn(0, 4)
        for ((tx, ty, type) in tiles) {
            val color = C.TILE[type]
            for (i in 0 until n) {
                val p = freeParticle() ?: return
                val a = (rnd.nextFloat() * 2.0 * PI).toFloat()
                val sp = (1.6f + rnd.nextFloat() * 3.4f) * speed * heat
                p.x = tx + 0.5f + (rnd.nextFloat() - 0.5f) * 0.35f
                p.y = ty + 0.5f + (rnd.nextFloat() - 0.5f) * 0.35f
                p.vx = cos(a) * sp
                p.vy = sin(a) * sp - 1.2f * speed
                p.max = (0.48f + rnd.nextFloat() * 0.42f) * life
                p.life = p.max
                p.size = 0.085f + rnd.nextFloat() * 0.11f
                p.color = color
                p.rot = rnd.nextFloat() * 6.28f
                p.rotV = (rnd.nextFloat() - 0.5f) * 16f * speed
                p.shape = rnd.nextInt(3)
                p.grav = 11f
                p.alive = true
            }
        }
    }

    fun ring(x: Float, y: Float, to: Float) {
        if (Juice.reduceMotion) return
        for (r in rings) {
            if (r.alive) continue
            r.x = x + 0.5f
            r.y = y + 0.5f
            r.max = 0.34f
            r.life = r.max
            r.to = to
            r.width = 0.055f
            r.color = C.INK
            r.alive = true
            return
        }
    }

    /**
     * Горсть искр в одной точке — для события «родилась спецфишка».
     * Отдельно от [burst]: там частицы летят от каждой сгоревшей фишки,
     * а здесь нужен один акцент ровно на той клетке, где появился заряд,
     * алмаз или бомба.
     */
    fun sparks(x: Float, y: Float, color: Int, n: Int) {
        val count = if (Juice.reduceMotion) max(1, n / 2) else n
        for (i in 0 until count) {
            val p = freeParticle() ?: return
            val a = (rnd.nextFloat() * 2.0 * PI).toFloat()
            val sp = 0.8f + rnd.nextFloat() * 1.6f
            p.x = x + 0.5f
            p.y = y + 0.5f
            p.vx = cos(a) * sp
            p.vy = sin(a) * sp
            p.max = 0.30f + rnd.nextFloat() * 0.22f
            p.life = p.max
            p.size = 0.06f + rnd.nextFloat() * 0.07f
            p.color = color
            p.rot = rnd.nextFloat() * 6.28f
            p.rotV = (rnd.nextFloat() - 0.5f) * 10f
            p.shape = rnd.nextInt(3)
            p.grav = 2f
            p.drag = 2.6f
            p.alive = true
        }
    }

    /**
     * Акцент на клетке, где родилась спецфишка: кольцо по клетке + искры.
     * `kind` — 1 заряд / 2 алмаз / 3 бомба: чем реже награда, тем больше
     * колец и искр. Вызывать из Game.beginClear в цикле по `promote`.
     */
    fun promoteAt(x: Float, y: Float, color: Int, kind: Int) {
        val k = kind.coerceIn(1, 3)
        if (!Juice.reduceMotion) ring(x, y, 0.9f + 0.3f * k)
        sparks(x, y, color, 6 + 5 * k)
    }

    /**
     * Свободное место для текста: текстовые попапы не должны наезжать друг
     * на друга.
     *
     * Зачем: на скриншоте с поля было видно, как штамп «АЛМАЗ!» и попап
     * «+320» легли ровно один на другой и оба стали нечитаемыми — при том
     * что каждый по отдельности сделан правильно. Причина: Game ставит
     * штамп активации в (3.5, 2.4), а попап очков — в центр снесённых
     * клеток, и в типичном сборе это те же (3.5, 3.5): разница меньше
     * высоты буквы.
     *
     * Решение: перед постановкой ищем ближайшую по вертикали точку, где нет
     * живого попапа, и сдвигаем туда. Радиус считаем по размеру шрифта:
     * `size` — доля клетки, буква занимает примерно её высоту.
     *
     * @param anchorOff какое смещение добавляется к логической y при
     *   сохранении: у попапа 0.2, у штампа 0.5. Без этой поправки
     *   сравнение якорей двух разных видов текста врёт на 0.3 клетки.
     */
    private fun freeSpot(x: Float, y: Float, size: Float, anchorOff: Float): Pair<Float, Float> {
        val need = max(0.55f, size * 1.15f)   // минимальный вертикальный зазор
        var bestY = y
        var bestCost = Float.MAX_VALUE
        // кандидаты: как есть, выше, ниже, ещё выше, ещё ниже
        for (k in 0 until 5) {
            val cand = y + when (k) {
                0 -> 0f
                1 -> -need
                2 -> need
                3 -> -need * 2f
                else -> need * 2f
            }
            if (cand < -0.5f || cand > 8.5f) continue
            var cost = 0f
            for (p in popups) {
                if (!p.alive) continue
                // логический якорь живого попапа, независимо от его вида
                val anchor = p.y - if (p.kind == 1) 0.5f else 0.2f
                val dy = abs(anchor - cand)
                if (dy < need) cost += (need - dy) * 10f + p.size
            }
            // лёгкий штраф за смещение от заказанной точки: ближе — лучше
            cost += abs(cand - y) * 0.5f
            if (cost < bestCost) { bestCost = cost; bestY = cand }
        }
        // x не двигаем: горизонтальное смещение читается как «уехало», а
        // вертикальное — как обычная лесенка подписей
        return x to (bestY + anchorOff)
    }

    private fun takePopup(x: Float, y: Float, text: String, size: Float, color: Int, halo: Boolean): Boolean {
        val (fx2, fy2) = freeSpot(x, y, size, 0.2f)
        for (p in popups) {
            if (p.alive) continue
            p.x = fx2 + 0.5f
            p.y = fy2
            p.max = 0.75f
            p.life = p.max
            p.text = text
            p.size = size
            p.color = color
            p.kind = 0
            p.halo = halo
            p.alive = true
            return true
        }
        return false
    }

    fun popup(x: Float, y: Float, text: String, size: Float, color: Int) {
        takePopup(x, y, text, size, color, halo = false)
    }

    /**
     * Попап с бумажной обводкой — для текста, который ложится поверх фишек
     * (например «+6 ХОДОВ» при переходе ступени марафона). Обычные цифры
     * очков летят над только что расчищенными клетками, там обводка не нужна
     * и только шумит, поэтому по умолчанию её нет.
     */
    fun popupHalo(x: Float, y: Float, text: String, size: Float, color: Int) {
        takePopup(x, y, text, size, color, halo = true)
    }

    fun stamp(x: Float, y: Float, text: String, size: Float) {
        val (sx2, sy2) = freeSpot(x, y, size, 0.5f)
        for (p in popups) {
            if (p.alive) continue
            p.x = sx2 + 0.5f
            p.y = sy2
            p.max = 0.62f
            p.life = p.max
            p.text = text
            p.size = size
            p.color = C.INK
            p.kind = 1
            p.halo = false
            p.alive = true
            return
        }
    }

    /**
     * Прощальная волна на победе (L9).
     *
     * Было: салют — частицы рождались НАД экраном (y от -1.5 до -5.5) и
     * падали вниз. Победа читалась как «праздник случился где-то сверху»,
     * а не как реакция самого поля.
     *
     * Стало: «поле выдохнуло» — волна идёт от центра поля (4, 4) к краям.
     * Частицы рождаются в пятачке 0.3–1.3 клетки от центра и летят строго
     * радиально, поэтому сначала видно маленькое плотное кольцо, которое
     * раздувается до границ и гаснет.
     *
     * Почему это волна, а не равномерный взрыв:
     *  1. Угол раздаётся РАВНОМЕРНО по кругу (i / n), а не случайно: при
     *     40–48 частицах случайные углы дают кляксы, а равномерные — кольцо,
     *     которое читается одним взглядом.
     *  2. Время жизни растёт с дальностью: ближние гаснут первыми, дальние
     *     ещё летят — поэтому яркость перетекает от центра к краю, как
     *     выдох. Это и есть «задержка по расстоянию»: у края волна видна
     *     позже, потому что она туда дольше идёт.
     *  3. Скорость выводится из дальности, а не берётся случайной: в step()
     *     drag — это скорость затухания (1/с), то есть путь до остановки
     *     ≈ v / drag. Считая v из дальности, получаем, что торможение у всех
     *     примерно одно (drag различается на ±15%) и гребень волны остаётся
     *     гребнем, а не расползается в случайное облако.
     *
     * Настоящей задержки рождения у Particle нет — нет поля «родиться через
     * t», и добавлять его ради одного эффекта значит тащить лишнее поле в
     * горячий цикл step(). Задержку по расстоянию даёт геометрия.
     *
     * Пул — 520 частиц на всё: freeParticle() вернёт null, если в кадре уже
     * висит взрыв, и это нормально — волна просто будет реже. В reduceMotion
     * остаётся 15% (пол 6), вспышка идёт через общий [flash] и его потолок.
     */
    fun confetti(count: Int = 260) {
        val n = if (Juice.reduceMotion) (count * 0.15f).toInt().coerceAtLeast(6) else count
        // центр поля 8×8: клетки нумеруются 0..8, середина — ровно (4, 4)
        val cx = 4f
        val cy = 4f
        for (i in 0 until n) {
            val p = freeParticle() ?: return
            /* Угол равномерно по кругу + разброс на 0.8 шага, иначе кольцо
               выглядит нарисованным циркулем. */
            val a = ((i + rnd.nextFloat() * 0.8f) / n * 2.0 * PI).toFloat()
            val dx = cos(a)
            val dy = sin(a)
            // где родилась и докуда должна долететь — в клетках от центра
            val r0 = 0.3f + rnd.nextFloat() * 1.0f
            // 3.6 — середина края поля, 5.5 — почти угол (8×8 → угол ≈ 5.7)
            val reach = 3.6f + rnd.nextFloat() * 1.9f
            val drag = 0.85f + rnd.nextFloat() * 0.3f
            // дальние живут дольше: гаснут позже, яркость уходит наружу
            val ttl = 1.9f + (reach - 3.6f) * 0.15f
            /* Путь при экспоненциальном торможении = (v/drag)·(1 − e^(−drag·ttl)).
               Отсюда скорость, при которой к моменту угасания частица ровно
               дойдёт до своей дальней точки. */
            val sp = (reach - r0) * drag / (1f - exp(-drag * ttl))
            p.x = cx + dx * r0
            p.y = cy + dy * r0
            p.vx = dx * sp
            p.vy = dy * sp
            p.max = ttl
            p.life = ttl
            p.size = 0.075f + rnd.nextFloat() * 0.10f
            p.color = C.TILE[rnd.nextInt(6)]
            p.rot = rnd.nextFloat() * 6.28f
            p.rotV = (rnd.nextFloat() - 0.5f) * 14f
            p.shape = rnd.nextInt(3)
            /* Гравитация мягкая (у взрыва 11, у старого салюта 7): при drag ≈ 1
               она даёт просадку около клетки за жизнь частицы — волна остаётся
               радиальной, но оседает, как настоящий выдох. */
            p.grav = 2f
            p.drag = drag
            p.alive = true
        }
        flash(0.18f)
    }

    fun step(dt: Float) {
        val d = dt.coerceIn(0f, 0.05f)
        t += d

        for (p in particles) {
            if (!p.alive) continue
            p.life -= d
            if (p.life <= 0f) { p.alive = false; continue }
            p.vy += p.grav * d
            val drag = 1f - min(0.9f, p.drag * d)
            p.vx *= drag
            p.vy *= drag
            p.x += p.vx * d
            p.y += p.vy * d
            p.rot += p.rotV * d
        }

        for (r in rings) {
            if (!r.alive) continue
            r.life -= d
            if (r.life <= 0f) r.alive = false
        }

        for (p in popups) {
            if (!p.alive) continue
            p.life -= d
            if (p.life <= 0f) p.alive = false
        }

        zoomPunch *= (1f - min(1f, d * 7f))
        flash *= (1f - min(1f, d * 5.5f))
    }

    fun reset() {
        for (p in particles) p.alive = false
        for (r in rings) r.alive = false
        for (p in popups) p.alive = false
        zoomPunch = 0f
        flash = 0f
    }
}
