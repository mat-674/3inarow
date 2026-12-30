package ru.boboba.ryad

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * Звук синтезируется на месте — ни одного аудиофайла в APK.
 * Один AudioTrack в режиме потока, свой мини-микшер: 32 голоса,
 * огибающая + скользящая частота. Этого хватает на все эффекты.
 *
 * ЧТО ИСПРАВЛЕНО В АУДИТЕ (подробности — FeelReport.kt):
 *  1. Щелчки на границах. Огибающая обрывалась на ненулевом уровне
 *     (exp(-decay) = 0.015..0.05), а у шумовых голосов не было атаки —
 *     получался широкополосный «клик» на старте и «поп» на конце. Теперь у
 *     каждого голоса есть атака 1.5 мс и спад в ноль за последние 3 мс,
 *     поэтому сигнал начинается и кончается нулём при любой огибающей.
 *  2. Шум был скоррелирован: все голоса читали один и тот же буфер с одного
 *     и того же индекса, поэтому два шумовых слоя складывались в +6 дБ
 *     ровно и звучали как один громкий. Теперь у каждого голоса свой
 *     оффсет в буфер и свой коэффициент фильтра.
 *  3. Не было приоритета голосов: когда 32 голоса заняты (большой каскад),
 *     новый запрос просто выбрасывался — включая win() и blast(). Теперь у
 *     запроса есть приоритет, и тихий фоновый голос уступает место
 *     важному; равный или более важный не вытесняется никогда.
 *  4. Двойная вибрация: blast() и cascade() жужжали сами, а Game тут же
 *     вызывал buzz() из Juice. Теперь тактильный канал у события один —
 *     Juice; Sfx вибрирует только там, где Juice не участвует (win, lose,
 *     whoosh, ui).
 *  5. «Много одинакового в одном кадре»: land() вызывался на каждую
 *     приземлившуюся фишку, и десяток одинаковых 700 Гц голосов с одинаковой
 *     фазой складывались в один щелчок с перегрузкой лимитера. Теперь у
 *     land()/drop() есть троттлинг и рандомизация тона.
 *  6. lose() был ниже 350 Гц, то есть на телефонном динамике тише любого
 *     другого события, — «проигрыш» звучал как тишина. Поднят в слышимую
 *     полосу, но остался тихим и мягким (это выдох, а не наказание).
 *  7. Согласованность с визуалом: у голоса есть свой gain, а у микшера —
 *     duck(). Раньше гейт пика (Juice.claimPeakScale) приглушал только
 *     картинку, и удар получался «видно слабо, слышно как обычно».
 *  8. Задержка: поток поднимает себе THREAD_PRIORITY_URGENT_AUDIO изнутри
 *     себя же, а буфер трека ужимается до двух burst после создания.
 *     Частота 48 кГц и PERFORMANCE_MODE_LOW_LATENCY были и раньше, но без
 *     приоритета и с буфером из getMinBufferSize часть выигрыша съедалась.
 */
/** Запрос на голос: всё уже в сэмплах, чтобы миксер не считал ничего лишнего. */
internal class Req(
    val delay: Int, val len: Int, val f0: Float, val f1: Float,
    val amp: Float, val decay: Float, val wave: Int, val prio: Int,
    /**
     * Индивидуальный gain голоса, 0..1.
     *
     * Зачем отдельно от [amp]: amp — это громкость звука по дизайну (её
     * трогать нельзя, иначе поедет вся выстроенная лестница эффектов), а
     * gain — множитель конкретного события, который приходит извне. Когда
     * пиковый эффект отклонён гейтом (Juice.claimPeakScale возвращает 0.45),
     * сейчас приглушается только картинка — кольцо, вспышка, зум. Без этой
     * ручки звук идёт на полную, и событие распадается на два разных:
     * «видно слабо, слышно как обычно». Глаз и ухо должны получить один и
     * тот же масштаб.
     */
    val gain: Float,
)

/**
 * Чистая математика синтеза, вынесенная из [Sfx] отдельным объектом.
 *
 * Зачем отдельно: [Sfx] тянет android.media/AudioTrack и на JVM не
 * запускается, поэтому ни проверить огибающие, ни измерить пики было
 * нельзя — «на слух» такой код не аудируется. Здесь нет ни одного
 * android-вызова, значит тот же самый код, который звучит в игре, можно
 * прогнать в обычном JVM-тесте и посмотреть на сэмплы.
 *
 * Соглашение: всё в Float -1..1, суммирование в общий буфер, ограничитель
 * и перевод в PCM — здесь же, чтобы тест мерил ровно то, что уходит в трек.
 */
internal object Synth {

    /**
     * 48000, а не 44100. По чек-листу Android (developer.android.com/games/sdk/
     * oboe/low-latency-audio) 44100 Гц на AAudio-пути даёт round-trip 160 мс
     * против 20 мс на 48000 — то есть звук перестаёт быть частью события и
     * читается как отдельное, запаздывающее явление. 48 кГц — нативная
     * частота почти всех современных телефонов, поэтому ещё и не требует
     * ресемплинга.
     */
    const val SR = 48000
    const val BLOCK = 256

    /**
     * Атака 1.5 мс и спад 3 мс: ноль на границах — нет щелчка.
     * Считаются от частоты, чтобы смена SR не сломала огибающую.
     */
    const val ATTACK_N = SR * 3 / 2000   // 1.5 мс
    const val RELEASE_N = SR * 3 / 1000  // 3 мс

    class Voice {
        var delay = 0
        var pos = 0
        var len = 1
        var f0 = 440f
        var f1 = 440f
        var amp = 0.2f
        /**
         * Множитель события поверх амплитуды. Живёт в голосе, а не в
         * буфере: голос может продолжать звучать, когда приходит новый
         * запрос, и гейт одного события не должен глушить соседние.
         */
        var gain = 1f
        var decay = 5f
        var wave = 0
        var phase = 0.0
        var lp = 0f
        var prio = 1
        var noiseOff = 0
        var active = false
        /**
         * Плавный подъём в начале (в сэмплах): 0 — мгновенная атака как у
         * эффектов, ~12000 (250 мс) — «свирель» подложки, чтобы аккорд
         * входил волной, а не щипком. У музыки своя, у эффектов 0.
         */
        var swell = 0
    }

