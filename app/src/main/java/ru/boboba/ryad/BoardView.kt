package ru.boboba.ryad

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.view.Choreographer
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.util.SparseArray
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

class BoardView(context: Context) : View(context) {
    private val ctx = context as MainActivity

    // ------------------------------------------------------------- состояние

    private val prefs = ctx.getSharedPreferences("ryad", Context.MODE_PRIVATE)
    private val sfx = Sfx(ctx)
    private fun str(id: Int) = resources.getString(id)
    private fun moves(n: Int) = resources.getQuantityString(R.plurals.move_count, n, n)
    private val fx = Fx(::str, ::moves)
    private val themeLabels = listOf(str(R.string.light), str(R.string.system), str(R.string.dark))
    private val rules = listOf(
        str(R.string.match_3) to str(R.string.rule_3),
        str(R.string.match_4) to str(R.string.rule_4),
        str(R.string.match_5) to str(R.string.rule_5),
        str(R.string.match_corner) to str(R.string.rule_corner),
    )
    private val tiles = TileCache()

    private var game: Game? = null
    private var inGame = false
    val inMenu: Boolean get() = !inGame

    private var unlocked = 1

    /**
     * Живой чекпоинт — разобранный сразу, а не по строке на каждый кадр.
     * По нему меню решает две вещи: рисовать ли на карточке «продолжить»
     * и продолжать ли партию вместо старта заново (см. [enterLevel]).
     * null — сохранения нет.
     */
    private var ckpt: Ckpt? = null

    /* Тема: C.LIGHT / C.DARK / C.SYSTEM. По умолчанию — «система»:
       игра не должна спорить с настройкой телефона, пока игрок сам
       не выбрал другое. Хранится в тех же prefs "ryad", что и остальные
       настройки. */
    private var themeMode = C.SYSTEM

    /** Игрок сам трогал переключатель движения — тогда системная настройка не главнее. */
    private var motionManual = false

    private var lastFrameNanos = 0L
    private var time = 0f

    /* Счётчики производительности: считаем реальный FPS и худший кадр.
       Выводятся в logcat по тегу RYADPERF при каждом переходе меню↔игра,
       чтобы можно было проверить слабое устройство без профайлера. */
    private var frameCount = 0
    private var frameAccum = 0f
    private var worstFrame = 0f

    private var scoreDisp = 0f
    private var lastScore = 0
    private var progDisp = 0f
    private var scorePulse = 0f
    private var resultT = 0f
    private var resultShown = false

    /* «МАРАФОН». Забег живёт в Game (поле `endless`), здесь только то,
       что нужно рисованию: рекорд из SharedPreferences и признак, что
       текущий забег его уже побил. */
    private var endlessBest = 0
    private var endlessNewRecord = false
    private var endlessSaved = false

    private var selR = -1
    private var selC = -1

    /* Демо-режим: игра играет сама. Нужен только для съёмки превью,
       в обычной сборке выключен. */
    var demo = false
    private var demoWait = 0f

    // ---------------------------------------------------------------- размеры

    private var density = resources.displayMetrics.density

    private var W = 0f
    private var H = 0f
    private var insetT = 0f
    private var insetB = 0f

    private var cell = 0f
    private var gap = 0f
    private var step = 0f
    private var border = 0f
    private var framePad = 0f
    private var frameW = 0f
    private var boardW = 0f
    private var boardX = 0f
    private var boardY = 0f
    private var bx = 0f
    private var by = 0f
    private var tileShadow = 0f
    private var shadowOff = 0f

    private var topbarTop = 0f
    private var topbarH = 0f
    private var statsTop = 0f
    private var statsH = 0f
    private var progTop = 0f
    private var progH = 0f
    private var hintTop = 0f

    /** Горизонтальный отступ контента. Полем, а не локальной: меню
     *  рисуется несколькими функциями, и отступ нужен им всем. */
    private var padX = 0f

    private val languageRect = RectF()
    private val updateRect = RectF()
    private var brandSize = 0f
    private var brandY = 0f
    private var brandY2 = 0f
    private var brandY3 = 0f
    private var taglineY = 0f
    private var footY = 0f
    private var soundRect = RectF()
    private var vibeRect = RectF()
    private var musicRect = RectF()
    private var motionRect = RectF()

    /**
     * Вертикальный ползунок темы в правом углу. Три остановки сверху вниз:
     * СВЕТЛАЯ — СИСТЕМА — ТЁМНАЯ. Тянуть вниз = темнее, это очевиднее
     * любого чипа с надписью.
     */
    private val themeSliderRect = RectF()

    /** Палец на ползунке: пока true, вертикальное движение — это тема, а не история. */
    private var themeDrag = false

    /** Анимированная позиция ползунка: 0 — верх (светлая), 1 — низ (тёмная). */
    private var themeKnobT = 0.5f

    /* Меню: постерный заголовок, слайдер сложности, листаемая история
       пройденного, большая кнопка «играть» и «МАРАФОН» внизу. */
    private val diffTrackRect = RectF()
    private var historyLabelY = 0f
    private var historyTop = 0f
    private var historyBottom = 0f
    private var historyRowH = 0f
    private var nextCardRect = RectF()
    private var marathonRect = RectF()

    /** Прокрутка истории: цель и текущее значение (сглаживается в update). */
    private var historyScroll = 0f
    private var historyScrollTarget = 0f
    private var historyMaxScroll = 0f
    private var historyDragY = 0f
    private var historyDragging = false
    private var historyDragMoved = false
    private var historyUserScrolled = false

    /** Анимация слайдера сложности: 0 — покой, 1 — только что переключили. */
    private var diffAnim = 0f
    private var diffKnobX = -1f

    /** Сложность следующего уровня. Сохраняется между запусками. */
    private var difficulty = Difficulty.SAME

    /**
     * План следующего уровня, посчитанный заранее в фоне. null — ещё
     * считается: карточка в этот момент показывает заглушку, а не
     * подвешивает кадр синхронной генерацией.
     */
    private var nextPlan: LevelPlan? = null

    private val resultBtn = RectF()

    private val backRect = RectF()
    private val restartRect = RectF()

    // ----------------------------------------------------------------- краски

