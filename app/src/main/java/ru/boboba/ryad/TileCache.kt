package ru.boboba.ryad

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path

/**
 * Кэш отрисованных фишек — отдельно тень и отдельно тело.
 *
 * Зачем кэш: наивный путь — на каждую фишку save/translate/rotate/scale
 * и заливка Path. Это 64 фишки × 2 слоя = 128 смен матрицы и 128 заливок
 * на кадр. На слабом устройстве заметно. Здесь кадр — это 64 drawBitmap.
 *
 * Почему два слоя, а не «фишка вместе с тенью в одной картинке»:
 * тень обязана рисоваться ПОД всеми телами. Иначе тень падающей фишки
 * ложится поверх тела соседней и выгрызает из неё чёрные куски —
 * ровно этот баг и был. Поэтому два массива битмапов и два прохода.
 *
 * Память: 6 типов × 2 слоя × (клетка+тень)². На типичном экране ~600 КБ.
 */
class TileCache {

    private val shadowBmp = arrayOfNulls<Bitmap>(TYPES)
    private val bodyBmp = arrayOfNulls<Bitmap>(TYPES)

    private var sizePx = 0
    private var shadowPx = 0
    private var pad = 2

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    /**
     * Сброс кэша. Нужен при смене темы: битмапы запечены с цветами палитры,
     * и без сброса после переключения на поле остались бы фишки прошлой темы
     * (тёмно-зелёная на тёмном фоне — то есть невидимая).
     */
    fun invalidate() {
        recycle()
        // -1, а не 0: 0 может совпасть с настоящим размером клетки,
        // и ensure() решил бы, что пересобирать нечего.
        sizePx = -1
        shadowPx = -1
    }

    /** Пересобирает кэш, если размер клетки или тени изменился. */
    fun ensure(cell: Float, shadow: Float) {
        val size = cell.toInt()
        val sh = shadow.toInt()
        if (size == sizePx && sh == shadowPx && bodyBmp[0] != null) return
        sizePx = size
        shadowPx = sh
        recycle()
        for (type in 0 until TYPES) {
            shadowBmp[type] = renderLayer(type, cell, shadow, body = false)
            bodyBmp[type] = renderLayer(type, cell, shadow, body = true)
        }
    }

    private fun recycle() {
        for (i in 0 until TYPES) {
            shadowBmp[i]?.recycle(); shadowBmp[i] = null
            bodyBmp[i]?.recycle(); bodyBmp[i] = null
        }
    }

    private fun renderLayer(type: Int, cell: Float, shadow: Float, body: Boolean): Bitmap {
        // слой тени шире на сдвиг; слой тела — ровно клетка
        val full = if (body) (cell + pad * 2).toInt() else (cell + shadow + pad * 2).toInt()
        val bmp = Bitmap.createBitmap(full, full, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val s = cell / 100f
        val path: Path = Art.paths[type]
        val isRing = type == Art.RING_TYPE

        /* ВАЖНО про порядок: после scale единицы становятся «клеточными»,
           поэтому translate(-50,-50) сдвигает на 50*s пикселей, а не на 50.
           Фигура после этого занимает [-cell/2, cell/2], значит чтобы
           положить её в [pad, pad+cell], сдвиг должен быть pad + cell/2.
           Раньше здесь стоял просто pad — фигура уезжала на полклетки,
           и в битмап попадала только её четверть. */
        val off = (if (body) pad.toFloat() else pad + shadow) + cell / 2f
        c.save()
        c.translate(off, off)
        c.scale(s, s)
        c.translate(-50f, -50f)
        /* Тень — отдельным токеном C.SHADOW, а не C.INK: в тёмной теме
           INK светлый, и «тень» из светлых силуэтов читалась как свечение
           под фишкой. Тень обязана оставаться тёмной в любой теме. */
        if (isRing) {
            stroke.color = if (body) C.TILE[type] else C.SHADOW
            stroke.strokeWidth = Art.RING_STROKE
            c.drawPath(path, stroke)
        } else {
            fill.color = if (body) C.TILE[type] else C.SHADOW
            c.drawPath(path, fill)
        }
        c.restore()
        return bmp
    }

    /**
     * Тень фишки. `cx/cy` — центр клетки, `sx/sy` — сжатие, `rot` — радианы.
     * Сдвиг тени уже вшит в картинку, поэтому позиционируем как тело.
     */
    fun drawShadow(
        canvas: Canvas, type: Int, cx: Float, cy: Float,
        sx: Float, sy: Float, rot: Float, alpha: Int,
    ) {
        val bmp = shadowBmp[type] ?: return
        drawLayer(canvas, bmp, type, cx, cy, sx, sy, rot, alpha, isShadow = true)
    }

    /** Тело фишки. */
    fun drawBody(
        canvas: Canvas, type: Int, cx: Float, cy: Float,
        sx: Float, sy: Float, rot: Float, alpha: Int,
    ) {
        val bmp = bodyBmp[type] ?: return
        drawLayer(canvas, bmp, type, cx, cy, sx, sy, rot, alpha, isShadow = false)
    }

    private fun drawLayer(
        canvas: Canvas, bmp: Bitmap, type: Int, cx: Float, cy: Float,
        sx: Float, sy: Float, rot: Float, alpha: Int, isShadow: Boolean,
    ) {
        if (alpha <= 2 || sx <= 0.001f || sy <= 0.001f) return
        paint.alpha = alpha
        canvas.save()
        canvas.translate(cx, cy)
        if (rot != 0f) canvas.rotate(rot * 57.29578f)
        canvas.scale(sx, sy)
        /* Оба слоя вычитают ОДНО И ТО ЖЕ смещение — центр тела в его
           битмапе (pad + cell/2). Тогда тело встаёт ровно в (cx, cy),
           а тень, у которой фигура нарисована на shadow правее/ниже,
           сама собой оказывается сдвинутой на shadow. Если вычитать
           у каждого слоя свой центр, тень прилипнет к фигуре и пропадёт. */
        canvas.translate(-(pad + sizePx / 2f), -(pad + sizePx / 2f))
        canvas.drawBitmap(bmp, 0f, 0f, paint)
        canvas.restore()
    }

    fun release() {
        recycle()
    }
}