    val noise = FloatArray(16384) { (Math.random() * 2 - 1).toFloat() }
    private var noiseSeed = 0

    fun prepare(v: Voice, r: Req) {
        v.active = true
        v.delay = r.delay
        v.pos = 0
        v.len = r.len
        v.f0 = r.f0
        v.f1 = r.f1
        v.amp = r.amp
        v.gain = r.gain
        v.decay = r.decay
        v.wave = r.wave
        v.prio = r.prio
        v.phase = 0.0
        v.lp = 0f
        v.swell = 0
        noiseSeed = (noiseSeed * 1103515245 + 12345) and 0x7fffffff
        v.noiseOff = noiseSeed % (noise.size - 4096)
    }

    /** Добавляет один голос в буфер `out` (накопление, не перезапись). */
    fun render(v: Voice, out: FloatArray) {
        var i = 0
        val n = out.size
        while (i < n) {
            if (!v.active) return
            if (v.delay > 0) {
                v.delay--
                i++
                continue
            }
            if (v.pos >= v.len) {
                v.active = false
                return
            }
            val u = v.pos.toFloat() / v.len
            val f = v.f0 * (v.f1 / v.f0).pow(u)
            v.phase += 2.0 * PI * f / SR
            if (v.phase > 2.0 * PI) v.phase -= 2.0 * PI

            val s: Float = when (v.wave) {
                0 -> sin(v.phase).toFloat()
                1 -> {
                    /* Мягкая перегрузка: tanh-подобная, а не «срез в кирпич».
                       Прежний вариант (x*2.4).coerceIn(-1,1) — жёсткий клип,
                       то есть намеренное искажение. */
                    val x = sin(v.phase).toFloat() * 1.6f
                    val x2 = x * x
                    (x * (27f + x2) / (27f + 9f * x2)).coerceIn(-1f, 1f) * 0.72f
                }
                2 -> {
                    val idx = (v.noiseOff + v.pos * 3 + v.pos / 8192) and (noise.size - 1)
                    val raw = noise[idx]
                    v.lp += (raw - v.lp) * 0.32f
                    v.lp
                }
                else -> sin(v.phase).toFloat()
            }
            val env = exp(-v.decay * u) * (1f - u * 0.10f)
            /* Огибающая нулевая на обоих краях — иначе клик на старте
               шумового голоса и «поп» на обрыве любого голоса. */
            val edge = min(
                1f,
                min(v.pos.toFloat() / ATTACK_N, (v.len - v.pos).toFloat() / RELEASE_N),
            )
            /* swell — плавный вход подложки (музыка): подъём за первые
               swell сэмплов, у эффектов swell = 0 и ветка выпадает в 1f
               (никакой лишней операции на каждый сэмпл обычного голоса). */
            val sw = if (v.swell > 0) min(1f, v.pos.toFloat() / v.swell) else 1f
            /* gain — множитель события поверх амплитуды: применяется здесь
               же, чтобы приглушённый звук проходил через тот же ограничитель
               и не выбивался из общей картины. */
            out[i] += s * env * v.amp * v.gain * edge * sw
            v.pos++
            i++
        }
    }

    /**
     * Запустить голос музыки в зарезервированный слот [slot] (28..31).
     * Это НЕ очередь эффектов: планировщик музыки живёт в том же потоке,
     * что и микшер, поэтому никакой синхронизации — просто забить поля.
     * [swell] — плавный вход в сэмплах (0 = как у эффектов, сразу).
     */
    fun hold(v: Voice, slot: Int, f: Float, len: Int, amp: Float, decay: Float, wave: Int, swell: Int) {
        v.active = true
        v.delay = 0
        v.pos = 0
        v.len = len
        v.f0 = f
        v.f1 = f
        v.amp = amp
        v.gain = 1f
        v.decay = decay
        v.wave = wave
        v.prio = 0
        v.phase = 0.0
        v.lp = 0f
        v.noiseOff = 0
        v.swell = swell
    }

    /**
     * Один аккорд подложки (3 ноты + тихая октава сверху) в слоты 28..31.
     * [slot] 0..3 выбирает голос MUSIC_BASE+slot. Старые голоса того же
     * слота перезапускаются заново — их release-ветка (3 мс) гасит на
     * границе без щелчка, поэтому стык аккордов не «чиркает».
     */
    fun musicChord(v: Voice, slot: Int, chord: FloatArray, len: Int) {
        val g = MUSIC_GAIN
        when (slot) {
            0 -> hold(v, slot, chord[0] * 1.00f, len, 0.020f * g, 1.8f, 0, SR * 250 / 1000)
            1 -> hold(v, slot, chord[1] * 1.00f, len, 0.018f * g, 2.0f, 0, SR * 300 / 1000)
            2 -> hold(v, slot, chord[2] * 0.95f, len, 0.018f * g, 2.0f, 0, SR * 300 / 1000)
            else -> hold(v, slot, chord[3] * 2.00f, len, 0.007f * g, 2.2f, 0, SR * 400 / 1000)
        }
    }

    /**
     * «Блёстка» — короткая тихая верхняя нота на второй половине аккорда,
     * чтобы петля не была мёртвым гулом. Свой слот (31): перезапуск поверх
     * звучащей октавы — тот же плавный стык, что у аккорда.
     */
    fun musicSparkle(v: Voice, f: Float, len: Int) {
        hold(v, 3, f, len, 0.010f * MUSIC_GAIN, 3.5f, 1, 0)
    }