    /* Одна гарнитура — один файл. Начертание больше не отдельный ресурс,
       а вариация оси wght (`Paint.setFontVariationSettings`, API 26 =
       minSdk): семь статических файлов весили в APK 105 КБ, два
       переменных — 36 КБ. Сборка шрифтов — tools/make_fonts.py. */
    private var interTf: Typeface? = null
    private var monoTf: Typeface? = null

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.BUTT
    }
    private val strokeRound = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    /** Ключи красок создаются в горячем пути отрисовки. Числовой ведёрный
     * кэш не создаёт строку при каждом попадании, а список внутри ведра
     * сохраняет точность при редком совпадении хешей. */
    private class PaintEntry(
        val sizeBits: Int,
        val color: Int,
        val weight: Int,
        val mono: Boolean,
        val spacingBits: Int,
        val align: Paint.Align,
        val paint: Paint,
    )

    private val paintCache = SparseArray<MutableList<PaintEntry>>(48)

    private val iconBack = Path()
    private val iconRestart = Path()
    /* drawStars рисует путь сразу, поэтому один Path можно переиспользовать
       между звёздами. Создавать новый Path на каждый кадр карточки результата
       было лишним давлением на GC. */
    private val starPathBuffer = Path()
    /* Переиспользуемые пути для значков спецфишек: их рисуется единицы
       за кадр, но аллоцировать Path в onDraw всё равно не стоит. */
    private val markPath = Path()
    private val markPath2 = Path()
    private val progressRect = RectF()
    private val progressInnerRect = RectF()
    private val digitGlyphs = Array(10) { it.toString() }

    /* Масштабы фишки — это временный результат для отрисовки. Не
       возвращаем Pair из tileScale: деструктуризация создавала объект и два
       boxed Float на каждую фишку в каждом проходе кадра, а затем эти
       короткоживущие объекты регулярно запускали GC. Храним результат в
       полях одного View, пока drawBoardGroup последовательно рисует фишки. */
    private var tileScaleX = 1f
    private var tileScaleY = 1f

    init {
        isFocusable = true
        isClickable = true
        isSoundEffectsEnabled = false // Use only Sfx; never add a system tap over a swap.
        /* Тема разрешается ДО первой краски: ниже палитра уже читается
           (фон, кэш фишек), и всё, что нарисуется в первом кадре, должно
           быть в цветах выбранной темы. */
        themeMode = prefs.getInt("theme", C.SYSTEM)
        /* Ползунок стартует уже на своей остановке, без выезда из середины
           на первом кадре меню. */
        themeKnobT = stopOfMode(themeMode) / 2f
        C.setDark(resolveDark())
        setBackgroundColor(C.PAPER)
        unlocked = prefs.getInt("unlocked", 1).coerceAtLeast(1)
        /* Чекпоинт читаем ещё до первого кадра: карточка «играть» рисуется
           по нему, и решение «продолжить или начать» тоже должно быть
           готово до первого касания. */
        ckpt = prefs.getString("ckpt", null)?.let { parseCkpt(it) }
        sfx.soundOn = prefs.getBoolean("sound", true)
        sfx.vibeOn = prefs.getBoolean("vibe", true)
        sfx.musicOn = prefs.getBoolean("music", true)
        Juice.reduceMotion = prefs.getBoolean("reduce_motion", false)
        /* Ручной флаг уже выставлен игроком — системную настройку он
           перекрывает (см. applySystemMotionPreference). */
        motionManual = prefs.getBoolean("reduce_motion_manual", false)
        difficulty = Difficulty.of(prefs.getInt("difficulty", 0))

        val b = Path()
        b.moveTo(15f, 5f); b.lineTo(7f, 12f); b.lineTo(15f, 19f)
        b.moveTo(7f, 12f); b.lineTo(21f, 12f)
        iconBack.set(b)

        val r = Path()
        r.addArc(RectF(5f, 5f, 19f, 19f), -55f, 285f)
        r.moveTo(15.5f, 3.2f); r.lineTo(20.2f, 8.2f); r.lineTo(14.2f, 9.4f)
        iconRestart.set(r)
    }

    // ------------------------------------------------------------------- тема

    /** Текущий режим: C.LIGHT / C.DARK / C.SYSTEM. */
    fun themeMode(): Int = themeMode

    /** Разрешённая тема: для «системы» — по uiMode конфигурации. */
    fun isDarkTheme(): Boolean = resolveDark()

    private fun resolveDark(): Boolean = when (themeMode) {
        C.LIGHT -> false
        C.DARK -> true
        /* Именно маска ночного режима: uiMode содержит и другие биты
           (тип устройства, размер экрана), сравнивать его целиком нельзя. */
        else -> (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
    }

    /**
     * Переприменить тему. Зовётся из MainActivity.onConfigurationChanged:
     * в манифесте `uiMode` в configChanges, поэтому активити при смене
     * системной темы не пересоздаётся и без этого вызова палитра осталась
     * бы от прошлой темы до перезапуска.
     */
    fun refreshTheme() = applyTheme()

    /**
     * Привести всё, что зависит от палитры, к текущей теме: саму палитру,
     * кэш красок и кэш фишек, фон вью, системные полосы.
     */
    private fun applyTheme() {
        val dark = resolveDark()
        /* Ранний выход по факту: refreshTheme зовётся и из onResume, а
           пересборка 12 битмапов фишек на каждом возврате в игру не нужна.
           Смена РЕЖИМА без смены палитры (система уже тёмная, игрок выбрал
           «тёмная») ничего не перекрашивает — и это правильно. */
        if (dark == C.dark) return
        C.setDark(dark)
        /* Краски кэшируются по цвету в ключе — без сброса старые записи
           отдавались бы в цветах прошлой темы. */
        paintCache.clear()
        /* Битмапы фишек запечены с C.TILE и C.SHADOW — их обязательно
           перерисовать, иначе на тёмном фоне остаются тёмные фишки. */
        tiles.invalidate()
        setBackgroundColor(C.PAPER)
        (context as? MainActivity)?.applySystemBars(dark)
        invalidate()
    }

    /** Выбор темы из меню: сохранить и применить сразу, без перезапуска. */
    private fun setThemeMode(mode: Int) {
        themeMode = mode
        prefs.edit().putInt("theme", mode).apply()
        applyTheme()
    }

    /** Остановка ползунка (0 — верх, 1 — середина, 2 — низ) → режим темы. */
    private fun modeAtStop(stop: Int): Int = when (stop) {
        0 -> C.LIGHT
        1 -> C.SYSTEM
        else -> C.DARK
    }

    /** Режим темы → остановка ползунка. */
    private fun stopOfMode(mode: Int): Int = when (mode) {
        C.LIGHT -> 0
        C.DARK -> 2
        else -> 1
    }

    /* Дорожка ползунка внутри его плашки: сверху отступ под заголовок
       «ТЕМА», снизу — под последнюю подпись. Отступы ужимаются вместе с
       плашкой: на низком экране фиксированные 30dp сверху оставляли под
       саму дорожку меньше, чем нужно трём остановкам. */
    private fun themeTrackTop(): Float =
        themeSliderRect.top + min(dp(30f), themeSliderRect.height() * 0.27f)

    private fun themeTrackBottom(): Float =
        themeSliderRect.bottom - min(dp(16f), themeSliderRect.height() * 0.13f)

    /**
     * Потянуть тему к координате Y. Останавливаемся не на пикселе, а на
     * ближайшей из трёх остановок: попасть пальцем в 1/3 высоты легко,
     * а «полутонкая» тема всё равно не имеет смысла.
     */
    private fun dragThemeTo(y: Float) {
        val a = themeTrackTop()
        val b = themeTrackBottom()
        if (b <= a) return
        val t = ((y - a) / (b - a)).coerceIn(0f, 1f)
        val mode = modeAtStop(Math.round(t * 2f).coerceIn(0, 2))
        if (mode != themeMode) {
            setThemeMode(mode)
            /* Одна вибрация на событие. Раньше здесь стоял ещё и
               performHapticFeedback(CONFIRM, FLAG_IGNORE_GLOBAL_SETTING):
               пока в манифесте не было android.permission.VIBRATE, buzz из
               sfx.ui() молча падал, и системная отдача оставалась
               единственным живым каналом. После починки разрешения они
               сработали бы оба — двойное жужжание на каждую ступень, — а
               FLAG_IGNORE_GLOBAL_SETTING вдобавок игнорирует выключатель
               «ВИБРАЦИЯ» в меню. Оставляем sfx.ui(): он и есть тактильный
               канал интерфейса и уважает настройку игрока. */
            sfx.ui()
        }
    }

    // --------------------------------------------------------------- жизненный цикл

    fun onResume() {
        sfx.start()
        /* Игрок мог включить «не беспокоить», пока приложение было в фоне. */
        sfx.refreshSilentMode()
        applySystemMotionPreference()
        /* Тема могла смениться в системе, пока игра стояла в фоне:
           onConfigurationChanged приходит не всегда (например, если окно
           в этот момент не видимо). Перечитываем uiMode на возврате —
           applyTheme сам выйдет, если палитра не изменилась. */
        if (themeMode == C.SYSTEM) applyTheme()
        lastFrameNanos = 0L
        if (!inGame) ctx.updates.onMenu()
        startFrameLoop()
        warmLevels()
    }

    /**
     * Системная настройка «убрать анимации» (Настройки → Специальные
     * возможности → Удалить анимации) должна работать без того, чтобы игрок
     * нашёл ещё и переключатель в меню. Ручной флаг остаётся главнее: если
     * игрок сам включил «ДВИЖЕНИЕ · МЕНЬШЕ», системная настройка его не
     * отменяет.
     */
    private fun applySystemMotionPreference() {
        if (motionManual) return
        val scale = try {
            android.provider.Settings.Global.getFloat(
                context.contentResolver,
                android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            )
        } catch (_: Throwable) {
            1f
        }
        Juice.reduceMotion = scale <= 0.05f
    }

    /**
     * Генерация уровня — это симуляция нескольких партий, ~50 мс на
     * эмуляторе и до 250 мс на слабом телефоне. Считаем заранее в фоновом
     * потоке, чтобы вход в уровень не давал паузу. Низкий приоритет:
     * сначала кадры, потом расчёты.
     *
     * Именно это и есть предгенерация следующего уровня: пока игрок
     * проходит текущий, следующий уже посчитан, и переход мгновенный.
     */
    private fun warmLevels(force: Boolean = false) {
        if (warmStarted && !force) return
        if (force) {
            warmThread?.interrupt()
            warmThread = null
        }
        warmStarted = true
        val gen = ++warmGen
        val lv = unlocked
        val d = difficulty
        nextPlan = null
        val th = Thread {
            if (Thread.currentThread().isInterrupted || gen != warmGen) return@Thread
            try {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            } catch (_: Throwable) {
            }
            if (Thread.currentThread().isInterrupted || gen != warmGen) return@Thread
            val p = LevelGen.cached(lv, d)
            // Publish on the UI thread, before warming future levels. A stale
            // thread must never replace a newer difficulty's preview or plan.
            post {
                if (gen == warmGen) {
                    nextPlan = p
                    invalidate()
                }
            }
            if (!Thread.currentThread().isInterrupted && gen == warmGen) {
                LevelGen.warm(lv + 1, 2, d)
            }
        }
        th.isDaemon = true
        warmThread = th
        th.start()
    }

    private var warmStarted = false
    private var warmThread: Thread? = null

    @Volatile
    private var warmGen = 0

    fun onPause() {
        Choreographer.getInstance().removeFrameCallback(frameCb)
        framePosted = false
        warmGen++
        warmThread?.interrupt()
        warmThread = null
        warmStarted = false
        sfx.stop()
        game?.let { saveCheckpoint(it) }
        save()
    }

    private fun save() {
        prefs.edit()
            .putInt("unlocked", unlocked)
            .putBoolean("sound", sfx.soundOn)
            .putBoolean("vibe", sfx.vibeOn)
            .putBoolean("music", sfx.musicOn)
            .putInt("difficulty", difficulty.delta)
            .apply()
    }

    /** Демо-режим: играет сама. Только для съёмки превью. */
    fun startDemo() {
        demo = true
        startLevel(1)
    }

    /** Демо-режим, но сразу со спецфишками на поле — для проверки вида. */
    fun startDemoSpecials() {
        startLevel(1)
        // по одной заряженной каждого направления, алмаз и бомба
        game?.cells?.getOrNull(1 * N + 1)?.let { it.power = 1; it.powerDir = 0; it.charge = 0f }
        game?.cells?.getOrNull(4 * N + 1)?.let { it.power = 1; it.powerDir = 1; it.charge = 0f }
        game?.cells?.getOrNull(2 * N + 5)?.let { it.power = 2; it.charge = 0f }
        game?.cells?.getOrNull(5 * N + 5)?.let { it.power = 3; it.charge = 0f }
    }

    private fun autoplay(g: Game, dt: Float) {
        /* Партия кончилась и карточка уже показана — перезапускаем.
           Раньше эта ветка была НЕДОСТИЖИМА: следующая строка выходила по
           g.finished, то есть демо навсегда замирало на карточке результата
           (в логах — десятки секунд phase=LOSE без единого хода). Из-за этого
           нельзя было снять ни победу, ни волну конфетти.
           Держим карточку resultT, а не перезапускаем сразу: демо-режим
           существует для съёмки превью, а карточка с волной конфетти живёт
           всего один кадр, если стартовать уровень немедленно. */
        if (resultShown && (g.phase == Phase.WIN || g.phase == Phase.LOSE)) {
            if (resultT < 2.6f) return
            /* Марафон заканчивается в LOSE, но не проигран: перезапускать его
               надо тем же путём, что и кнопка «ЕЩЁ РАЗ», а не startLevel(1) —
               иначе демо молча уезжает в кампанию. */
            when {
                g.endless != null -> startEndless()
                g.won -> startLevel(g.level + 1)
                else -> startLevel(g.level, g.plan.difficulty)
            }
            return
        }
        if (g.phase != Phase.IDLE || g.finished) return
        demoWait += dt
        if (demoWait < 0.42f) return
        demoWait = 0f
        val m = g.findAnyMove() ?: run { g.shuffle(); return }
        doSwap(m[0], m[1], m[2], m[3])
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        @Suppress("DEPRECATION")
        insetT = insets.systemWindowInsetTop.toFloat()
        @Suppress("DEPRECATION")
        insetB = insets.systemWindowInsetBottom.toFloat()
        if (W > 0f) relayout()
        return insets
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        W = w.toFloat()
        H = h.toFloat()
        relayout()
    }

    private fun dp(v: Float) = v * density

    private fun relayout() {
        if (W <= 0f || H <= 0f) return
        // Keep a minimum logical canvas even on short screens and split windows.
        density = minOf(resources.displayMetrics.density, W / 320f, (H - insetT - insetB) / 660f)
            .coerceAtLeast(0.1f)
        padX = dp(18f)
        val availW = W - 2f * padX

        border = Math.round(dp(2.5f)).toFloat()
        framePad = Math.round(dp(12f)).toFloat()
        gap = Math.round(dp(4f)).toFloat()

        // вертикальные полосы: сверху шапка со счётчиками, снизу — общий блок
        val top = insetT + dp(6f)
        topbarTop = top
        topbarH = dp(52f)
        statsTop = top + topbarH + dp(6f)
        statsH = dp(46f)
        progTop = statsTop + statsH + dp(14f)
        progH = dp(11f)

        val hintH = dp(74f)

        // клетка: минимум из ширины и высоты
        val byWidth = (availW - 2f * border - 2f * framePad - 7f * gap) / 8f
        val bottomLimit = H - insetB - dp(10f)
        val fixedAbove = progTop + progH
        val byHeight = (bottomLimit - fixedAbove - hintH - 2f * border - 2f * framePad - 7f * gap) / 8f
        var c = floor(min(byWidth, byHeight))
        c = min(c, dp(66f))
        c = max(c, dp(18f))
        cell = c
        boardW = 8f * cell + 7f * gap
        frameW = boardW + 2f * framePad + 2f * border
        step = cell + gap
        tileShadow = max(2f, Math.round(dp(3f)).toFloat())
        shadowOff = max(3f, Math.round(dp(6f)).toFloat())

        /* Поле ограничено шириной экрана, поэтому на высоких экранах по
           вертикали остаётся запас. Центрируем РОВНО рамку, а подсказку
           вешаем под ней уже в свободном месте: если центрировать «рамку
           вместе с подсказкой», то в моменты, когда подсказка не рисуется
           (идёт анимация), поле выглядит съехавшим вниз. */
        val g2 = dp(30f)   // поле → подсказка

        val stackTop = fixedAbove + (bottomLimit - fixedAbove - frameW) / 2f

        bx = (W - frameW) / 2f
        by = stackTop
        boardX = bx + border + framePad
        boardY = by + border + framePad
        hintTop = by + frameW + g2

        // кнопки в шапке
        val btn = dp(40f)
        backRect.set(padX, topbarTop + (topbarH - btn) / 2f, padX + btn, topbarTop + (topbarH + btn) / 2f)
        restartRect.set(W - padX - btn, backRect.top, W - padX, backRect.bottom)

        // меню
        // Три строки заголовка; справа от последней — язык и обновления.
        brandSize = min(dp(48f), W * 0.135f)
        val lead = brandSize * 0.96f
        brandY = insetT + dp(18f) + brandSize * 0.78f
        brandY2 = brandY + lead
        brandY3 = brandY2 + lead
        taglineY = brandY3 + dp(30f)
        updateRect.set(W - padX - dp(92f), brandY3 - dp(36f), W - padX, brandY3 + dp(4f))
        languageRect.set(updateRect.left - dp(48f), updateRect.top, updateRect.left - dp(6f), updateRect.bottom)

        /* Слайдер сложности — сверху, как и просили. Три остановки,
           между ними плавно едет ползунок. */
        val trackH = dp(44f)
        diffTrackRect.set(padX, taglineY + dp(40f), W - padX, taglineY + dp(40f) + trackH)

        val footH = dp(26f)
        footY = H - insetB - dp(14f) - footH / 2f
        val marathonH = dp(54f)
        marathonRect.set(padX, footY - dp(22f) - marathonH, W - padX, footY - dp(22f))
        val playH = dp(102f)
        nextCardRect.set(padX, marathonRect.top - dp(12f) - playH, W - padX, marathonRect.top - dp(12f))

        historyLabelY = diffTrackRect.bottom + dp(30f)
        historyTop = historyLabelY + dp(16f)
        historyBottom = nextCardRect.top - dp(20f)
        historyRowH = dp(34f)

        /* Вертикальный ползунок темы — в правом верхнем углу области
           истории. Именно здесь, а не в строке подписи «СЛОЖНОСТЬ»: чип
           занимал место по горизонтали, а ползунку нужна высота. Угол
           области истории — единственное место, где он никого не задевает:
           слева от него короткие строки уровней, а правила (пока история
           пуста) сдвигаются вниз под него.
           Считается ПОСЛЕ historyTop/historyBottom: пока они были не
           заданы, плашка вставала в нулевую координату и налезала на
           строку состояния. */
        val slW = dp(86f)
        val bandH = historyBottom - historyTop
        val slH = min(dp(126f), bandH - dp(4f)).coerceAtLeast(dp(74f))
        themeSliderRect.set(W - padX - slW, historyTop + dp(2f), W - padX, historyTop + dp(2f) + slH)

        /* В историю кладём ВСЁ пройденное, а не хвост: её теперь можно
           листать и с неё можно вернуться на любой уровень. */
        val contentH = (unlocked - 1) * historyRowH
        historyMaxScroll = max(0f, contentH - (historyBottom - historyTop))
        // по умолчанию листаем к свежему: там игрок и находится
        if (!historyUserScrolled) historyScrollTarget = historyMaxScroll
        historyScrollTarget = historyScrollTarget.coerceIn(0f, historyMaxScroll)
        historyScroll = historyScroll.coerceIn(0f, historyMaxScroll)

        // Четыре переключателя, каждый с подписью под названием.
        val fourth = (W - 2f * padX) / 4f
        val fy = footY
        soundRect.set(padX, fy - dp(20f), padX + fourth, fy + dp(22f))
        musicRect.set(padX + fourth, fy - dp(20f), padX + fourth * 2f, fy + dp(22f))
        vibeRect.set(padX + fourth * 2f, fy - dp(20f), padX + fourth * 3f, fy + dp(22f))
        motionRect.set(padX + fourth * 3f, fy - dp(20f), W - padX, fy + dp(22f))

        /* Размеры текста зависят от cell/density. При изменении окна старые
           записи всё равно больше не пригодятся, поэтому освобождаем их
           вместо накопления вариантов для каждого размера split-screen. */
        paintCache.clear()

        // кнопка результата
        val bw = min(dp(260f), W - dp(72f))
        resultBtn.set(W / 2f - bw / 2f, 0f, W / 2f + bw / 2f, dp(58f))
    }

    // ------------------------------------------------------------------ краски

    private fun inter(): Typeface? {
        interTf?.let { return it }
        val t = try {
            resources.getFont(R.font.inter)
        } catch (e: Throwable) {
            Typeface.DEFAULT_BOLD
        }
        interTf = t
        return t
    }

    private fun mono(): Typeface? {
        monoTf?.let { return it }
        val t = try {
            resources.getFont(R.font.mono)
        } catch (e: Throwable) {
            Typeface.MONOSPACE
        }
        monoTf = t
        return t
    }

    /**
     * Начертание как вариация оси wght.
     *
     * Диапазоны файлов уже обрезаны до нужных: у Inter 400…800, у моно
     * 400…700. Моно исторически знало только два веса, и это сохранено:
     * округление до 400/700 не даёт «полужирному» тексту HUD поплыть.
     *
     * `setFontVariationSettings` возвращает false (а не бросает), если
     * шрифт не переменный — например, когда сработал фолбэк на системную
     * гарнитуру. Молча остаёмся на дефолтном начертании: текст важнее веса.
     */
    private fun applyWeight(p: Paint, weight: Int, isMono: Boolean) {
        val w = if (isMono) {
            if (weight >= 700) 700 else 400
        } else {
            weight.coerceIn(400, 800)
        }
        p.setFontVariationSettings("\"wght\" $w")
    }

    private fun tp(
        size: Float,
        color: Int,
        weight: Int = 400,
        isMono: Boolean = false,
        spacing: Float = 0f,
        align: Paint.Align = Paint.Align.LEFT,
    ): Paint {
        val sizeBits = java.lang.Float.floatToIntBits(size)
        val spacingBits = java.lang.Float.floatToIntBits(spacing)
        val alignId = when (align) {
            Paint.Align.LEFT -> 0
            Paint.Align.CENTER -> 1
            Paint.Align.RIGHT -> 2
        }
        var key = sizeBits
        key = 31 * key + color
        key = 31 * key + weight
        key = 31 * key + if (isMono) 1 else 0
        key = 31 * key + spacingBits
        key = 31 * key + alignId
        val bucket = paintCache[key]
        if (bucket != null) {
            for (entry in bucket) {
                if (entry.sizeBits == sizeBits && entry.color == color &&
                    entry.weight == weight && entry.mono == isMono &&
                    entry.spacingBits == spacingBits && entry.align == align
                ) return entry.paint
            }
        }
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            isSubpixelText = true
            textSize = size
            this.color = color
            typeface = if (isMono) mono() else inter()
            letterSpacing = spacing
            textAlign = align
        }
        applyWeight(p, weight, isMono)
        val entry = PaintEntry(sizeBits, color, weight, isMono, spacingBits, align, p)
        if (bucket == null) paintCache.put(key, arrayListOf(entry)) else bucket.add(entry)
        return p
    }

    private fun baselineFor(p: Paint, cy: Float): Float {
        val fm = p.fontMetrics
        return cy - (fm.ascent + fm.descent) / 2f
    }

    private fun text(canvas: Canvas, s: String, x: Float, cy: Float, p: Paint) {
        canvas.drawText(s, x, baselineFor(p, cy), p)
    }

    private fun fitted(canvas: Canvas, s: String, x: Float, cy: Float, p: Paint, width: Float) {
        val size = p.textSize
        val measured = p.measureText(s)
        if (measured > width) p.textSize = size * width / measured
        text(canvas, s, x, cy, p)
        p.textSize = size
    }

    // ------------------------------------------------------------------ цикл

    private var framePosted = false

    private fun startFrameLoop() {
        if (framePosted) return
        framePosted = true
        Choreographer.getInstance().postFrameCallback(frameCb)
    }

    /** Меню не меняется между действиями. Останавливаем VSync-цикл, когда
     * там нет прокрутки или короткой анимации ползунков, чтобы статичный
     * экран не держал CPU/GPU на 60 FPS и не приводил к тепловому троттлингу. */
    private fun menuNeedsFrames(): Boolean =
        abs(historyScrollTarget - historyScroll) >= 0.3f ||
            abs(stopOfMode(themeMode) / 2f - themeKnobT) >= 0.002f ||
            diffAnim > 0.01f

    private val frameCb = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            // Subtract before converting to Float: uptime loses frame precision after days.
            var dt = if (lastFrameNanos == 0L) 0.016f else (frameTimeNanos - lastFrameNanos) / 1_000_000_000f
            lastFrameNanos = frameTimeNanos
            if (dt < 0f) dt = 0.016f
            if (dt > 0.05f) dt = 0.05f
            time += dt
            update(dt)
            invalidate()
            // статистика кадра
            frameCount++
            frameAccum += dt
            if (dt > worstFrame) worstFrame = dt
            if ((BuildConfig.DEBUG || BuildConfig.DEVTOOLS) && frameAccum >= 2f) {
                val fps = frameCount / frameAccum
                android.util.Log.i(
                    "RYADPERF",
                    "fps=${"%.1f".format(fps)} worst=${"%.1f".format(worstFrame * 1000f)}ms " +
                        "phase=${game?.phase?.name ?: "menu"}",
                )
                frameCount = 0
                frameAccum = 0f
                worstFrame = 0f
            }
            if (inGame || menuNeedsFrames()) {
                Choreographer.getInstance().postFrameCallback(this)
            } else {
                framePosted = false
            }
        }
    }

    private fun update(dt: Float) {
        val g = game
        if (inGame && g != null) {
            g.step(dt)
            /* Отложенный свайп: игрок провёл пальцем во время каскада —
               ход применяется, как только поле успокоилось. */
            applyPendingSwap(g)
            if (demo) {
                autoplay(g, dt)
                if (game !== g) return
            }
            // каждый прирост очков дёргает счётчик — иначе он растёт «мёртво»
            if (g.score > lastScore) scorePulse = 1f
            lastScore = g.score
            scoreDisp += (g.score - scoreDisp) * min(1f, dt * 9f)
            if (abs(g.score - scoreDisp) < 0.5f) scoreDisp = g.score.toFloat()
            val p = if (g.target > 0) (g.score.toFloat() / g.target).coerceIn(0f, 1f) else 0f
            progDisp += (p - progDisp) * min(1f, dt * 7f)

            if (g.phase == Phase.WIN || g.phase == Phase.LOSE) {
                /* Зачёт победы живёт здесь, в update(), а не в отрисовке
                   карточки. Раньше onLevelWon вызывался из drawResult, и этого
                   было достаточно ровно один раз за запуск: флаг resultSaved
                   сбрасывался только на проигрыше, то есть на карточке,
                   которая рисуется лишь в фазах WIN/LOSE. После первой победы
                   он оставался true навсегда, onLevelWon больше не звался,
                   unlocked замирал — история заканчивалась на уровне, где
                   игрок выиграл впервые, а «ДАЛЬШЕ» после перезапуска вело на
                   тот же уровень. Теперь зачёт не зависит от того, был ли
                   кадр отрисовки, и сбрасывается на каждом новом уровне. */
                if (!resultSaved) {
                    resultSaved = true
                    if (g.endless != null) {
                        if (g.score > endlessBest) {
                            endlessBest = g.score
                            endlessNewRecord = true
                            prefs.edit().putInt("endless_best", endlessBest).apply()
                        }
                    } else {
                        dropCheckpoint()
                        if (g.won) onLevelWon(g.level, g.stars)
                    }
                }
                resultT += dt
                if (resultT > 0.45f && !resultShown) {
                    resultShown = true
                    /* Карточка не должна выпрыгивать из тишины: у неё
                       свой, отдельный от победы отклик — она событие
                       интерфейса, а не игровое. */
                    val card = Juice.forCardIn()
                    sfx.cardIn()
                    if (card.hapticMs > 0L) sfx.buzz(card.hapticMs, card.hapticAmp)
                }
            }
            if (g.phase == Phase.CLEAR || g.phase == Phase.FALL) selR = -1
        } else {
            /* История листается с инерцией-«пружиной»: цель задаётся
               пальцем или ресайзом, а текущее значение догоняет её.
               Так прокрутка не дёргается на дешёвых экранах. */
            val k = min(1f, dt * 16f)
            historyScroll += (historyScrollTarget - historyScroll) * k
            if (abs(historyScrollTarget - historyScroll) < 0.3f) historyScroll = historyScrollTarget
            // ползунок сложности едет к своей остановке
            val tr = diffTrackRect
            if (tr.width() > 0f) {
                val seg = tr.width() / 3f
                val target = tr.left + seg * (difficulty.ordinal + 0.5f)
                if (diffKnobX < 0f) diffKnobX = target
                diffKnobX += (target - diffKnobX) * min(1f, dt * 14f)
            }
            /* Ползунок темы догоняет свою остановку так же плавно, как
               ползунок сложности. Тянет его палец — тогда позиция и так
               совпадает, а вот тап по треку и смена режима из системы
               должны доехать, а не прыгнуть. */
            val knobTarget = stopOfMode(themeMode) / 2f
            themeKnobT += (knobTarget - themeKnobT) * min(1f, dt * 18f)
            if (abs(knobTarget - themeKnobT) < 0.002f) themeKnobT = knobTarget
            diffAnim = max(0f, diffAnim - dt * 2.6f)
        }
        scorePulse *= (1f - min(1f, dt * 6f))
    }

    // ------------------------------------------------------------------ ввод

    private var downX = 0f
    private var downY = 0f
    private var downT = 0L
    private var downR = -1
    private var downC = -1
    private var swiped = false
    private var multiTouch = false

    override fun onTouchEvent(e: MotionEvent): Boolean {
        /* Любое событие ввода может изменить экран после того, как статичный
           цикл меню остановился. Запускаем его для DOWN/MOVE/UP, иначе при
           долгом удержании первый кадр успеет завершить цикл до ACTION_UP. */
        startFrameLoop()
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x
                downY = e.y
                downT = System.currentTimeMillis()
                swiped = false
                multiTouch = false
                historyDragging = false
                historyDragMoved = false
                historyDragY = e.y
                /* Ползунок темы перехватывает касание раньше истории:
                   он лежит в той же вертикальной полосе, что и список,
                   и без этого вертикальный жест по нему прокручивал бы
                   историю. Зона касания шире самой плашки на палец —
                   в угол целиться неудобно. */
                themeDrag = !inGame && themeSliderRect.width() > 0f &&
                    e.x >= themeSliderRect.left - dp(10f) && e.x <= themeSliderRect.right + dp(10f) &&
                    e.y >= themeSliderRect.top - dp(10f) && e.y <= themeSliderRect.bottom + dp(10f)
                if (themeDrag) dragThemeTo(e.y)
                if (inGame) {
                    val rc = cellAt(e.x, e.y)
                    downR = rc[0]
                    downC = rc[1]
                }
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                multiTouch = true
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!inGame) {
                    /* Палец на ползунке темы — это тема, а не прокрутка
                       истории: иначе жест по нему уводил бы список. */
                    if (themeDrag) {
                        dragThemeTo(e.y)
                        return true
                    }
                    /* В меню вертикальное движение по истории — это
                       прокрутка, а не тап. Иначе список невозможно
                       листать: любое касание открывало бы уровень. */
                    if (!historyDragging && !multiTouch &&
                        e.y > historyTop && e.y < historyBottom
                    ) {
                        if (abs(e.y - downY) > dp(8f)) {
                            historyDragging = true
                            historyUserScrolled = true
                        }
                    }
                    if (historyDragging) {
                        val dy = e.y - historyDragY
                        historyDragY = e.y
                        if (abs(dy) > 0.01f) historyDragMoved = true
                        historyScrollTarget = (historyScrollTarget - dy).coerceIn(0f, historyMaxScroll)
                        // ведём и текущее значение, чтобы не отставало
                        historyScroll = (historyScroll - dy).coerceIn(0f, historyMaxScroll)
                    }
                    return true
                }
                if (swiped || multiTouch) return true
                val dx = e.x - downX
                val dy = e.y - downY
                val thr = dp(18f)
                if (abs(dx) > thr || abs(dy) > thr) {
                    swiped = true
                    if (downR >= 0) {
                        if (abs(dx) > abs(dy)) {
                            val c2 = downC + if (dx > 0) 1 else -1
                            doSwap(downR, downC, downR, c2)
                        } else {
                            val r2 = downR + if (dy > 0) 1 else -1
                            doSwap(downR, downC, r2, downC)
                        }
                    }
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (multiTouch) return true
                val dt = System.currentTimeMillis() - downT
                /* Отпустили ползунок темы — на этом жест и закончился:
                   ни тапа по меню, ни прокрутки истории отсюда не будет. */
                if (themeDrag) {
                    themeDrag = false
                    return true
                }
                if (historyDragging || historyDragMoved) {
                    historyDragging = false
                    return true
                }
                if (!swiped && dt < 600) {
                    performClick()
                    onTap(e.x, e.y)
                }
                return true
            }
        }
        return super.onTouchEvent(e)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun cellAt(x: Float, y: Float): IntArray {
        val c = floor((x - boardX) / step).toInt()
        val r = floor((y - boardY) / step).toInt()
        if (r in 0 until N && c in 0 until N) {
            val lx = x - (boardX + c * step)
            val ly = y - (boardY + r * step)
            if (lx <= cell && ly <= cell) return intArrayOf(r, c)
        }
        return intArrayOf(-1, -1)
    }

    private fun doSwap(r1: Int, c1: Int, r2: Int, c2: Int) {
        if (r2 !in 0 until N || c2 !in 0 until N) return
        val g = game ?: return
        selR = -1
        selC = -1
        /* Свайп во время анимации раньше просто исчезал: trySwap возвращал
           false, и на этом всё заканчивалось — ни возврата, ни звука. При
           ходе в 3–4 секунды это секунды мёртвого ввода. Теперь такой свайп
           запоминается и применяется, как только поле успокоится. Буфер на
           один ход: игрок успевает передумать, и «очередь свайпов» не
           выстреливает пачкой. */
        if (!g.canAcceptInput()) {
            pendingSwap = intArrayOf(r1, c1, r2, c2)
            return
        }
        pendingSwap = null
        val ok = g.trySwap(r1, c1, r2, c2)
        if (ok) {
            resultShown = false
            resultT = 0f
        }
    }

    /** Отложенный свайп: применяется в update(), когда поле снова свободно. */
    private var pendingSwap: IntArray? = null

    private fun applyPendingSwap(g: Game) {
        val p = pendingSwap ?: return
        if (!g.canAcceptInput()) return
        pendingSwap = null
        val ok = g.trySwap(p[0], p[1], p[2], p[3])
        if (ok) {
            resultShown = false
            resultT = 0f
        }
    }

    private fun onTap(x: Float, y: Float) {
        if (!inGame) {
            onMenuTap(x, y)
            return
        }
        val g = game ?: return

        if (resultShown) {
            /* Назад с карточки результата — в меню, в том числе из марафона:
               забег закончился, и единственный выход не должен быть «ещё раз». */
            if (backRect.contains(x, y)) {
                sfx.ui()
                toMenu()
                return
            }
            if (resultBtn.contains(x, y)) {
                sfx.ui()
                if (g.endless != null) startEndless()
                /* Проигрыш — повтор ЭТОГО ЖЕ уровня с той же целью, с какой
                   он игрался: иначе «ещё раз» подсовывало бы другую цель. */
                else if (g.won) startLevel(g.level + 1) else startLevel(g.level, g.plan.difficulty)
            }
            return
        }
        if (g.phase == Phase.WIN || g.phase == Phase.LOSE) return

        if (backRect.contains(x, y)) {
            sfx.ui()
            toMenu()
            return
        }
        if (restartRect.contains(x, y)) {
            sfx.ui()
            /* Рестарт — это «начать заново тот же уровень», а не «сменить
               сложность»: цель и ходы обязаны остаться теми, что на экране. */
            if (g.endless != null) startEndless() else startLevel(g.level, g.plan.difficulty)
            return
        }

        val rc = cellAt(x, y)
        if (rc[0] < 0) return
        val r = rc[0]
        val c = rc[1]
        if (g.phase != Phase.IDLE) return

        if (selR < 0) {
            selR = r
            selC = c
            g.select(r, c)
            // Respect both the game toggle and Android's haptic preference.
            if (sfx.vibeOn) {
                performHapticFeedback(
                    if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM
                    else HapticFeedbackConstants.VIRTUAL_KEY,
                )
            }
        } else if (selR == r && selC == c) {
            selR = -1
            selC = -1
        } else if (abs(selR - r) + abs(selC - c) == 1) {
            val a = selR
            val b = selC
            selR = -1
            selC = -1
            /* Через doSwap, а не напрямую: тап-обмен тоже должен попадать в
               буфер, если поле в этот момент ещё анимируется. */
            doSwap(a, b, r, c)
        } else {
            selR = r
            selC = c
            g.select(r, c)
        }
    }

    private fun onMenuTap(x: Float, y: Float) {
        if (languageRect.contains(x, y)) return ctx.chooseLanguage()
        if (updateRect.contains(x, y)) return ctx.updates.show()
        if (soundRect.contains(x, y)) {
            sfx.soundOn = !sfx.soundOn
            sfx.ui()
            save()
            return
        }
        if (musicRect.contains(x, y)) {
            sfx.musicOn = !sfx.musicOn
            sfx.ui()
            save()
            return
        }
        if (vibeRect.contains(x, y)) {
            sfx.vibeOn = !sfx.vibeOn
            sfx.ui()
            save()
            return
        }
        if (motionRect.contains(x, y)) {
            Juice.reduceMotion = !Juice.reduceMotion
            motionManual = true
            prefs.edit()
                .putBoolean("reduce_motion", Juice.reduceMotion)
                .putBoolean("reduce_motion_manual", true)
                .apply()
            sfx.ui()
            return
        }
        /* Ползунок темы тапом не переключается по кругу, как прежний чип:
           тап — это «поставить ползунок сюда», и он уже обработан в
           ACTION_DOWN через dragThemeTo. Здесь только глушим событие,
           чтобы тап по ползунку не провалился в историю под ним. */
        if (themeSliderRect.contains(x, y)) return
        if (diffTrackRect.contains(x, y)) {
            val seg = diffTrackRect.width() / 3f
            val idx = ((x - diffTrackRect.left) / seg).toInt().coerceIn(0, 2)
            val d = Difficulty.entries[idx]
            if (d != difficulty) {
                difficulty = d
                diffAnim = 1f
                sfx.ui()
                save()
                warmLevels(force = true)
            }
            return
        }
        if (nextCardRect.contains(x, y)) {
            sfx.ui()
            /* Не startLevel: если этот уровень уже начат, «играть» —
               это «продолжить», а не «заново» (см. enterLevel). */
            enterLevel(unlocked)
            return
        }
        if (marathonRect.contains(x, y)) {
            sfx.ui()
            startEndless()
            return
        }
        /* История: попадание по строке открывает этот уровень. Так
           пройденное не «архив», а рабочий список — можно вернуться
           и переиграть любой открытый. Начатая партия этого уровня
           продолжается, как и с кнопки «играть». */
        if (y >= historyTop && y <= historyBottom) {
            val idx = ((y - historyTop + historyScroll) / historyRowH).toInt()
            if (idx in 0 until unlocked - 1 && x < themeSliderRect.left) {
                val n = idx + 1
                sfx.ui()
                enterLevel(n)
                return
            }
        }
    }

    // ------------------------------------------------------------- управление

    /**
     * Запуск «МАРАФОНА». Публичная и без параметров: кнопку в меню вешает
     * вызывающий слой, этот метод от него не зависит.
     *
     * Сид каждый раз новый — забег начинается с другой доски. Поле
     * в марафоне строится не из плана уровня, поэтому LevelGen здесь нужен
     * только как заглушка параметра конструктора (план не читается).
     */
    fun startEndless() {
        val run = EndlessRun(System.nanoTime())
        game = Game(1, sfx, fx, LevelGen.cached(1), run)
        endlessBest = prefs.getInt("endless_best", 0)
        endlessNewRecord = false
        endlessSaved = false
        fx.reset()
        Juice.resetPeak()
        inGame = true
        selR = -1
        selC = -1
        scoreDisp = 0f
        lastScore = 0
        progDisp = 0f
        resultT = 0f
        resultShown = false
        resultSaved = false
        pendingSwap = null
    }

    /**
     * Запуск уровня.
     *
     * @param force сложность, заданная явно (рестарт, повтор после
     *   проигрыша). null — выбираем сами, см. ниже.
     *
     * Ползунок сложности — ручка для СЛЕДУЮЩЕГО уровня, то есть для
     * фронтира. Пройденный уровень переигрывается с записанными целью
     * и ходами (см. withSavedGoal): «переиграть» обязано значить «тот же
     * уровень», а не «другая цель по текущему ползунку».
     */
    private fun startLevel(n: Int, force: Difficulty? = null) {
        val lvl = n.coerceAtLeast(1)
        val d = force ?: if (lvl == unlocked) difficulty else diffOf(lvl)
        /* Для следующего уровня берём уже посчитанный в фоне план — именно
           ради этого он и считался. Если поток ещё не успел (первый запуск),
           падаем на синхронную генерацию: это один раз и без альтернативы.
           Предрассчитан он ровно для (unlocked, difficulty), поэтому при
           любой другой паре идём в кэш планов. */
        val base = if (lvl == unlocked && d == difficulty) {
            nextPlan ?: LevelGen.cached(lvl, d)
        } else {
            LevelGen.cached(lvl, d)
        }
        /* Записанные числа сильнее любого пересчёта: у пройденного уровня
           цель и ходы берём из сохранения, у фронтира записи нет и план
           остаётся как есть. */
        val plan = withSavedGoal(lvl, base)
        val g = Game(lvl, sfx, fx, plan)
        /* Чекпоинт пишем на каждом «поле успокоилось». Так закрытие
           приложения — в том числе выгрузка из памяти системой — не
           отнимает прогресс. */
        g.onCheckpoint = { saveCheckpoint(g) }
        game = g
        fx.reset()
        inGame = true
        selR = -1
        selC = -1
        scoreDisp = 0f
        lastScore = 0
        progDisp = 0f
        resultT = 0f
        resultShown = false
        /* Флаг «победа уже зачтена» обязан сбрасываться на КАЖДОМ новом
           уровне. Он сбрасывался только в drawResult при проигрыше, а карточка
           результата рисуется лишь в фазах WIN/LOSE — то есть после первой
           победы за запуск он оставался true навсегда. Из-за этого onLevelWon
           больше не вызывался: unlocked замирал, история заканчивалась на
           уровне, где игрок выиграл впервые, и после перезапуска «ДАЛЬШЕ»
           вело на тот же уровень. */
        resultSaved = false
        pendingSwap = null
        saveCheckpoint(g)
    }

    /**
     * Возобновление с чекпоинта. Возвращает true, если партия
     * восстановлена: тогда игрок при запуске сразу попадает в уровень,
     * а не в меню.
     *
     * @param onlyLevel если задан — возобновлять только партию этого
     *   уровня. Нужно меню: «играть» обязан продолжать ровно тот уровень,
     *   который игрок бросил, а не чужой чекпоинт из истории.
     */
    private fun resumeCheckpoint(onlyLevel: Int? = null): Boolean {
        val s = prefs.getString("ckpt", null) ?: return false
        val c = parseCkpt(s) ?: run {
            /* Битая строка — не повод показывать игроку сломанную доску
               и не повод пытаться снова на каждом запуске. */
            dropCheckpoint()
            return false
        }
        if (c.level < 1) {
            dropCheckpoint()
            return false
        }
        if (onlyLevel != null && c.level != onlyLevel) return false
        /* Забег по чекпоинту не возобновляется (см. saveCheckpoint),
           поэтому сохранение со ступенью — мусор от прошлой версии. */
        if (c.endlessStage > 0) {
            dropCheckpoint()
            return false
        }
        val lvl = c.level
        val d = Difficulty.of(c.difficulty)
        /* Записанные цель и ходы — тоже, иначе totalMoves (знаменатель для
           звёзд) приедет из плана по текущему ползунку, а не из той партии,
           которую сохраняли. Сама цель всё равно перезапишется из чекпоинта. */
        val plan = withSavedGoal(lvl, LevelGen.cached(lvl, d))
        val g = Game(lvl, sfx, fx, plan)
        if (!g.applyState(s)) {
            dropCheckpoint()
            return false
        }
        ckpt = c
        g.onCheckpoint = { saveCheckpoint(g) }
        game = g
        fx.reset()
        inGame = true
        selR = -1
        selC = -1
        scoreDisp = g.score.toFloat()
        lastScore = g.score
        progDisp = if (g.target > 0) (g.score.toFloat() / g.target).coerceIn(0f, 1f) else 0f
        resultT = 0f
        resultShown = false
        resultSaved = false
        pendingSwap = null
        /* Ползунок сложности НЕ трогаем: он про следующий уровень, а
           сложность возобновлённой партии уже сидит в её плане. Раньше здесь
           стояло `difficulty = d`, и это молча переставляло ползунок после
           каждого запуска: игрок выбирал «легче» в меню, закрывал приложение,
           а при возврате ползунок сам прыгал на сложность старой партии —
           и переигрыш любого уровня шёл уже с другой целью. */
        if (lvl > unlocked) {
            unlocked = lvl
            save()
        }
        return true
    }

    /**
     * Записать чекпоинт. Зовётся на каждом «поле успокоилось», при выходе
     * в меню и в onPause.
     *
     * Марафон сюда не пишется: сида забега в сохранении нет, восстановить
     * его нечем, а записанный как кампания он при следующем запуске
     * превращался в обычный уровень с доской забега. Чекпоинт кампании при
     * этом НЕ трогаем — игрок вернётся в свою партию.
     *
     * Пустая строка от saveState значит не только «партия кончена»: поле
     * может быть в середине каскада, и тогда логическое состояние ещё
     * «врёт». В этом случае последний удачный чекпоинт обязан остаться —
     * раньше он стирался, и выход в меню во время анимации отнимал уровень.
     */
    private fun saveCheckpoint(g: Game) {
        if (g.endless != null) return
        val s = g.saveState()
        if (s.isEmpty()) {
            if (g.finished || g.won) dropCheckpoint()
            return
        }
        prefs.edit().putString("ckpt", s).apply()
        ckpt = parseCkpt(s)
    }

    /** Убрать чекпоинт: возобновлять нечего. */
    private fun dropCheckpoint() {
        prefs.edit().remove("ckpt").apply()
        ckpt = null
    }

    /**
     * Вход в уровень из меню. Если партия этого уровня уже начата, она
     * продолжается с чекпоинта: выход в меню не должен отнимать ходы и
     * очки — заново уровень начинается только по кнопке «рестарт», а она
     * зовёт startLevel напрямую.
     */
    private fun enterLevel(n: Int) {
        val lvl = n.coerceAtLeast(1)
        if (resumable(lvl) != null && resumeCheckpoint(lvl)) return
        startLevel(lvl)
    }

    /**
     * Чекпоинт, который меню обязано ПРОДОЛЖИТЬ при входе в уровень [n].
     *
     * Фронтир играется с ползунка сложности. Если игрок ползунок сдвинул,
     * он просит другую цель, и старая партия к ней не относится: начинаем
     * заново — ровно так, как было до появления продолжения. Карточка в
     * этот момент уже показывает новые цифры, поэтому сюрприза нет.
     * Уровни истории ползунок не читают (у них своя записанная сложность),
     * так что там продолжение верно всегда.
     */
    private fun resumable(n: Int): Ckpt? {
        val c = ckpt ?: return null
        if (c.level != n) return null
        if (n == unlocked && c.difficulty != difficulty.delta) return null
        return c
    }

    fun backToMenu(): Boolean {
        if (!inGame) return false
        toMenu()
        return true
    }

    private fun toMenu() {
        game?.let { saveCheckpoint(it) }
        inGame = false
        game = null
        pendingSwap = null
        fx.reset()
        relayout()
        ctx.updates.onMenu()
    }

    /**
     * Что делать при запуске: если есть чекпоинт — сразу в уровень,
     * иначе — в меню. Меню остаётся доступным по стрелке «назад».
     */
    fun resumeOrStart() {
        if (!resumeCheckpoint()) {
            inGame = false
            game = null
            relayout()
        }
    }

    private fun onLevelWon(n: Int, stars: Int) {
        val key = "stars_$n"
        val best = prefs.getInt(key, 0)
        val e = prefs.edit()
        if (stars > best) e.putInt(key, stars)
        /* Параметры уровня записываем ЧИСЛАМИ, а не «сложностью».
           Сложность — это формула (доля от эталона × поправка на ходы),
           и любая правка баланса переписала бы задним числом уже
           пройденные уровни. А цель и ходы — ровно то, что игрок видел
           на экране; их и храним, и подставляем при переигрыше.
           Пишем только при ПЕРВОЙ победе: переигрыш не должен менять
           «как было». Значения берём из плана партии, а не из ползунка —
           ползунок к этому моменту уже может стоять на другой сложности. */
        val played = game?.plan
        if (played != null && !prefs.contains("goal_$n")) {
            e.putInt("goal_$n", played.target)
            e.putInt("moves_$n", played.moves)
            /* Сложность — только метка (для чекпоинта и для фолбэка на
               старых сохранениях); числа выше главнее. */
            e.putInt("diff_$n", played.difficulty.delta)
        }
        e.apply()
        if (n + 1 > unlocked) {
            unlocked = n + 1
            save()
            /* Открылся новый уровень — считаем его заранее, пока игрок
               смотрит на карточку победы. К моменту нажатия «ДАЛЬШЕ»
               он уже готов, и перехода без паузы. */
            warmLevels(force = true)
        }
    }

    /**
     * Сложность, с которой уровень прошли впервые. Нужна только как
     * метка в чекпоинте и как фолбэк, когда записанных чисел ещё нет
     * (уровень пройден до появления правила).
     */
    private fun diffOf(n: Int): Difficulty =
        Difficulty.of(prefs.getInt("diff_$n", difficulty.delta))

    /**
     * План уровня с записанными целью и ходами.
     *
     * Доска от сложности не зависит (LevelGen.boardFor — один сид на
     * уровень), поэтому меняются только два числа: сколько ходов дать
     * и сколько нужно набрать. Всё остальное в плане (expected/greedy/
     * random) нужно только аудиту и в партии не читается.
     */
    private fun withSavedGoal(lvl: Int, base: LevelPlan): LevelPlan {
        val goal = prefs.getInt("goal_$lvl", -1)
        if (goal <= 0) return base
        val moves = prefs.getInt("moves_$lvl", base.moves)
        if (goal == base.target && moves == base.moves) return base
        return LevelPlan(
            level = base.level,
            board = base.board,
            moves = moves,
            target = goal,
            expected = base.expected,
            greedy = base.greedy,
            random = base.random,
            difficulty = base.difficulty,
        )
    }

    private fun starsOf(n: Int): Int = prefs.getInt("stars_$n", 0)

    // ------------------------------------------------------------- отрисовка

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(C.PAPER)
        if (inGame) drawGame(canvas) else drawMenu(canvas)
    }

    private fun drawGame(canvas: Canvas) {
        val g = game ?: return

        drawTopBar(canvas, g)
        drawStats(canvas, g)
        drawBoardGroup(canvas, g)
        drawHint(canvas, g)

        if (fx.flash > 0.01f) {
            /* Цвет вспышки — отдельный токен, а не C.PAPER: в тёмной теме
               бумага тёмная, и «вспышка» цветом бумаги не вспыхивала, а
               гасила экран. */
            fill.color = C.FLASH
            fill.alpha = (fx.flash * 255f).toInt().coerceIn(0, 255)
            canvas.drawRect(0f, 0f, W, H, fill)
            fill.alpha = 255
        }

        if (g.phase == Phase.WIN || g.phase == Phase.LOSE) {
            /* У марафона своя карточка: «ПРОЙДЕН» и звёзды тут не имеют
               смысла — забег не выигран и не проигран, он закончился. */
            if (g.endless != null) drawEndlessResult(canvas, g) else drawResult(canvas, g)
        }
    }

    // --------------------------------------------------------------- шапка

    private fun drawTopBar(canvas: Canvas, g: Game) {
        strokeRound.color = C.INK
        strokeRound.strokeWidth = dp(2.2f)
        strokeRound.strokeCap = Paint.Cap.ROUND

        // назад
        strokeRound.style = Paint.Style.STROKE
        canvas.drawRect(backRect, strokeRound.apply { strokeWidth = dp(2.5f) })
        canvas.save()
        canvas.translate(backRect.left + dp(10f), backRect.top + dp(10f))
        canvas.scale(dp(20f) / 24f, dp(20f) / 24f)
        strokeRound.strokeWidth = dp(2.2f) / (dp(20f) / 24f)
        canvas.drawPath(iconBack, strokeRound)
        canvas.restore()

        // рестарт
        canvas.drawRect(restartRect, strokeRound.apply { strokeWidth = dp(2.5f) })
        canvas.save()
        canvas.translate(restartRect.left + dp(10f), restartRect.top + dp(10f))
        canvas.scale(dp(20f) / 24f, dp(20f) / 24f)
        strokeRound.strokeWidth = dp(2.2f) / (dp(20f) / 24f)
        canvas.drawPath(iconRestart, strokeRound)
        canvas.restore()

        // уровень / этап марафона
        val cy = topbarTop + topbarH / 2f
        val p1 = tp(dp(11f), C.INK, 500, true, 0.22f, Paint.Align.LEFT)
        val p2 = tp(dp(11f), C.INK, 700, true, 0.22f, Paint.Align.LEFT)
        val run = g.endless
        val s1 = str(if (run != null) R.string.marathon_stage else R.string.level) + " "
        val s2 = if (run != null) run.stage.toString() else g.level.toString()
        val w1 = p1.measureText(s1)
        val w2 = p2.measureText(s2)
        val x0 = W / 2f - (w1 + w2) / 2f
        val scale = min(1f, (restartRect.left - backRect.right - dp(12f)) / (w1 + w2))
        canvas.save()
        canvas.scale(scale, scale, W / 2f, cy)
        text(canvas, s1, x0, cy, p1)
        text(canvas, s2, x0 + w1, cy, p2)
        canvas.restore()
    }

    // --------------------------------------------------------------- счётчики

    private fun drawStats(canvas: Canvas, g: Game) {
        val padX = dp(18f)
        val labelCy = statsTop + dp(8f)
        val valCy = statsTop + dp(30f)
        val lp = tp(dp(10f), C.INK, 700, false, 0.16f, Paint.Align.LEFT)
        lp.alpha = 140
        val vp = tp(dp(25f), C.INK, 700, true, 0f, Paint.Align.LEFT)

        text(canvas, str(R.string.moves), padX, labelCy, lp)
        text(canvas, g.movesLeft.toString(), padX, valCy, vp)

        lp.alpha = 140
        val cp = tp(dp(10f), C.INK, 700, false, 0.16f, Paint.Align.CENTER)
        cp.alpha = 140
        text(canvas, str(R.string.score), W / 2f, labelCy, cp)
        val scorePx = scoreDisp.toInt()
        drawNum(canvas, scorePx, W / 2f, valCy, vp, Paint.Align.CENTER, scorePulse)

        val rp = tp(dp(10f), C.INK, 700, false, 0.16f, Paint.Align.RIGHT)
        rp.alpha = 140
        /* В марафоне третья колонка — рекорд, а не цель: цели-числа в этом
           режиме нет, есть растущий порог ступени (его показывает полоса
           прогресса). Рекорд показываем как max(рекорд, текущий счёт) —
           это честно: как только счёт его обогнал, он и ЕСТЬ рекорд. */
        if (g.endless != null) {
            text(canvas, str(R.string.best), W - padX, labelCy, rp)
            val best = max(endlessBest, g.score)
            drawNum(canvas, best, W - padX, valCy, vp, Paint.Align.RIGHT, 0f)
        } else {
            text(canvas, str(R.string.goal), W - padX, labelCy, rp)
            drawNum(canvas, g.target, W - padX, valCy, vp, Paint.Align.RIGHT, 0f)
        }
        lp.alpha = 255
        cp.alpha = 255
        rp.alpha = 255
    }

    /** Число с узким пробелом между разрядами. */
    private fun drawNum(canvas: Canvas, n: Int, anchor: Float, cy: Float, p: Paint, align: Paint.Align, pulse: Float) {
        val s = fmt(n)
        val saved = p.textSize
        val units = s.length - s.count { it == ' ' } * 0.58f
        val maxWidth = (W - 2f * padX) / 3f - dp(4f)
        p.textSize = saved * min(1f + pulse * 0.10f, maxWidth / (units * p.measureText("0")))
        val cw = p.measureText("0")
        val total = units * cw
        var x = when (align) {
            Paint.Align.RIGHT -> anchor - total
            Paint.Align.CENTER -> anchor - total / 2f
            else -> anchor
        }
        val base = baselineFor(p, cy)
        for (ch in s) {
            if (ch == ' ') { x += cw * 0.42f; continue }
            canvas.drawText(digitGlyphs[ch - '0'], x, base, p)
            x += cw
        }
        p.textSize = saved
    }

    private fun fmt(n: Int): String {
        val s = n.toString()
        if (s.length <= 3) return s
        val sb = StringBuilder()
        var c = 0
        for (i in s.indices.reversed()) {
            sb.append(s[i])
            c++
            if (c % 3 == 0 && i != 0) sb.append(' ')
        }
        return sb.reverse().toString()
    }

    private fun drawProgress(canvas: Canvas, g: Game) {
        val padX = dp(18f)
        val r = progressRect
        r.set(padX, progTop, W - padX, progTop + progH)
        fill.color = C.INK
        canvas.drawRect(r, fill)
        val inner = progressInnerRect
        inner.set(r.left + border, r.top + border, r.right - border, r.bottom - border)
        if (inner.width() <= 0f) return
        fill.color = C.PAPER
        canvas.drawRect(inner, fill)
        val w = inner.width() * progDisp.coerceIn(0f, 1f)
        if (w > 0.5f) {
            fill.color = C.INK
            canvas.drawRect(inner.left, inner.top, inner.left + w, inner.bottom, fill)
        }
        if (progDisp >= 0.999f) {
            fill.color = C.ACCENT
            canvas.drawRect(inner.left, inner.top, inner.right, inner.bottom, fill)
        }
    }

    /**
     * Значок спецфишки. Рисуется поверх обычной фишки, потому что их
     * на поле единицы и кэшировать их незачем.
     *
     * Заряженная — две стрелки в стороны удара: сразу видно, что она
     * снесёт целиком ряд или столбец, а не соседей.
     * Алмаз — ромб поверх фишки: он не похож ни на одну из шести форм,
     * поэтому не путается с обычной фишкой, и его видно издалека.
     */
    private fun drawSpecialMark(canvas: Canvas, t: VTile, cx: Float, cy: Float, sx: Float, sy: Float) {
        val r = cell * 0.5f
        canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(sx, sy)

        if (t.power == 1) {
            /* Двуглавая стрелка ОДНИМ контуром. Раньше это были два
               отдельных треугольника, и их бумажные обводки наезжали
               друг на друга — вместо стрелок получалась белая полоса
               поперёк фишки. Единый контур обводится один раз. */
            val horiz = t.powerDir == 0
            fun px(a: Float, b: Float) = if (horiz) a * r else b * r
            fun py(a: Float, b: Float) = if (horiz) b * r else a * r

            markPath.reset()
            markPath.moveTo(px(-1.00f, 0f), py(-1.00f, 0f))
            markPath.lineTo(px(-0.60f, -0.32f), py(-0.60f, -0.32f))
            markPath.lineTo(px(-0.60f, -0.11f), py(-0.60f, -0.11f))
            markPath.lineTo(px(0.60f, -0.11f), py(0.60f, -0.11f))
            markPath.lineTo(px(0.60f, -0.32f), py(0.60f, -0.32f))
            markPath.lineTo(px(1.00f, 0f), py(1.00f, 0f))
            markPath.lineTo(px(0.60f, 0.32f), py(0.60f, 0.32f))
            markPath.lineTo(px(0.60f, 0.11f), py(0.60f, 0.11f))
            markPath.lineTo(px(-0.60f, 0.11f), py(-0.60f, 0.11f))
            markPath.lineTo(px(-0.60f, 0.32f), py(-0.60f, 0.32f))
            markPath.close()

            stroke.color = C.PAPER
            stroke.strokeWidth = cell * 0.16f
            stroke.strokeJoin = Paint.Join.ROUND
            stroke.style = Paint.Style.STROKE
            canvas.drawPath(markPath, stroke)
            fill.color = C.INK
            canvas.drawPath(markPath, fill)
        } else if (t.power == 3) {
            /* Бомба — восьмилучевая вспышка: единственная фишка, которая
               рвёт не линию и не цвет, а площадь, поэтому и знак другой. */
            val bigR = r * 0.92f
            val smallR = r * 0.38f
            markPath.reset()
            for (i in 0 until 16) {
                val rad = if (i % 2 == 0) bigR else smallR
                val a = -Math.PI / 2 + i * Math.PI / 8
                val x = (rad * Math.cos(a)).toFloat()
                val y = (rad * Math.sin(a)).toFloat()
                if (i == 0) markPath.moveTo(x, y) else markPath.lineTo(x, y)
            }
            markPath.close()
            stroke.color = C.PAPER
            stroke.strokeWidth = cell * 0.14f
            stroke.strokeJoin = Paint.Join.MITER
            stroke.style = Paint.Style.STROKE
            canvas.drawPath(markPath, stroke)
            fill.color = C.INK
            canvas.drawPath(markPath, fill)
            // бумажный центр — иначе вспышка сливается в чёрное пятно
            fill.color = C.PAPER
            canvas.drawCircle(0f, 0f, r * 0.22f, fill)
        } else {
            val d = r * 0.88f
            markPath.reset()
            markPath.moveTo(0f, -d)
            markPath.lineTo(d, 0f)
            markPath.lineTo(0f, d)
            markPath.lineTo(-d, 0f)
            markPath.close()
            // сперва бумажная подложка — она перекрывает фишку под алмазом
            fill.color = C.PAPER
            canvas.drawPath(markPath, fill)
            fill.color = C.TILE[t.type]
            canvas.drawPath(markPath, fill)
            stroke.color = C.INK
            stroke.strokeWidth = cell * 0.075f
            stroke.strokeJoin = Paint.Join.MITER
            stroke.style = Paint.Style.STROKE
            canvas.drawPath(markPath, stroke)

            // блик — маленький ромб в верхней четверти
            markPath2.reset()
            val e = d * 0.34f
            markPath2.moveTo(0f, -d * 0.56f)
            markPath2.lineTo(e, -d * 0.20f)
            markPath2.lineTo(0f, d * 0.16f)
            markPath2.lineTo(-e, -d * 0.20f)
            markPath2.close()
            fill.color = C.PAPER
            fill.alpha = 200
            canvas.drawPath(markPath2, fill)
            fill.alpha = 255
        }

        // вспышка появления: короткое кольцо вокруг новой спецфишки
        if (t.charge > 0.01f) {
            stroke.color = C.INK
            stroke.strokeWidth = cell * 0.06f
            stroke.style = Paint.Style.STROKE
            stroke.alpha = (t.charge * 220f).toInt().coerceIn(0, 255)
            canvas.drawCircle(0f, 0f, r * (0.7f + 0.45f * (1f - t.charge)), stroke)
            stroke.alpha = 255
        }

        canvas.restore()
    }

    private fun pxOf(u: Float) = boardX + (u - 0.5f) * step + cell * 0.5f

    private fun pyOf(v: Float) = boardY + (v - 0.5f) * step + cell * 0.5f

    /* Угловая скорость «дыхания» тени: один цикл за 5 с (2π/5).
       Держим её полем, а не выражением в кадре: период хочется видеть
       одним числом, и в onDraw остаётся только умножение на time. */
    private val breathW = 2f * Math.PI.toFloat() / 5f

    private fun drawBoardGroup(canvas: Canvas, g: Game) {
        val cx = boardX + boardW / 2f
        val cy = boardY + boardW / 2f
        canvas.save()
        canvas.translate(cx, cy)
        val z = 1f + fx.zoomPunch
        canvas.scale(z, z)
        canvas.translate(-cx, -cy)

        /* Тень рамки — единственное, что можно двигать, не мешая искать
           ходы: фишки, boardX/boardY, step и cell остаются на месте,
           иначе поехал бы cellAt() и сломался бы ввод. Поэтому «дыхание»
           живёт только в смещении тени: ±0.8 dp (доли процента от поля,
           на глаз это не сдвиг, а ощущение, что мир живой).
           Только IDLE, пока партия жива, и только при «ДВИЖЕНИЕ · ПОЛНОЕ»:
           в SWAP/BUMP/CLEAR/FALL у поля своя анимация, а на карточке
           результата лишнее шевеление отвлекало бы от цифр. */
        val breath = if (g.phase == Phase.IDLE && !g.finished && !Juice.reduceMotion) {
            dp(0.8f) * sin(time * breathW)
        } else {
            0f
        }
        val sh = shadowOff + breath
        fill.color = C.SHADOW
        canvas.drawRect(bx + sh, by + sh, bx + frameW + sh, by + frameW + sh, fill)
        // фон рамки
        fill.color = C.PAPER2
        canvas.drawRect(bx, by, bx + frameW, by + frameW, fill)
        // рамка
        val hb = border / 2f
        stroke.color = C.INK
        stroke.strokeWidth = border
        stroke.style = Paint.Style.STROKE
        canvas.drawRect(bx + hb, by + hb, bx + frameW - hb, by + frameW - hb, stroke)

        // подсветка выбранной клетки
        if (selR >= 0 && g.phase == Phase.IDLE) {
            val l = boardX + selC * step
            val t = boardY + selR * step
            stroke.color = C.INK
            stroke.strokeWidth = dp(3f)
            canvas.drawRect(l + dp(2f), t + dp(2f), l + cell - dp(2f), t + cell - dp(2f), stroke)
        }

        // рамки вокруг подсказанных фишек — чтобы было видно, куда именно свайпать
        if (g.hintA >= 0 && g.phase == Phase.IDLE) {
            /* Пульс рамки — движение, поэтому при «ДВИЖЕНИЕ · МЕНЬШЕ» он
               выключается, как и пульс размера ниже. Раньше флаг проверял
               только размер, и рамка продолжала мигать. */
            val k = if (Juice.reduceMotion) 0.5f else 0.55f + 0.45f * sin(time * 5.5f)
            stroke.color = C.INK
            stroke.strokeWidth = dp(2.5f)
            stroke.alpha = (110 + 100 * k).toInt().coerceIn(0, 255)
            /* Не создаём intArray на каждый кадр подсказки. Это всего две
               клетки, поэтому два прохода дешевле, чем короткоживущий
               массив в горячем цикле отрисовки. */
            var hintIndex = 0
            while (hintIndex < 2) {
                val idx = if (hintIndex == 0) g.hintA else g.hintB
                val r0 = idx / N
                val c0 = idx % N
                val l = boardX + c0 * step
                val t = boardY + r0 * step
                canvas.drawRect(l, t, l + cell, t + cell, stroke)
                hintIndex++
            }
            stroke.alpha = 255
        }

        // фишки
        val hintPulse = if (g.hintA >= 0 && !Juice.reduceMotion) {
            1f + 0.085f * sin(time * 5.5f)
        } else {
            1f
        }
        tiles.ensure(cell, tileShadow)
        /* Клип по внутреннему краю рамки: новые фишки появляются над полем
           и падают вниз — без клипа они висят в воздухе над рамкой. */
        canvas.save()
        canvas.clipRect(
            bx + border, by + border,
            bx + frameW - border, by + frameW - border,
        )
        /* Два прохода: сначала ВСЕ тени, потом ВСЕ тела.
           Если рисовать «тень + тело» по одной фишке, то тень падающей
           фишки ложится поверх тела соседней — получаются чёрные куски,
           выгрызенные из фигуры. Ровно так же работает drop-shadow в CSS:
           тени не перекрывают фигуры. */
        for (i in 0 until N * N) {
            val t = g.cells[i] ?: continue
            if (t.alpha <= 0.02f) continue
            updateTileScale(t, g, hintPulse)
            tiles.drawShadow(
                canvas, t.type, pxOf(t.x + 0.5f), pyOf(t.y + 0.5f),
                tileScaleX, tileScaleY, t.rot, (t.alpha * 255f).toInt(),
            )
        }
        for (i in 0 until N * N) {
            val t = g.cells[i] ?: continue
            if (t.alpha <= 0.02f) continue
            updateTileScale(t, g, hintPulse)
            tiles.drawBody(
                canvas, t.type, pxOf(t.x + 0.5f), pyOf(t.y + 0.5f),
                tileScaleX, tileScaleY, t.rot, (t.alpha * 255f).toInt(),
            )
        }
        /* Значки спецфишек рисуем поверх тел, отдельным проходом:
           их на поле единицы, поэтому кэшировать незачем, а порядок
           наложения получается правильный. */
        for (i in 0 until N * N) {
            val t = g.cells[i] ?: continue
            if (!t.isSpecial || t.alpha <= 0.02f) continue
            updateTileScale(t, g, hintPulse)
            drawSpecialMark(
                canvas, t, pxOf(t.x + 0.5f), pyOf(t.y + 0.5f), tileScaleX, tileScaleY,
            )
        }
        canvas.restore()

        /* Эффекты не должны вылетать за рамку: частицы, кольца и цифры
           рисуем только внутри неё. Клип по внутреннему краю рамки, а не по
           сетке — иначе обрежется тень крайних фишек. */
        canvas.save()
        canvas.clipRect(
            bx + border, by + border,
            bx + frameW - border, by + frameW - border,
        )
        drawFx(canvas)
        canvas.restore()

        canvas.restore()
    }

    private fun updateTileScale(t: VTile, g: Game, hintPulse: Float) {
        var sx = t.sx
        var sy = t.sy
        if (t.row == selR && t.col == selC) {
            sx *= 0.87f
            sy *= 0.87f
        }
        val idx = t.row * N + t.col
        if (idx == g.hintA || idx == g.hintB) {
            sx *= hintPulse
            sy *= hintPulse
        }
        if (t.born < 1f) {
            val b = Ease.outBack(t.born.coerceIn(0f, 1f))
            sx *= b
            sy *= b
        }
        tileScaleX = sx
        tileScaleY = sy
    }

    private fun drawFx(canvas: Canvas) {
        // кольца
        for (r in fx.rings) {
            if (!r.alive) continue
            val u = 1f - r.life / r.max
            val rad = (0.12f + (r.to - 0.12f) * Ease.outCubic(u)) * step
            stroke.color = C.INK
            stroke.strokeWidth = r.width * cell * (1f - u * 0.7f)
            stroke.alpha = ((1f - u) * 190f).toInt().coerceIn(0, 255)
            canvas.drawCircle(pxOf(r.x), pyOf(r.y), rad, stroke)
            stroke.alpha = 255
        }

        // частицы
        for (p in fx.particles) {
            if (!p.alive) continue
            val u = p.life / p.max
            val a = (u * u * 255f).toInt().coerceIn(0, 255)
            if (a <= 3) continue
            val sz = p.size * cell * (0.55f + 0.45f * u)
            val x = pxOf(p.x)
            val y = pyOf(p.y)
            fill.color = p.color
            fill.alpha = a
            when (p.shape) {
                0 -> {
                    canvas.save()
                    canvas.translate(x, y)
                    canvas.rotate(p.rot * 57.29578f)
                    canvas.drawRect(-sz / 2f, -sz / 2f, sz / 2f, sz / 2f, fill)
                    canvas.restore()
                }
                1 -> {
                    canvas.save()
                    canvas.translate(x, y)
                    canvas.rotate(p.rot * 57.29578f)
                    val path = Art.paths[0]
                    canvas.scale(sz / 100f, sz / 100f)
                    canvas.translate(-50f, -50f)
                    canvas.drawPath(path, fill)
                    canvas.restore()
                }
                else -> canvas.drawCircle(x, y, sz / 2f, fill)
            }
            fill.alpha = 255
        }

        // всплывающие цифры и штампы
        for (p in fx.popups) {
            if (!p.alive) continue
            val u = 1f - p.life / p.max
            val sizePx = p.size * cell
            if (p.kind == 0) {
                val rise = Ease.outCubic(min(1f, u * 1.6f)) * 1.35f
                val a = if (u < 0.12f) (u / 0.12f) else (1f - Ease.smoothstep(0.55f, 1f, u))
                val pp = tp(sizePx, C.INK, 800, false, 0f, Paint.Align.CENTER)
                pp.alpha = (a * 255f).toInt().coerceIn(0, 255)
                // базовая линия, а не центр: текст растёт вверх на ascent
                val topLimit = by + border + dp(4f) - pp.fontMetrics.ascent
                val yy = max(pyOf(p.y) - rise * step, topLimit)
                /* Обводка — только у попапов, которым она явно заказана
                   (переход ступени): цифры очков летят над уже расчищенным
                   местом, и обводка там превращается в грязь. */
                if (p.halo) {
                    val halo = tp(sizePx, C.PAPER, 800, false, 0f, Paint.Align.CENTER)
                    halo.style = Paint.Style.STROKE
                    halo.strokeWidth = dp(6f)
                    halo.strokeJoin = Paint.Join.ROUND
                    halo.alpha = pp.alpha
                    canvas.drawText(p.text, pxOf(p.x), yy, halo)
                    halo.alpha = 255
                }
                canvas.drawText(p.text, pxOf(p.x), yy, pp)
                pp.alpha = 255
            } else {
                val pop = if (u < 0.28f) Ease.outBack(u / 0.28f) else 1f
                val a = if (u < 0.55f) 1f else (1f - (u - 0.55f) / 0.45f)
                val pp = tp(sizePx, C.INK, 800, false, 0.02f, Paint.Align.CENTER)
                pp.alpha = (a * 255f).toInt().coerceIn(0, 255)
                val half = min(boardW / 2f, pp.measureText(p.text) * 0.56f + dp(5f))
                val xx = pxOf(p.x).coerceIn(boardX + half, boardX + boardW - half)
                val yy = max(pyOf(p.y) - (1f - pop) * cell * 0.25f, by + border + dp(4f) - pp.fontMetrics.ascent)
                canvas.save()
                canvas.translate(xx, yy)
                canvas.scale(pop, pop)
                /* Бумажная обводка под буквами: штамп комбо ложится поверх
                   поля, и без «выбивки» он сливается с фишками под ним. */
                val halo = tp(sizePx, C.PAPER, 800, false, 0.02f, Paint.Align.CENTER)
                halo.style = Paint.Style.STROKE
                halo.strokeWidth = dp(7f)
                halo.strokeJoin = Paint.Join.ROUND
                halo.alpha = pp.alpha
                canvas.drawText(p.text, 0f, 0f, halo)
                halo.alpha = 255
                val sh = dp(3f)
                val sp = tp(sizePx, C.SHADOW, 800, false, 0.02f, Paint.Align.CENTER)
                sp.alpha = pp.alpha
                canvas.drawText(p.text, sh, sh, sp)
                pp.alpha = (a * 255f).toInt().coerceIn(0, 255)
                canvas.drawText(p.text, 0f, 0f, pp)
                canvas.restore()
                pp.alpha = 255
            }
        }
    }

    private fun drawHint(canvas: Canvas, g: Game) {
        if (g.phase != Phase.IDLE) return
        val hint = g.hintA >= 0
        val p = tp(dp(10.5f), if (hint) C.INK else C.SOFT, 600, false, 0.18f, Paint.Align.CENTER)
        fitted(canvas, str(if (hint) R.string.hint else R.string.swipe), W / 2f, hintTop, p, W - 2 * padX)
    }

    // ------------------------------------------------------------- результат

    private fun drawResult(canvas: Canvas, g: Game) {
        val t = min(1f, resultT / 0.42f)
        if (t <= 0f) return
        fill.color = C.SHADOW
        fill.alpha = (t * 90f).toInt().coerceIn(0, 90)
        canvas.drawRect(0f, 0f, W, H, fill)
        fill.alpha = 255

        val win = g.won
        val cw = min(dp(322f), W - dp(40f))
        val ch = dp(if (win) 330f else 300f)
        val cx = W / 2f
        val cy = H / 2f
        val s = Ease.outBack(t.coerceIn(0f, 1f))
        canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(0.78f + 0.22f * s, 0.78f + 0.22f * s)
        val card = RectF(-cw / 2f, -ch / 2f, cw / 2f, ch / 2f)

        fill.color = C.SHADOW
        canvas.drawRect(card.left + shadowOff, card.top + shadowOff, card.right + shadowOff, card.bottom + shadowOff, fill)
        fill.color = C.PAPER
        canvas.drawRect(card, fill)
        stroke.color = C.INK
        stroke.strokeWidth = dp(2.5f)
        stroke.style = Paint.Style.STROKE
        canvas.drawRect(card, stroke)

        val label = tp(dp(11f), C.SOFT, 700, true, 0.22f, Paint.Align.CENTER)
        text(canvas, "${str(R.string.level)} ${g.level}", 0f, card.top + dp(32f), label)

        val title = str(if (win) R.string.cleared else R.string.out_of_moves)
        val ts = if (win) dp(36f) else dp(24f)
        val tp1 = tp(ts, C.INK, 800, false, if (win) -0.03f else -0.01f, Paint.Align.CENTER)
        fitted(canvas, title, 0f, card.top + dp(78f), tp1, cw - dp(24f))

        if (win) {
            drawStars(canvas, g.stars, 0f, card.top + dp(122f))
            val sub = tp(dp(11f), C.SOFT, 500, false, 0.14f, Paint.Align.CENTER)
            val spare = g.movesLeft
            val subText = if (spare > 0) resources.getString(R.string.moves_left, spare) else str(R.string.just_in_time)
            text(canvas, subText, 0f, card.top + dp(160f), sub)

            val big = tp(dp(44f), C.INK, 700, true, -0.04f, Paint.Align.LEFT)
            drawNumCentered(canvas, g.score, 0f, card.top + dp(212f), big)
            // насколько обогнали цель — приятно, но без давления
            val over = g.score - g.target
            if (over > 0) {
                val op = tp(dp(12f), C.SOFT, 600, true, 0.10f, Paint.Align.CENTER)
                text(canvas, resources.getString(R.string.over_goal, fmt(over)), 0f, card.top + dp(246f), op)
            }
        } else {
            val sub = tp(dp(11f), C.SOFT, 500, false, 0.14f, Paint.Align.CENTER)
            fitted(canvas, resources.getString(R.string.final_score, fmt(g.score), fmt(g.target)), 0f, card.top + dp(118f), sub, cw - dp(24f))

            val gap = g.target - g.score
            val big = tp(dp(38f), C.INK, 700, true, -0.04f, Paint.Align.CENTER)
            text(canvas, "−${fmt(gap)}", 0f, card.top + dp(168f), big)

            /* Один конкретный совет вместо утешения. Врать про «почти
               получилось» нельзя: near-miss как приём — это уже механика
               игровых автоматов, а нам нужна честная обратная связь. */
            val tip = tp(dp(10.5f), C.SOFT, 500, false, 0.06f, Paint.Align.CENTER)
            fitted(canvas, lossTip(g), 0f, card.top + dp(206f), tip, cw - dp(24f))
        }

        // кнопка
        val bw = cw - dp(48f)
        val br = RectF(-bw / 2f, card.bottom - dp(74f), bw / 2f, card.bottom - dp(18f))
        resultBtn.set(br)
        resultBtn.offset(cx, cy)
        fill.color = C.INK
        canvas.drawRect(br, fill)
        val bp = tp(dp(15f), C.PAPER, 600, false, 0.22f, Paint.Align.CENTER)
        text(canvas, str(if (win) R.string.next else R.string.retry), 0f, br.centerY(), bp)

        canvas.restore()
    }

    /**
     * Карточка конца забега в «МАРАФОНЕ». Отдельная от [drawResult]:
     * у кампании на карточке звёзды и «ПРОЙДЕН», у забега — только счёт,
     * рекорд и ступень. Смешивать их в одной функции значило бы городить
     * флаги внутри ветки победы кампании.
     *
     * Порядок важен: рекорд сохраняем ровно один раз за забег (иначе
     * confetti и фанфара запускались бы каждый кадр), и только когда
     * карточка уже показана.
     */
    private fun drawEndlessResult(canvas: Canvas, g: Game) {
        val t = min(1f, resultT / 0.42f)
        if (t <= 0f) return
        fill.color = C.SHADOW
        fill.alpha = (t * 90f).toInt().coerceIn(0, 90)
        canvas.drawRect(0f, 0f, W, H, fill)
        fill.alpha = 255

        val run = g.endless ?: return

        // The score is already saved by update(), even if no frame gets drawn.
        if (resultShown && !endlessSaved) {
            endlessSaved = true
            if (endlessNewRecord) {
                /* Через Juice, как победа кампании: до правки здесь стояли
                   fx.confetti() по умолчанию (260 частиц) и sfx.win() мимо
                   Juice, то есть тот же смысл звучал в 5–6 раз громче, чем
                   победа уровня, и не проходил через гейт пиков. */
                val f = Juice.forRecord()
                fx.confetti(f.particlesPerTile)
                if (f.flashAlpha > 0f) fx.flash(f.flashAlpha)
                if (f.zoom > 0f) fx.zoom(f.zoom)
                if (f.ringScale > 0f) fx.ring(3.5f, 3.5f, 1.7f * f.ringScale)
                sfx.win()
                sfx.buzzPattern(Juice.winPatternMs(), Juice.winPatternAmps())
            } else {
                /* Забег кончился, но не рекорд — тихий выдох, без фанфар
                   и без «почти получилось». */
                sfx.lose()
                val f = Juice.forLose()
                if (f.hapticMs > 0L) sfx.buzz(f.hapticMs, f.hapticAmp)
            }
        }
        val record = endlessNewRecord

        val cw = min(dp(322f), W - dp(40f))
        val ch = dp(330f)
        val cx = W / 2f
        val cy = H / 2f
        val s = Ease.outBack(t.coerceIn(0f, 1f))
        canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(0.78f + 0.22f * s, 0.78f + 0.22f * s)
        val card = RectF(-cw / 2f, -ch / 2f, cw / 2f, ch / 2f)

        fill.color = C.SHADOW
        canvas.drawRect(card.left + shadowOff, card.top + shadowOff, card.right + shadowOff, card.bottom + shadowOff, fill)
        fill.color = C.PAPER
        canvas.drawRect(card, fill)
        stroke.color = C.INK
        stroke.strokeWidth = dp(2.5f)
        stroke.style = Paint.Style.STROKE
        canvas.drawRect(card, stroke)

        val label = tp(dp(11f), C.SOFT, 700, true, 0.22f, Paint.Align.CENTER)
        text(canvas, str(R.string.marathon), 0f, card.top + dp(32f), label)

        val title = str(if (record) R.string.new_record else R.string.run_over)
        val ts = if (record) dp(30f) else dp(24f)
        val tp1 = tp(ts, C.INK, 800, false, if (record) -0.03f else -0.01f, Paint.Align.CENTER)
        fitted(canvas, title, 0f, card.top + dp(78f), tp1, cw - dp(24f))

        // финальный счёт — главное число карточки
        val big = tp(dp(44f), C.INK, 700, true, -0.04f, Paint.Align.LEFT)
        drawNumCentered(canvas, g.score, 0f, card.top + dp(140f), big)

        val row = tp(dp(11f), C.SOFT, 600, true, 0.12f, Paint.Align.CENTER)
        text(canvas, "${str(R.string.best)} · ${fmt(endlessBest)}", 0f, card.top + dp(186f), row)

        /* Ступень — отдельной строкой и крупнее рекорда: это то, что игрок
           заработал в этом забеге, рекорд же может быть чужим (прошлым). */
        val stageP = tp(dp(16f), C.INK, 700, false, 0.16f, Paint.Align.CENTER)
        text(canvas, "${str(R.string.stage)} ${run.stage}", 0f, card.top + dp(222f), stageP)

        // кнопка
        val bw = cw - dp(48f)
        val br = RectF(-bw / 2f, card.bottom - dp(74f), bw / 2f, card.bottom - dp(18f))
        resultBtn.set(br)
        resultBtn.offset(cx, cy)
        fill.color = C.INK
        canvas.drawRect(br, fill)
        val bp = tp(dp(15f), C.PAPER, 600, false, 0.22f, Paint.Align.CENTER)
        text(canvas, str(R.string.retry), 0f, br.centerY(), bp)

        canvas.restore()
    }

    /** Три звезды: закрашенные — заработанные, контурные — нет. */    private fun drawStars(canvas: Canvas, stars: Int, cx: Float, cy: Float) {
        val r = dp(15f)
        val stepX = dp(42f)
        val start = cx - stepX
        // сначала все тени, потом все звёзды — иначе тень следующей
        // звезды ложится поверх предыдущей
        for (i in 0 until 3) {
            if (i >= stars) continue
            val x = start + i * stepX
            canvas.save()
            canvas.translate(dp(2f), dp(2f))
            fill.color = C.SHADOW
            canvas.drawPath(starPath(x, cy, r), fill)
            canvas.restore()
        }
        for (i in 0 until 3) {
            val x = start + i * stepX
            val got = i < stars
            val path = starPath(x, cy, r)
            if (got) {
                fill.color = C.ACCENT
                canvas.drawPath(path, fill)
            } else {
                stroke.color = C.SOFT
                stroke.strokeWidth = dp(2f)
                stroke.alpha = 120
                canvas.drawPath(path, stroke)
                stroke.alpha = 255
            }
        }
    }

    private fun starPath(cx: Float, cy: Float, r: Float): Path {
        val p = starPathBuffer
        p.reset()
        for (i in 0 until 10) {
            val rad = if (i % 2 == 0) r else r * 0.42f
            val a = -Math.PI / 2 + i * Math.PI / 5
            val x = cx + (rad * Math.cos(a)).toFloat()
            val y = cy + (rad * Math.sin(a)).toFloat()
            if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
        }
        p.close()
        return p
    }

    /** Совет по проигрышу — по фактическому разрыву, без «почти». */
    private fun lossTip(g: Game): String {
        val gap = g.target - g.score
        val perMove = if (g.totalMoves > 0) g.target / g.totalMoves else 0
        return when {
            gap <= perMove -> str(R.string.tip_close)
            gap <= perMove * 3 -> str(R.string.tip_chain)
            else -> str(R.string.tip_long)
        }
    }

    private var resultSaved = false

    private fun drawNumCentered(canvas: Canvas, n: Int, x: Float, cy: Float, p: Paint) {
        val s = fmt(n)
        val cw = p.measureText("0")
        val spaceW = cw * 0.42f
        var total = 0f
        for (ch in s) total += if (ch == ' ') spaceW else cw
        var xx = x - total / 2f
        val base = baselineFor(p, cy)
        for (ch in s) {
            if (ch == ' ') { xx += spaceW; continue }
            canvas.drawText(digitGlyphs[ch - '0'], xx, base, p)
            xx += cw
        }
    }

    // ------------------------------------------------------------------ меню

    private fun drawMenu(canvas: Canvas) {
        val padX = dp(18f)
        val bp = tp(brandSize, C.INK, 800, false, -0.045f, Paint.Align.LEFT)
        canvas.drawText(str(R.string.brand_1), padX, brandY, bp)
        canvas.drawText(str(R.string.brand_2), padX, brandY2, bp)
        val last = str(R.string.brand_3)
        bp.textSize *= min(1f, (languageRect.left - padX - dp(6f)) / bp.measureText(last))
        canvas.drawText(last, padX, brandY3, bp)
        bp.textSize = brandSize
        menuButton(canvas, languageRect, R.string.language, false)
        val available = ctx.updates.available
        menuButton(canvas, updateRect, if (available) R.string.update_available else R.string.updates, available)

        val tag = tp(dp(10f), C.SOFT, 600, false, 0.12f, Paint.Align.LEFT)
        fitted(canvas, str(R.string.tagline), padX, taglineY, tag, W - 2 * padX)

        drawDifficultySlider(canvas)
        drawHistory(canvas)

        /* Карточка следующего уровня — она же кнопка «играть». */
        val nc = nextCardRect
        /* Сдвинутый прямоугольник под карточкой — не тень, а второй слой
           бумаги (был PAPER4 и им остаётся): в обеих темах он должен быть
           «листом под листом», а не затемнением. Настоящие тени рисуются
           токеном C.SHADOW. */
        fill.color = C.PAPER4
        canvas.drawRect(nc.left + shadowOff, nc.top + shadowOff, nc.right + shadowOff, nc.bottom + shadowOff, fill)
        fill.color = C.INK
        canvas.drawRect(nc, fill)

        val lab = tp(dp(9.5f), C.PAPER, 600, true, 0.22f, Paint.Align.LEFT)
        lab.alpha = 150
        /* Начатая партия фронтира превращает карточку в «продолжить»:
           иначе игрок жмёт «играть», ожидая новый уровень, и попадает
           в старую партию без объяснений. */
        val resume = resumable(unlocked)
        text(
            canvas,
            str(if (resume != null) R.string.resume_level else R.string.next_level),
            nc.left + dp(20f), nc.top + dp(24f), lab,
        )
        lab.alpha = 255

        val numP = tp(dp(30f), C.PAPER, 700, true, -0.02f, Paint.Align.LEFT)
        text(canvas, "$unlocked", nc.left + dp(20f), nc.top + dp(62f), numP)

        val plan = nextPlan
        val meta = tp(dp(10.5f), C.PAPER, 500, true, 0.10f, Paint.Align.RIGHT)
        meta.alpha = 190
        /* У начатой партии цифры берём из неё самой: план следующего уровня
           к этому моменту может быть уже пересчитан по другому ползунку. */
        val metaText = when {
            resume != null -> "${moves(resume.movesLeft)} · ${fmt(resume.score)} / ${fmt(resume.target)}"
            plan == null -> "…"
            else -> "${moves(plan.moves)} · ${fmt(plan.target)}"
        }
        fitted(canvas, metaText, nc.right - dp(52f), nc.top + dp(62f), meta,
            (nc.width() - dp(80f) - numP.measureText("$unlocked")).coerceAtLeast(dp(60f)))
        meta.alpha = 255

        // надпись «играть» — кнопка должна читаться как кнопка
        val goP = tp(dp(13f), C.PAPER, 700, false, 0.24f, Paint.Align.LEFT)
        goP.alpha = 220
        text(canvas, str(if (resume != null) R.string.resume else R.string.play), nc.left + dp(20f), nc.bottom - dp(18f), goP)
        goP.alpha = 255

        // стрелка
        strokeRound.color = C.PAPER
        strokeRound.strokeWidth = dp(2.4f)
        strokeRound.style = Paint.Style.STROKE
        canvas.save()
        canvas.translate(nc.right - dp(30f) - dp(8f), nc.centerY() - dp(8f))
        canvas.scale(-dp(16f) / 24f, dp(16f) / 24f)
        canvas.translate(-24f, 0f)
        strokeRound.strokeWidth = dp(2.4f) / (dp(16f) / 24f)
        canvas.drawPath(iconBack, strokeRound)
        canvas.restore()

        /* Марафон — отдельный режим, поэтому отдельной рамкой, а не
           второй заливкой рядом с основным действием. */
        val mr = marathonRect
        fill.color = C.PAPER3
        canvas.drawRect(mr, fill)
        stroke.color = C.INK
        stroke.strokeWidth = border
        stroke.style = Paint.Style.STROKE
        canvas.drawRect(mr, stroke)
        val mp = tp(dp(13f), C.INK, 700, false, 0.20f, Paint.Align.LEFT)
        text(canvas, str(R.string.marathon), mr.left + dp(20f), mr.centerY(), mp)
        val msub = tp(dp(9.5f), C.SOFT, 500, true, 0.14f, Paint.Align.RIGHT)
        text(canvas, str(R.string.endless), mr.right - dp(20f), mr.centerY(), msub)

        drawThemeSlider(canvas)

        toggle(canvas, soundRect, R.string.sound, sfx.soundOn)
        toggle(canvas, musicRect, R.string.music, sfx.musicOn)
        toggle(canvas, vibeRect, R.string.vibration, sfx.vibeOn)
        toggle(canvas, motionRect, R.string.motion, !Juice.reduceMotion)
    }

    private fun menuButton(canvas: Canvas, rect: RectF, label: Int, accent: Boolean) {
        fill.color = if (accent) C.ACCENT else C.PAPER3
        canvas.drawRect(rect, fill)
        stroke.color = C.INK
        stroke.strokeWidth = dp(1.5f)
        canvas.drawRect(rect, stroke)
        val p = tp(dp(10f), if (accent) Color.BLACK else C.INK, 700, true, 0.06f, Paint.Align.CENTER)
        fitted(canvas, str(label), rect.centerX(), rect.centerY(), p, rect.width() - dp(12f))
    }

    private fun toggle(canvas: Canvas, rect: RectF, label: Int, on: Boolean) {
        val state = if (label == R.string.motion) {
            if (on) R.string.full else R.string.reduced
        } else if (on) R.string.on else R.string.off
        val p = tp(dp(10f), C.INK, 700, true, 0.06f, Paint.Align.CENTER)
        val sub = tp(dp(9.5f), if (on) C.INK else C.SOFT, 400, true, 0.08f, Paint.Align.CENTER)
        fitted(canvas, str(label), rect.centerX(), footY - dp(6f), p, rect.width() - dp(4f))
        text(canvas, str(state), rect.centerX(), footY + dp(8f), sub)
    }

    /**
     * Слайдер сложности. Ползунок едет между тремя остановками, и чем
     * выше сложность, тем «злее» он выглядит: на «сложнее» ползунок
     * становится акцентным, вокруг появляются искры, а сама плашка
     * подрагивает. Это не косметика ради косметики — так положение
     * читается боковым зрением, не вчитываясь в подпись.
     */
    private fun drawDifficultySlider(canvas: Canvas) {
        val tr = diffTrackRect
        val seg = tr.width() / 3f

        val dl = tp(dp(10f), C.SOFT, 600, true, 0.20f, Paint.Align.LEFT)
        text(canvas, str(R.string.difficulty), padX, tr.top - dp(10f), dl)

        // дорожка
        fill.color = C.PAPER3
        canvas.drawRect(tr, fill)
        stroke.color = C.INK
        stroke.strokeWidth = border
        stroke.style = Paint.Style.STROKE
        canvas.drawRect(tr, stroke)

        // засечки между остановками
        for (i in 1 until 3) {
            val x = tr.left + i * seg
            fill.color = C.SOFT
            fill.alpha = 60
            canvas.drawRect(x - dp(0.5f), tr.top + dp(6f), x + dp(0.5f), tr.bottom - dp(6f), fill)
            fill.alpha = 255
        }

        /* Ползунок. Позиция сглажена (diffKnobX), поэтому переключение —
           это движение, а не телепорт: глаз успевает за ним следить. */
        val target = tr.left + seg * (difficulty.ordinal + 0.5f)
        if (diffKnobX < 0f) diffKnobX = target
        val kx = diffKnobX
        val pop = 1f + 0.10f * diffAnim
        val kw = seg * 0.9f * pop
        val kh = (tr.height() - dp(8f)) * pop
        val hard = difficulty == Difficulty.HARDER
        val knob = RectF(kx - kw / 2f, tr.centerY() - kh / 2f, kx + kw / 2f, tr.centerY() + kh / 2f)

        // тень ползунка
        fill.color = C.SHADOW
        canvas.drawRect(knob.left + dp(3f), knob.top + dp(3f), knob.right + dp(3f), knob.bottom + dp(3f), fill)
        fill.color = if (hard) C.ACCENT else C.INK
        canvas.drawRect(knob, fill)

        /* «Злость» ползунка: на «сложнее» по краям торчат искры. */
        if (hard) {
            val spike = dp(5f) * (0.7f + 0.3f * diffAnim)
            fill.color = C.ACCENT
            for (k in 0 until 3) {
                val sx = knob.left + dp(6f) + k * dp(7f)
                markPath.reset()
                markPath.moveTo(sx, knob.top)
                markPath.lineTo(sx + dp(3f), knob.top - spike)
                markPath.lineTo(sx + dp(6f), knob.top)
                markPath.close()
                canvas.drawPath(markPath, fill)
            }
        }

        // кольцо-отклик на переключение
        if (diffAnim > 0.01f) {
            stroke.color = if (hard) C.ACCENT else C.INK
            stroke.strokeWidth = dp(2f)
            stroke.style = Paint.Style.STROKE
            stroke.alpha = (diffAnim * 200f).toInt().coerceIn(0, 255)
            val rr = kw * (0.5f + 0.45f * (1f - diffAnim))
            canvas.drawRoundRect(
                RectF(kx - rr, tr.centerY() - rr * 0.55f, kx + rr, tr.centerY() + rr * 0.55f),
                dp(4f), dp(4f), stroke,
            )
            stroke.alpha = 255
        }

        /* Подписи рисуем ПОСЛЕ ползунка: иначе выбранная оказывается
           под ним и не читается. Выбранная — бумажная, чтобы контраст
           был и на чёрной заливке, и на акцентной. */
        for (i in 0 until 3) {
            val d = Difficulty.entries[i]
            val sel = d == difficulty
            val p = tp(
                dp(11f),
                if (sel && hard) Color.BLACK else if (sel) C.PAPER else C.INK,
                if (sel) 700 else 500,
                true, 0.10f, Paint.Align.CENTER,
            )
            text(canvas, str(d.label), tr.left + seg * (i + 0.5f), tr.centerY(), p)
        }
    }

    /**
     * Вертикальный ползунок темы: сверху светлая, посередине «как в
     * системе», снизу тёмная. Тянуть вниз = темнее.
     *
     * Подписи стоят слева от засечек, а не под ними: плашка узкая и
     * вертикальная, поэтому текст в ней живёт в левой колонке, а жёлоб
     * с бегунком — в правой. Названия нужны именно словами: без них
     * «середина» не читается как «система», а это главное состояние
     * по умолчанию.
     */
    private fun drawThemeSlider(canvas: Canvas) {
        val r = themeSliderRect
        if (r.width() <= 0f || r.height() <= 0f) return

        fill.color = C.PAPER3
        canvas.drawRect(r, fill)
        stroke.color = C.INK
        stroke.strokeWidth = dp(1.5f)
        stroke.style = Paint.Style.STROKE
        canvas.drawRect(r, stroke)

        /* Жёлоб прижат к правому краю плашки: слева от него колонка
           подписей. Так бегунок не наезжает на текст при любом шрифте. */
        val cx = r.right - dp(16f)
        val kw = dp(20f)
        val labelRight = cx - kw / 2f - dp(5f)

        /* Заголовок — над колонкой подписей, а не над жёлобом: по центру
           плашки он оказался бы между двумя разными колонками и читался
           бы как подпись к бегунку. */
        val lp = tp(dp(7.5f), C.SOFT, 700, true, 0.10f, Paint.Align.RIGHT)
        text(canvas, str(R.string.theme), labelRight, r.top + dp(12f), lp)

        val top = themeTrackTop()
        val bot = themeTrackBottom()
        if (bot <= top) return

        // жёлоб
        strokeRound.color = C.INK
        strokeRound.alpha = 60
        strokeRound.strokeWidth = dp(2f)
        canvas.drawLine(cx, top, cx, bot, strokeRound)
        strokeRound.alpha = 255

        val ky = top + (bot - top) * themeKnobT
        val kh = dp(13f)

        /* Пройденная часть жёлоба — сплошная. Она и показывает «насколько
           темнее», и не даёт бегунку потеряться: без неё на тёмной бумаге
           видно только плашку, а куда она едет — нет. */
        strokeRound.color = C.INK
        strokeRound.alpha = 170
        strokeRound.strokeWidth = dp(2f)
        if (ky > top) canvas.drawLine(cx, top, cx, ky, strokeRound)
        strokeRound.alpha = 255

        /* Три засечки и три подписи. Активная — акцентом и чернилами,
           остальные — приглушённо: состояние должно читаться сразу. */
        val active = stopOfMode(themeMode)
        val labels = themeLabels
        /* Кегль подписей — от высоты плашки: на 74dp три строки по 7.5dp
           ещё не сталкиваются, но запас нужен. */
        val labelSize = min(dp(7.5f), (bot - top) * 0.16f).coerceAtLeast(dp(6f))
        for (i in 0 until 3) {
            val y = top + (bot - top) * (i / 2f)
            val on = i == active
            strokeRound.color = if (on) C.ACCENT else C.SOFT
            strokeRound.alpha = if (on) 255 else 140
            strokeRound.strokeWidth = dp(if (on) 2.5f else 1.2f)
            val w = dp(13f)
            canvas.drawLine(cx - w, y, cx + w, y, strokeRound)
            strokeRound.alpha = 255

            val p = tp(
                labelSize,
                if (on) C.INK else C.SOFT,
                if (on) 700 else 500,
                true, 0.02f, Paint.Align.RIGHT,
            )
            p.alpha = if (on) 255 else 165
            text(canvas, labels[i], labelRight, y, p)
            p.alpha = 255
        }

        // бегунок
        fill.color = C.INK
        canvas.drawRoundRect(
            RectF(cx - kw / 2f, ky - kh / 2f, cx + kw / 2f, ky + kh / 2f),
            dp(3f), dp(3f), fill,
        )
        // светлая риска внутри: бегунок читается и на тёмной бумаге
        fill.color = C.PAPER
        canvas.drawRoundRect(
            RectF(cx - dp(4f), ky - dp(1f), cx + dp(4f), ky + dp(1f)),
            dp(1f), dp(1f), fill,
        )
    }

    /** История: строки-уровни, листается и по нажатию открывает уровень. */
    private fun drawHistory(canvas: Canvas) {
        val hl = tp(dp(10f), C.SOFT, 600, true, 0.20f, Paint.Align.LEFT)
        text(canvas, str(if (unlocked == 1) R.string.rules else R.string.history), padX, historyLabelY, hl)
        if (unlocked == 1) {
            // Two lines per rule, alongside (not underneath) the theme control.
            val rowH = min(dp(42f), (historyBottom - historyTop) / rules.size)
            val width = themeSliderRect.left - padX - dp(8f)
            val key = tp(dp(10f), C.INK, 700, true, 0.08f)
            val value = tp(dp(10.5f), C.INK, 500, false, 0.02f)
            for ((i, rule) in rules.withIndex()) {
                val y = historyTop + rowH * (i + 0.5f)
                text(canvas, rule.first, padX, y - dp(6f), key)
                fitted(canvas, rule.second, padX, y + dp(6f), value, width)
            }
            return
        }

        val top = historyTop
        val bot = historyBottom
        if (bot <= top) return

        canvas.save()
        canvas.clipRect(0f, top, W, bot)
        val numP = tp(dp(13f), C.INK, 700, true, 0f, Paint.Align.LEFT)
        val arrowP = tp(dp(9f), C.SOFT, 500, true, 0.10f, Paint.Align.RIGHT)
        /* Правый край строки — левее ползунка темы: иначе звёзды и стрелка
           верхних строк уезжали бы под него. */
        val right = if (themeSliderRect.width() > 0f) themeSliderRect.left - dp(8f) else W - padX
        val first = (historyScroll / historyRowH).toInt()
        val last = min(unlocked - 2, ((historyScroll + bot - top) / historyRowH).toInt())
        for (i in first..last) {
            val y = top + i * historyRowH - historyScroll
            val n = i + 1
            val cy = y + historyRowH / 2f
            text(canvas, "$n", padX, cy, numP)

            // три точки: заработанные звёзды, без отдельной валюты
            val got = starsOf(n)
            val dot = dp(3.2f)
            val gapD = dp(10f)
            val dx0 = right - dp(58f) - 2f * gapD
            for (k in 0 until 3) {
                val dx = dx0 + k * gapD
                if (k < got) {
                    fill.color = C.ACCENT
                    canvas.drawCircle(dx, cy, dot, fill)
                } else {
                    stroke.color = C.SOFT
                    stroke.strokeWidth = dp(1.2f)
                    stroke.alpha = 110
                    canvas.drawCircle(dx, cy, dot, stroke)
                    stroke.alpha = 255
                }
            }
            text(canvas, "→", right, cy, arrowP)

            fill.color = C.SOFT
            fill.alpha = 40
            canvas.drawRect(padX, y + historyRowH - dp(0.5f), right, y + historyRowH, fill)
            fill.alpha = 255
        }
        canvas.restore()

        // индикатор прокрутки — только когда листать реально есть что
        if (historyMaxScroll > 1f) {
            val h = bot - top
            val frac = h / (h + historyMaxScroll)
            val barH = max(dp(18f), h * frac)
            val t = if (historyMaxScroll > 0f) historyScroll / historyMaxScroll else 0f
            val by = top + (h - barH) * t
            fill.color = C.INK
            fill.alpha = 60
            canvas.drawRoundRect(
                RectF(W - padX + dp(2f), by, W - padX + dp(5f), by + barH),
                dp(2f), dp(2f), fill,
            )
            fill.alpha = 255
        }
    }
}