    /**
     * Мягкий ограничитель с плавным коленом. Прежний вариант
     * (0.85 + (s-0.85)*0.25) ломал форму волны почти под прямым углом и на
     * громких аккордах добавлял слышимый «песок» — то есть искажение
     * ровно там, где событие должно звучать мощно.
     */
    fun limit(s: Float): Float {
        if (s > 0.7f || s < -0.7f) {
            val sign = if (s < 0f) -1f else 1f
            val a = if (s < 0f) -s else s
            val over = (a - 0.7f) / 0.3f
            val shaped = 0.7f + 0.3f * (1f - exp(-over * 1.6f)) / (1f - exp(-1.6f))
            return sign * min(shaped, 0.995f)
        }
        return s
    }

    fun toPcm(s: Float): Short = (limit(s) * 30000f).toInt().coerceIn(-32767, 32767).toShort()
}

/* ---- фоновая музыка: константы ниже живут на уровне файла, а не в
   companion у Sfx, потому что их читают и чистые Synth-хелперы (hold),
   у которых доступа к приватному companion Sfx нет. ---- */

/** Голоса 28..31 зарезервированы под музыку: startVoice их не трогает. */
private const val MUSIC_BASE = 28

/** Один аккорд — 2.4 c (115200 сэмплов на 48 кГц). */
private const val MUSIC_CHORD_MS = 2400L

/** «Блёстка» — тихая верхняя нота на второй половине аккорда. */
private const val MUSIC_SPARKLE_MS = 1300L

/** Один множитель на весь музыкальный слой: 0.55 держит его под эффектами
    (поп и каскады звучат поверх), не превращая в тишину. */
private const val MUSIC_GAIN = 0.55f

/** Петля из четырёх аккордов — C → Am → F → G, по 4 ноты: тоника, терция,
    квинта и тихая октава сверху для «воздуха». Частоты 175…1050 Гц — то,
    что телефонный динамик вообще отдаёт; ниже ~150 Гц фундамента у телефона
    нет. Это не мелодия, а мягкое полотно под игру. */
private val MUSIC_CHORDS = listOf(
    floatArrayOf(261.63f, 329.63f, 392.00f, 523.25f),   // C
    floatArrayOf(220.00f, 261.63f, 329.63f, 440.00f),   // Am
    floatArrayOf(174.61f, 220.00f, 261.63f, 349.23f),   // F
    floatArrayOf(196.00f, 246.94f, 293.66f, 392.00f),   // G
)

class Sfx(context: Context) {

    @Volatile var soundOn = true
    var vibeOn = true
    @Volatile var musicOn = true

    private val appCtx = context.applicationContext
    private val sr = Synth.SR
    private val block = Synth.BLOCK

    /** Приоритеты: фон уступает, важное не вытесняется. */
    private companion object {
        const val P_AMBIENT = 0   // land, drop, tick — можно потерять
        const val P_NORMAL = 1    // pop, swap, cascade
        const val P_IMPORTANT = 2 // blast, stageUp, promote
        const val P_CRITICAL = 3  // win, lose
    }

    private val pending = ConcurrentLinkedQueue<Req>()
    private val voices = Array(32) { Synth.Voice() }

    /* ---- фоновая музыка: своё состояние в аудиопотоке, без аллокаций ----
       Планировщик живёт в mixLoop (тот же поток, что рендерит голоса), поэтому
       никакой синхронизации с UI. Голоса 28..31 зарезервированы — startVoice
       их не трогает (у эффектов свои 28). musicPhase отсчитывается от старта
       трека: один аккорд 2.4 c, «блёстка» — тихая верхняя нота на второй
       половине каждого аккорда. */
    private var musicPhase = 0L
    private var musicChordIdx = 0
    private var musicSparkleFired = false
    private val musicChordN = (Synth.SR * MUSIC_CHORD_MS / 1000L).toInt()
    private val musicSparkleN = (Synth.SR * MUSIC_SPARKLE_MS / 1000L).toInt()

    private var track: AudioTrack? = null
    private var thread: Thread? = null

    /* Троттлинг «мелких» звуков: без него один кадр падения даёт десяток
       одинаковых голосов, которые сливаются в щелчок. */
    private var lastLandAt = 0L
    private var lastDropAt = 0L

    /* ------------------------------------------------- duck (гейт пика B5)
       Пишутся из UI-потока, читаются из аудиопотока — поэтому @Volatile.
       Блокировок здесь быть не может: подождать мьютекс в аудиопотоке значит
       не отдать вовремя блок в трек, то есть underrun и щелчок. Поэтому
       обмен — два атомарных числа: «во сколько раз приглушить» и «как быстро
       возвращаться к 1.0».
     */
    @Volatile
    private var duckTarget = 1f

    /** Прибавка множителя за один сэмпл при возврате к 1.0. */
    @Volatile
    private var duckRise = 0f

    /* Текущее значение и скорость возврата для уже принятого приглушения —
       это состояние принадлежит только аудиопотоку, поэтому не volatile:
       лишние volatile-записи на каждый блок ни к чему. */
    private var duckNow = 1f
    private var duckRiseLocal = 0f

    @Volatile
    private var running = false

    /* Идентификатор сессии аудиопотока. Один общий `running` недостаточен:
       старый поток может ещё быть внутри AudioTrack.write(), пока onResume
       уже запустил новый. Тогда старый поток увидит снова true и продолжит
       микшировать после возврата в приложение. Смена поколения гарантирует,
       что такой поток завершится на следующей проверке цикла. */
    @Volatile
    private var session = 0

    /**
     * Приглушение по чужому фокусу (звонок, музыка в другом приложении)
     * и по беззвучному режиму. Это не выключатель игрока, а уважение к
     * системе: раньше игра звучала поверх звонка.
     */
    @Volatile
    private var focusLost = false
    @Volatile private var silent = false
    private val muted get() = focusLost || silent

    private val am: AudioManager? = try {
        appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    } catch (e: Throwable) {
        null
    }

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        focusLost = when (change) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK,
            -> true
            else -> false
        }
    }

    private var focusRequest: AudioFocusRequest? = null

    private val vibrator: Vibrator? = try {
        if (Build.VERSION.SDK_INT >= 31) {
            val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            vm?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    } catch (e: Throwable) {
        null
    }

    /**
     * Умеет ли мотор менять амплитуду. На телефонах без этого вся лестница
     * 89…255 сжималась бы в «есть вибрация / нет вибрации», то есть треть
     * мультимодального отклика превращалась в булев флаг. Там, где амплитуды
     * нет, градацию держим длительностью.
     */
    private val hasAmp: Boolean = try {
        vibrator?.hasAmplitudeControl() ?: false
    } catch (e: Throwable) {
        false
    }

    /**
     * Один раз сообщить в logcat, что мотор не отдаёт вибрацию.
     *
     * Зачем: [buzz] ловит Throwable, чтобы вибрация никогда не роняла игру.
     * Но без этой ветки отсутствующее разрешение `android.permission.VIBRATE`
     * выглядело как «тактильный канал просто выключен»: звук и картинка
     * работают, мотор молчит, и в логах ни следа. Ровно так игра и прожила
     * до этой правки — единственной живой вибрацией оставался
     * View.performHapticFeedback на ползунке темы, которому разрешение
     * не требуется.
     */
    private var noVibeWarned = false

    private fun warnNoVibe(e: Throwable) {
        if (noVibeWarned) return
        noVibeWarned = true
        Log.w("RYAD", "вибрация недоступна: проверь android.permission.VIBRATE", e)
    }

    fun start() {
        if (running) return
        val id = session + 1
        session = id
        running = true
        /* Новый трек начинается с полной громкости: если прошлая сессия
           оборвалась посреди duck(), первые секунды нового запуска иначе
           были бы приглушены без всякой причины. Аудиопотока здесь ещё нет,
           поэтому сбрасывать его состояние безопасно. */
        duckTarget = 1f
        duckRise = 0f
        duckNow = 1f
        duckRiseLocal = 0f
        /* Музыка стартует с начала петли при каждом входе в приложение:
           аккорд 0, фаза 0 — предсказуемо и без «разогрева» из тишины. */
        musicPhase = 0L
        musicChordIdx = 0
        musicSparkleFired = false
        pending.clear()
        for (voice in voices) voice.active = false
        refreshSilentMode()
        requestFocus()
        try {
            val minBuf = AudioTrack.getMinBufferSize(
                sr, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
            )
            /* Буфер — минимум 4 блока: меньше даёт underrun и «заикание» на
               слабых устройствах, больше добавляет задержку отклику. */
            val bufSize = if (minBuf > 0) maxOf(minBuf, block * 2 * 4) else block * 2 * 4
            val builder = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_GAME)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sr)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setBufferSizeInBytes(bufSize)
                .setTransferMode(AudioTrack.MODE_STREAM)
            /* Низкая задержка — главная правка ощущения: без неё звук
               отстаёт от события на десятки-сотни миллисекунд и читается как
               отдельное явление, а не как часть удара. */
            builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            val t = builder.build()
            if (t.state != AudioTrack.STATE_INITIALIZED) {
                t.release()
                running = false
                return
            }
            /* Джиттер-буфер. getMinBufferSize обычно заметно больше двух
               burst, а каждый лишний burst — это ещё несколько миллисекунд
               между «увидел» и «услышал»; задержка ощущается как «звук не
               часть удара». Два burst — минимум, при котором ещё нет
               underrun'ов; ниже спускаться нельзя, и меньше одного блока
               микшера писать всё равно нечего.
               Размер burst берём у AudioManager, а НЕ у AudioTrack: метода
               getFramesPerBurst() в публичном API AudioTrack нет (есть в
               AAudio/Oboe), а PROPERTY_OUTPUT_FRAMES_PER_BUFFER — штатный
               способ узнать его из Java.
               Не все устройства это разрешают — поэтому try/catch и «не
               вышло — оставили как было»: задержка важна, но целый звук
               важнее. */
            try {
                val burst = am?.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)
                    ?.toIntOrNull() ?: 0
                /* burst <= 0 — устройство не сообщило размер порции:
                   не гадаем, иначе можно ужать буфер до одного блока
                   и получить underrun. */
                if (burst > 0) {
                    val want = maxOf(burst * 2, block)
                    val cur = t.bufferSizeInFrames
                    /* cur <= 0 — размер неизвестен; setBufferSizeInFrames
                       сам скажет «нельзя», если нельзя. */
                    if (cur <= 0 || want < cur) t.setBufferSizeInFrames(want)
                }
            } catch (_: Throwable) {
            }
            t.play()
            track = t
            val th = Thread { mixLoop(t, id) }
            th.name = "ryad-audio"
            /* Только предварительный намёк: настоящий приоритет поток
               поднимает себе сам в начале mixLoop, где это разрешено. */
            th.priority = Thread.NORM_PRIORITY + 1
            th.isDaemon = true
            thread = th
            th.start()
        } catch (e: Throwable) {
            running = false
            track = null
        }
    }

    fun stop() {
        running = false
        session++
        try {
            thread?.join(300)
        } catch (_: Throwable) {
        }
        thread = null
        try {
            track?.stop()
        } catch (_: Throwable) {
        }
        try {
            track?.release()
        } catch (_: Throwable) {
        }
        track = null
        abandonFocus()
    }

    /**
     * Перечитать системные условия: беззвучный режим / режим «не беспокоить».
     * Звать из onResume: игрок мог включить DND, пока приложение было в фоне.
     */
    fun refreshSilentMode() {
        try {
            val mode = am?.ringerMode ?: return
            silent = mode == AudioManager.RINGER_MODE_SILENT
        } catch (_: Throwable) {
        }
    }

    private fun requestFocus() {
        val a = am ?: return
        try {
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_GAME)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                .setOnAudioFocusChangeListener(focusListener)
                .build()
            focusRequest = req
            focusLost = a.requestAudioFocus(req) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        } catch (_: Throwable) {
        }
    }

    private fun abandonFocus() {
        val a = am ?: return
        try {
            focusRequest?.let { a.abandonAudioFocusRequest(it) }
        } catch (_: Throwable) {
        }
        focusRequest = null
    }

    /**
     * Временно приглушить ВЕСЬ микс: множитель [factor] (зажимается в
     * 0.05..1), плавный возврат к 1.0 за [seconds] секунд (зажимается в 0..1).
     *
     * Зачем: когда пиковый эффект отклонён гейтом (Juice.claimPeakScale -> 0.45),
     * приглушается только визуал — кольцо, вспышка, зум. Звук при этом идёт
     * на полную, и событие рассыпается: «видно слабо, слышно как обычно».
     * Удар перестаёт читаться как один удар, потому что два канала сообщают
     * разную силу. Duck возвращает им общий масштаб.
     *
     * Почему микс, а не отдельные голоса: пиковый звук — это несколько слоёв
     * (тон, шум, гармоника) плюс хвост предыдущего каскада. Приглушать
     * выборочно пришлось бы каждый вызов знать заранее, а «приглушить то,
     * что сейчас звучит» — ровно то, что нужно, и это один множитель.
     *
     * Зовётся из UI-потока, исполняется в аудиопотоке: здесь только две
     * volatile-записи — ни блокировок, ни аллокаций.
     */
    fun duck(factor: Float, seconds: Float) {
        val f = factor.coerceIn(0.05f, 1f)
        val s = seconds.coerceIn(0f, 1f)
        /* Скорость возврата считаем сразу, в UI-потоке: аудиопотоку остаётся
           прибавлять готовое число к сэмплу — одна операция на кадр.
           seconds = 0 — «вернуть сразу»: прибавка 1.0 за сэмпл. */
        duckRise = if (s <= 0f) 1f else (1f - f) / (s * sr)
        /* Порядок важен: сначала скорость, потом множитель. Второй volatile
           стор работает как release-барьер, поэтому аудиопоток, увидев новый
           множитель, гарантированно увидит и посчитанную под него скорость. */
        duckTarget = f
    }

    private fun mixLoop(t: AudioTrack, id: Int) {
        /* Приоритет поднимаем изнутри самого потока: Android разрешает
           менять приоритет только своему потоку, поэтому в start() этого
           сделать нельзя. NORM_PRIORITY+1, выставленный там, для аудио
           слишком низок — планировщик ставит миксер в очередь за обычными
           задачами, и на блоке 5.3 мс это слышно как джиттер, то есть как
           «звук иногда на полтакта позже». URGENT_AUDIO (-19) — примерно то
           же, что получает AudioFlinger; это дешевле любого NDK-пути и не
           требует ни разрешений, ни разрешения на аудио. */
        try {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO)
        } catch (_: Throwable) {
            /* Не критично: звук просто останется с обычным приоритетом. */
        }
        val out = ShortArray(block)
        val acc = FloatArray(block)
        while (running && session == id) {
            java.util.Arrays.fill(acc, 0f)

            var r = pending.poll()
            while (r != null) {
                startVoice(r)
                r = pending.poll()
            }

            /* Фоновая музыка: свои голоса 28..31, свой планировщик — ни
               аллокаций, ни блокировок, ни касаний очереди эффектов. При
               выключенном звуке/беззвучном режиме/выключенной музыке голоса
               гасятся за один блок (~5 мс), фаза аккорда при этом всё равно
               идёт — после включения музыка продолжается в том же месте
               петли, а не «прыгает» на следующий аккорд. */
            musicStep()

            for (i in voices.indices) {
                val v = voices[i]
                if (i < MUSIC_BASE && !soundOn) v.active = false
                if (v.active) Synth.render(v, acc)
            }

            /* Фокус потерян или телефон в беззвучном режиме — пишем тишину,
               но трек не останавливаем: иначе после звонка звук не вернётся
               без перезапуска. */
            val silence = muted || (!soundOn && !musicOn)

            /* Duck (B5) применяется независимо от silence: mute — это
               уважение к системе, duck — согласованность с картинкой. В
               тишине множитель всё равно продолжает восстанавливаться,
               иначе он завис бы на приглушённом уровне до следующего duck().
               Ветки разведены, чтобы в обычном (неприглушённом) случае на
               кадр не приходилось ни одной лишней операции. */
            val tgt = duckTarget
            /* Запрос принимаем всегда, даже если он не ниже текущего уровня:
               иначе повторный duck() с тем же factor остался бы висеть в поле
               и применился бы ещё раз уже после возврата к 1.0 — то есть
               приглушение «навсегда». Скорость возврата запоминаем под этот
               конкретный провал. Проверка на равенство — от гонки: если UI
               успел положить новый duck, его не затираем. */
            if (tgt < 1f) {
                duckRiseLocal = duckRise
                if (duckTarget == tgt) duckTarget = 1f
            }
            if (tgt < duckNow) {
                /* Вниз идём не мгновенно, а за длину блока (~5.3 мс):
                   ступенька gain на звучащем сэмпле — это щелчок, а 5 мс
                   как задержка приглушения не слышны. */
                var g = duckNow
                val down = (tgt - g) / block
                for (i in 0 until block) {
                    out[i] = if (silence) 0 else Synth.toPcm(acc[i] * g)
                    g += down
                }
                duckNow = g
            } else if (duckNow < 1f) {
                /* Возврат к 1.0 за seconds, тоже по сэмплам: резкий подъём
                   дал бы такую же ступеньку, только вверх. */
                var g = duckNow
                val up = duckRiseLocal
                for (i in 0 until block) {
                    out[i] = if (silence) 0 else Synth.toPcm(acc[i] * g)
                    if (g < 1f) {
                        g += up
                        if (g > 1f) g = 1f
                    }
                }
                duckNow = g
            } else {
                for (i in 0 until block) {
                    out[i] = if (silence) 0 else Synth.toPcm(acc[i])
                }
            }

            try {
                t.write(out, 0, block)
            } catch (e: Throwable) {
                break
            }
        }
    }

    /**
     * Планировщик фоновой музыки. Живёт в mixLoop — тот же поток, что
     * рендерит голоса, поэтому никакой синхронизации: просто забить поля
     * зарезервированных голосов 28..31. Аккорд живёт ровно до следующей
     * границы (len = остаток), поэтому стык «старый голос кончился — новый
     * начался» совпадает по сэмплу: release-ветка (3 мс) старого уводит в
     * ноль без щелчка, у нового атака 1.5 мс — тоже в ноль. Слышимый вход
     * (первый блок после start, возврат из mute, включение «МУЗЫКИ») ловится
     * веткой «все голоса молчат — завести аккорд прямо сейчас», иначе музыка
     * стартовала бы с задержкой в целый аккорд (2.4 c).
     */
    private fun musicStep() {
        val audible = musicOn && !muted
        val chordN = musicChordN
        val sparkleN = musicSparkleN
        val base = MUSIC_BASE

        musicPhase += block.toLong()
        /* Граница аккорда — ДО вычитания фазы: новый аккорд должен начаться
           ровно на этом блоке, а не через блок тишины (иначе на стыке слышен
           провал в 5 мс каждые 2.4 c). */
        val crossed = musicPhase >= chordN.toLong()
        if (crossed) {
            musicPhase -= chordN.toLong()
            musicChordIdx = (musicChordIdx + 1) % MUSIC_CHORDS.size
            musicSparkleFired = false
        }

        if (!audible) {
            /* Не звучим — голоса гасим за один блок (~5 мс), но фаза идёт:
               после включения музыка продолжается в том же месте петли. */
            for (i in base until voices.size) voices[i].active = false
            return
        }

        val chord = MUSIC_CHORDS[musicChordIdx]
        val len = chordN - musicPhase.toInt()
        /* «Все молчат» — аккорд кончился на границе (или петля только что
           стартовала, или вернулись из mute): завести новый прямо сейчас,
           иначе музыка начинается с тишины длиной в аккорд (2.4 c). */
        val allSilent = (base until voices.size).none { voices[it].active }
        if (crossed || allSilent) {
            for (slot in 0..3) Synth.musicChord(voices[base + slot], slot, chord, len)
        }

        /* Блёстка на второй половине аккорда — один раз за аккорд, коротким
           перезапуском слота 31 поверх звучащей октавы (стык без щелчка). */
        if (!musicSparkleFired && musicPhase >= sparkleN) {
            musicSparkleFired = true
            Synth.musicSparkle(voices[base + 3], chord[3] * 2f, musicSparkleN * 2)
        }
    }

    /**
     * Выделение голоса. Если свободных нет — вытесняем самый тихий по
     * приоритету и самый «поздний» по времени; голос равного или более
     * высокого приоритета не трогаем (лучше потерять новый фоновый звук,
     * чем оборвать победу). Голоса 28..31 зарезервированы под музыку и
     * сюда не попадают никогда — у них свой хозяин в mixLoop.
     */
    private fun startVoice(r: Req) {
        var free: Synth.Voice? = null
        for (i in 0 until MUSIC_BASE) {
            val v = voices[i]
            if (!v.active) { free = v; break }
        }
        if (free == null) {
            var victim: Synth.Voice? = null
            var worst = Int.MAX_VALUE
            for (i in 0 until MUSIC_BASE) {
                val v = voices[i]
                if (v.prio >= r.prio) continue
                // чем меньше осталось — тем дешевле оборвать
                val left = v.len - v.pos
                val score = v.prio * 1_000_000 + left
                if (score < worst) { worst = score; victim = v }
            }
            free = victim ?: return
        }
        Synth.prepare(free, r)
    }

    private fun add(
        delaySec: Float, lenSec: Float, f0: Float, f1: Float,
        amp: Float, decay: Float, wave: Int, prio: Int = P_NORMAL,
        /* Необязательный gain — в самом конце списка и с умолчанием 1.0:
           все существующие вызовы (у них и так уже 8 позиционных аргументов)
           компилируются без единой правки, а приглушение подключается
           только там, где оно действительно нужно. */
        gain: Float = 1f,
    ) {
        if (!soundOn || !running) return
        val len = (lenSec * sr).toInt().coerceAtLeast(32)
        val delay = (delaySec * sr).toInt().coerceAtLeast(0)
        /* Защита от NaN/Inf: одна такая частота — и весь микс уезжает в
           тишину до перезапуска трека. */
        if (!f0.isFinite() || !f1.isFinite() || f0 <= 0f || f1 <= 0f) return
        pending.add(
            Req(
                delay, len, f0, f1, amp.coerceIn(0f, 1f), decay.coerceIn(0.5f, 40f), wave, prio,
                /* Зажимаем как и amp: gain > 1 — это уже не приглушение, а
                   попытка перегрузить ограничитель. */
                gain.coerceIn(0f, 1f),
            ),
        )
        /* Переполнение очереди: выбрасываем самый НЕважный запрос, а не
           самый старый (иначе очередь съедала ровно те звуки, что пришли
           первыми, — то есть начало каскада). */
        if (pending.size > 40) {
            var drop: Req? = null
            for (q in pending) {
                if (drop == null || q.prio < drop.prio) drop = q
            }
            if (drop != null) pending.remove(drop)
        }
    }

    private fun nowMs(): Long = System.nanoTime() / 1_000_000L

    // ------------------------------------------------------------ эффекты

    /** Выбор фишки. Самый частый звук — самый тихий и короткий. */
    fun tick() {
        add(0f, 0.035f, 2200f, 1700f, 0.07f, 14f, 0)
    }

    fun swap() {
        add(0f, 0.055f, 900f, 1600f, 0.10f, 9f, 1)
    }

    /**
     * Отказ обмена. НАМЕРЕННО МОЛЧИТ.
     *
     * Раньше на этой ветке в Game.kt стоял bump() — низкий удар 210->95 Гц
     * амплитудой 0.30 (самый громкий после победы) плюс 22 мс вибрации 150.
     * Это ровно то, что философия игры запрещает: наказание за исследование.
     * Функция оставлена как явное «здесь тишина» — чтобы пустое место в
     * коде не выглядело забытым. См. FeelReport.kt, патч №1.
     */
    fun reject() {
        // тишина по замыслу
    }

    /**
     * Низкий нейтральный «стук» — для служебных состояний (нет ходов,
     * конец перемешивания). Это НЕ звук ошибки: ни вибрации, ни шума,
     * амплитуда вдвое ниже прежней.
     */
    fun bump() {
        add(0f, 0.13f, 300f, 150f, 0.14f, 6.5f, 0)
        add(0.004f, 0.05f, 800f, 380f, 0.05f, 12f, 2)
    }

    /**
     * Хлопок при сборе. `semitones` приходит из Juice: +2 за ступень каскада
     * до пятой, дальше +1, потолок — октава. Выше октавы на телефонном
     * динамике звук становится тонким и режущим, поэтому там держим верхнюю
     * ноту, а дальше разницу держат слои, а не высота.
     */
    fun pop(cascade: Int, type: Int, semitones: Int = 0) {
        val p = 2f.pow(semitones / 12f)
        val base = (520f + type * 26f) * p
        add(0f, 0.13f, base * 2.1f, base * 0.72f, 0.24f, 6.5f, 0)
        add(0f, 0.045f, 3400f, 2000f, 0.08f, 11f, 1)
        add(0.012f, 0.09f, base * 1.5f, base * 0.9f, 0.09f, 8f, 0)
        /* Каскад 6 и 8 — выше потолка тона: добавляем гармонический слой,
           иначе «×7» на слух неотличим от «×6». */
        if (cascade >= 6) add(0.004f, 0.10f, base * 3f, base * 1.6f, 0.05f, 9f, 0)
        if (cascade >= 8) add(0.010f, 0.12f, base * 4f, base * 2.2f, 0.04f, 8f, 0)
    }

    /**
     * Отметка шага каскада: короткий восходящий «дзынь».
     *
     * Вибрации здесь нет намеренно: тактильный канал события — Juice
     * (Game вызывает buzz() из Feedback), и раньше два источника давали
     * двойное жужжание на каждом шаге каскада.
     */
    fun cascade(n: Int) {
        val base = 660f * 1.12f.pow((n - 2).coerceIn(0, 6))
        add(0.01f, 0.09f, base, base * 1.5f, 0.12f, 9f, 0)
        add(0.06f, 0.10f, base * 1.5f, base * 2.0f, 0.10f, 9f, 0)
    }

    /** Шелест падения. Троттлинг: один звук на 40 мс, тон слегка случайный. */
    fun drop() {
        val t = nowMs()
        if (t - lastDropAt < 40L) return
        lastDropAt = t
        val detune = 0.94f + (t % 13L) / 100f
        add(0f, 0.09f, 320f * detune, 200f * detune, 0.07f, 9f, 2, P_AMBIENT)
    }

    /**
     * Приземление фишки. Зовётся на КАЖДУЮ фишку с сильным ударом, поэтому
     * без троттлинга один ход давал десяток одинаковых голосов с одинаковой
     * фазой: сумма пробивала лимитер и звучала одним щелчком. Теперь один
     * звук на 45 мс и небольшой разброс тона — «стук горсти фишек».
     */
    fun land() {
        val t = nowMs()
        if (t - lastLandAt < 45L) return
        lastLandAt = t
        val detune = 0.92f + (t % 17L) / 100f
        add(0f, 0.045f, 700f * detune, 420f * detune, 0.055f, 13f, 1, P_AMBIENT)
    }

    /**
     * Перемешивание: шумовой «взмах» по полю.
     *
     * Вибрации здесь больше нет: её даёт Juice.forShuffle, и раньше два
     * источника давали двойное жужжание на одно событие. Параметр оставлен,
     * чтобы старые вызовы компилировались и не включали вибрацию заново.
     */
    fun whoosh(withHaptic: Boolean = false) {
        add(0f, 0.22f, 500f, 1900f, 0.12f, 4.5f, 2, P_IMPORTANT)
        if (withHaptic) buzz(16, 110)
    }

    /**
     * Родилась спецфишка: заряд / алмаз / бомба.
     *
     * Этого звука не было вообще: 4 и 5 в линию — самое большое мастерское
     * достижение в игре — проходили молча, и награда читалась только по
     * картинке. Тихий двухнотный «chime»: чем реже награда, тем выше вторая
     * нота. Приоритет важен: он не должен теряться в хвосте каскада.
     */
    fun promote(kind: Int) {
        val k = kind.coerceIn(1, 3)
        val base = 740f + 60f * k
        add(0f, 0.11f, base, base * 1.01f, 0.11f, 7f, 0, P_IMPORTANT)
        add(0.055f, 0.20f, base * 1.5f, base * 1.52f, 0.12f, 5f, 0, P_IMPORTANT)
        if (k >= 2) add(0.10f, 0.22f, base * 2f, base * 2.02f, 0.08f, 5f, 0, P_IMPORTANT)
    }

    /**
     * Появилась карточка результата. Раньше её появление было бесшумным:
     * через 0.45 c после последнего звука из ниоткуда выпрыгивала плашка.
     * Короткий бумажный шелест — не пик, не фанфара.
     */
    fun cardIn() {
        add(0f, 0.09f, 1800f, 900f, 0.07f, 10f, 2)
        add(0.03f, 0.07f, 1200f, 700f, 0.05f, 12f, 2)
    }

    /**
     * Победа. Пять нот вверх + финальный аккорд.
     *
     * Вибрации здесь нет: тактильный канал события — Juice (forWin →
     * winPatternMs/Amps), и раньше оба канала срабатывали одновременно,
     * причём паттерн в Sfx был жёстко зашит и расходился с Juice.
     */
    fun win() {
        val notes = floatArrayOf(523.25f, 659.25f, 783.99f, 1046.5f, 1318.5f)
        for (i in notes.indices) {
            add(i * 0.075f, 0.28f, notes[i], notes[i], 0.13f, 4.4f, 0, P_CRITICAL)
            add(i * 0.075f, 0.14f, notes[i] * 2f, notes[i] * 2f, 0.035f, 7f, 0, P_CRITICAL)
        }
        /* Финальный аккорд C-E-G вместо одной длинной ноты: он «закрывает»
           фразу, а одиночный тон на 0.55 c звучал как «зависший» звук. */
        add(0.30f, 0.60f, 523.25f, 523.25f, 0.10f, 3.0f, 0, P_CRITICAL)
        add(0.30f, 0.60f, 659.25f, 659.25f, 0.08f, 3.0f, 0, P_CRITICAL)
        add(0.30f, 0.62f, 1046.5f, 1046.5f, 0.07f, 2.8f, 0, P_CRITICAL)
        add(0.30f, 0.30f, 261.63f, 261.63f, 0.09f, 4.5f, 0, P_CRITICAL)
    }

    /**
     * Проигрыш: две ноты вниз, «выдох».
     *
     * Вибрации здесь нет: её даёт Juice.forLose (40 мс / 110) — так же, как
     * у остальных игровых событий, чтобы тактильный канал был один.
     */
    fun lose() {
        add(0f, 0.24f, 440f, 392f, 0.14f, 4.2f, 0, P_CRITICAL)
        add(0.16f, 0.38f, 330f, 262f, 0.15f, 3.8f, 0, P_CRITICAL)
        add(0.16f, 0.38f, 165f, 131f, 0.06f, 3.8f, 0, P_CRITICAL)
    }

    fun ui() {
        add(0f, 0.04f, 1500f, 1100f, 0.08f, 12f, 0)
        buzz(10, 70)
    }

    /**
     * Переход на ступень марафона: две ноты вверх, коротко — «да-да»,
     * не фанфара. Это событие происходит несколько раз за забег, поэтому
     * полная победная последовательность тут была бы неуместна и быстро
     * надоела бы. Тон растёт с номером ступени, чтобы поздняя ступень
     * звучала заметнее ранней.
     *
     * @param extraStages сколько ступеней перескочил один каскад: на второй
     *   и далее добавляем третью ноту, иначе «+2 этапа» на слух неотличимо
     *   от «+1».
     */
    fun stageUp(stage: Int, extraStages: Int = 1) {
        val n = stage.coerceAtLeast(2)
        val base = 523.25f * 1.06f.pow((n - 2).coerceIn(0, 10))
        add(0f, 0.13f, base, base * 1.02f, 0.14f, 6f, 0, P_IMPORTANT)
        add(0.07f, 0.20f, base * 1.5f, base * 1.52f, 0.16f, 4.5f, 0, P_IMPORTANT)
        if (extraStages > 1) {
            add(0.15f, 0.22f, base * 2f, base * 2.02f, 0.11f, 4f, 0, P_IMPORTANT)
        }
    }

    /**
     * Активация спецфишки. Это редкое и заслуженное событие, поэтому
     * звук не «взрыв», а скорее удар с металлическим призвуком: шумовой
     * хлопок + быстро падающий тон. У двух и более подряд (алмаз задел
     * ещё спецфишку) добавляется второй, более высокий слой — «каскад
     * ульты», но без воя сирены.
     *
     * Вибрации здесь нет: её даёт Juice (forSpecialFire -> hapticMs/amp),
     * и раньше оба канала срабатывали одновременно.
     */
    fun blast(count: Int) {
        val n = count.coerceIn(1, 4)
        add(0f, 0.26f, 320f, 90f, 0.26f, 5.0f, 0, P_IMPORTANT)
        add(0f, 0.16f, 1600f, 300f, 0.14f, 8.0f, 2, P_IMPORTANT)
        add(0.01f, 0.20f, 900f, 420f, 0.12f, 6.5f, 1, P_IMPORTANT)
        if (n >= 2) {
            add(0.05f, 0.24f, 1200f, 600f, 0.13f, 5.5f, 1, P_IMPORTANT)
            add(0.09f, 0.28f, 1800f, 900f, 0.10f, 5.0f, 0, P_IMPORTANT)
        }
    }

    // ------------------------------------------------------------ вибрация

    /**
     * Короткая вибрация. Длительность жёстко ограничена сверху: вибрация
     * длиннее 60 мс на частом событии читается как «телефон жужжит», а не
     * как отклик. Амплитуда 0/1 — это «выключено», а не «очень тихо».
     *
     * Если мотор не умеет менять амплитуду (hasAmplitudeControl == false),
     * градация лестницы сохраняется длительностью: без этой ветки все
     * значения 89…255 превращались в одинаковую вибрацию, и половина
     * «сока» на таком телефоне просто исчезала.
     */
    fun buzz(ms: Long, amp: Int) {
        if (!vibeOn) return
        if (ms <= 0L || amp <= 0) return
        val v = vibrator ?: return
        if (!v.hasVibrator()) return
        val capped = ms.coerceAtMost(60L)
        try {
            if (hasAmp) {
                v.vibrate(VibrationEffect.createOneShot(capped, amp.coerceIn(1, 255)))
            } else {
                val scaled = (capped * (0.45f + amp / 255f * 0.75f)).toLong().coerceIn(6L, 60L)
                v.vibrate(VibrationEffect.createOneShot(scaled, VibrationEffect.DEFAULT_AMPLITUDE))
            }
        } catch (e: SecurityException) {
            warnNoVibe(e)
        } catch (_: Throwable) {
        }
    }

    /**
     * Вибрация-паттерн (победа). Формат как у [Juice.winPatternMs]:
     * [пауза, вибрация, пауза, ...]. Без управления амплитудой паттерн
     * сохраняется, но амплитуды в нём не различаются — там важнее ритм.
     */
    fun buzzPattern(timing: LongArray, amps: IntArray) {
        if (!vibeOn) return
        val v = vibrator ?: return
        if (!v.hasVibrator()) return
        try {
            val t = LongArray(timing.size) { timing[it].coerceAtMost(60L) }
            if (hasAmp) {
                v.vibrate(VibrationEffect.createWaveform(t, amps, -1))
            } else {
                v.vibrate(VibrationEffect.createWaveform(t, -1))
            }
        } catch (e: SecurityException) {
            warnNoVibe(e)
        } catch (_: Throwable) {
        }
    }
}
