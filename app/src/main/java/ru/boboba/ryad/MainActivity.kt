package ru.boboba.ryad

import android.app.Activity
import android.app.AlertDialog
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.LocaleList
import android.view.View
import android.view.WindowInsetsController
import android.widget.FrameLayout
import android.window.OnBackInvokedDispatcher
import java.util.Locale

class MainActivity : Activity() {

    private lateinit var view: BoardView
    internal val updates by lazy { Updates(this) }
    private var languageDialog: AlertDialog? = null

    override fun attachBaseContext(base: Context) {
        val tag = base.getSharedPreferences("ryad", MODE_PRIVATE).getString("language", "").orEmpty()
        if (Build.VERSION.SDK_INT < 33 && tag.isNotEmpty()) {
            // Override only the locale, so system dark-mode changes still propagate.
            val config = Configuration()
            config.setLocale(Locale.forLanguageTag(tag))
            super.attachBaseContext(base.createConfigurationContext(config))
        } else super.attachBaseContext(base)
    }

    fun chooseLanguage() {
        val tags = listOf("", "en", "ru")
        val prefs = getSharedPreferences("ryad", MODE_PRIVATE)
        val current = if (Build.VERSION.SDK_INT >= 33) {
            getSystemService(LocaleManager::class.java).applicationLocales.toLanguageTags()
        } else prefs.getString("language", "").orEmpty()
        languageDialog = AlertDialog.Builder(this, dialogTheme())
            .setTitle(R.string.choose_language)
            .setSingleChoiceItems(arrayOf(getString(R.string.system_default), "English", "Русский"),
                tags.indexOf(current)) { dialog, index ->
                dialog.dismiss()
                val tag = tags[index]
                if (tag != current) {
                    if (Build.VERSION.SDK_INT >= 33) {
                        getSystemService(LocaleManager::class.java).applicationLocales = LocaleList.forLanguageTags(tag)
                    } else {
                        prefs.edit().putString("language", tag).apply()
                        recreate()
                    }
                }
            }.show()
    }

    fun dialogTheme() = if (C.dark) android.R.style.Theme_Material_Dialog_Alert
        else android.R.style.Theme_Material_Light_Dialog_Alert

    /** Обновить меню после фоновой проверки обновлений. BoardView может
     * остановить VSync-цикл в покое, поэтому одной смены состояния в Updates
     * недостаточно для немедленной перерисовки кнопки. */
    internal fun refreshBoard() {
        if (::view.isInitialized) view.invalidate()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.statusBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= 29) {
            window.isNavigationBarContrastEnforced = false
            window.isStatusBarContrastEnforced = false
        }

        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        }

        view = BoardView(this)
        /* Фон окна до первого кадра — тоже по теме. Тема из values задаёт
           светлую бумагу, и при ручном выборе «тёмная» (система при этом
           светлая) старт мигал светлым прямоугольником: values-night тут
           не помогает, потому что он про системную тему, а не про выбор
           игрока. BoardView к этому моменту уже разрешил палитру. */
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(C.PAPER))
        val tools = BuildConfig.DEBUG || BuildConfig.DEVTOOLS
        val demo = tools && intent?.getBooleanExtra("demo", false) == true
        val endless = tools && intent?.getBooleanExtra("endless", false) == true
        if (savedInstanceState?.getBoolean("menu") == true) {
            // Stay in the menu when changing languages, even with a campaign save.
        } else if (endless) {
            /* Отладка «МАРАФОНА» без ходьбы по меню: сразу забег, а с
               demo=true — ещё и автопрогон. Нужно для съёмки HUD и
               карточки результата, как dump/selftest для остального. */
            view.startEndless()
            view.demo = demo
        } else if (demo) {
            view.demo = true
            view.startDemo()
        } else {
            /* Обычный запуск: если есть чекпоинт — сразу в уровень,
               иначе в меню. Никаких «нажми, чтобы начать». */
            view.resumeOrStart()
        }
        if (tools && intent?.getBooleanExtra("specials", false) == true) {
            view.startDemoSpecials()
        }
        /* Отладочные прогоны живут только в debug-сборке и в релизе,
           собранном с -Pryad.devtools=true. В обычном релизе условие
           сворачивается в false, и R8 выкидывает SelfTest, GenAudit и
           dumpBalance целиком: это ~18 КБ APK, недостижимые из игры. */
        if (BuildConfig.DEBUG || BuildConfig.DEVTOOLS) {
            if (intent?.getBooleanExtra("dump", false) == true) {
                dumpBalance()
            }
            if (intent?.getBooleanExtra("selftest", false) == true) {
                SelfTest.run(this)
            }
            if (intent?.getBooleanExtra("genaudit", false) == true) {
                GenAudit.run()
            }
        }
        val root = FrameLayout(this)
        root.addView(
            view,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
        setContentView(root)
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) {
                if (!view.backToMenu()) moveTaskToBack(true)
            }
        }

        /* Полосы — уже по выбранной теме, а не «всегда светлые»: цвет
           навигационной полосы раньше был зашит литералом #F1E9DC, и в
           тёмной теме снизу оставалась светлая плашка. */
        applySystemBars(view.isDarkTheme())

        /* Полоска навигации снизу перекрывает поле и не несёт ничего:
           в игре она не нужна. Прячем системные полосы целиком, но так,
           чтобы свайп от края их всё равно вызывал — иначе игрок застрянет
           без выхода. */
        hideSystemBars()
    }

    /**
     * Цвета и флаги системных полос по текущей теме.
     *
     * Вызывается при старте и при каждой смене темы — и из меню, и из
     * системных настроек. В тёмной теме полоса получает тёмный фон и
     * теряет light-флаги: иконки на ней должны стать светлыми, иначе
     * их просто не видно на тёмном фоне.
     */
    fun applySystemBars(dark: Boolean) {
        // цвет бумаги, а не литерал: он же меняется вместе с темой
        window.navigationBarColor = C.PAPER
        if (Build.VERSION.SDK_INT >= 30) {
            val c = window.insetsController
            if (c != null) {
                val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                c.setSystemBarsAppearance(if (dark) 0 else mask, mask)
            }
        } else {
            @Suppress("DEPRECATION")
            var flags = window.decorView.systemUiVisibility
            flags = if (dark) {
                flags and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv()
            } else {
                flags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
            }
            @Suppress("DEPRECATION")
            val nav = View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            flags = if (dark) flags and nav.inv() else flags or nav
            @Suppress("DEPRECATION")
            run { window.decorView.systemUiVisibility = flags }
        }
    }

    /**
     * В манифесте у активити в `configChanges` есть `uiMode`, поэтому смена
     * системной темы активити НЕ пересоздаёт — приходит только это
     * событие. Без переопределения при режиме «СИСТЕМА» палитра оставалась
     * прежней до перезапуска приложения: игрок переключал тему в шторке,
     * а игра продолжала рисовать старой.
     */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!::view.isInitialized) return
        if (view.themeMode() == C.SYSTEM) view.refreshTheme()
    }

    private fun hideSystemBars() {
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                val c = window.insetsController ?: return
                c.systemBarsBehavior =
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                c.hide(android.view.WindowInsets.Type.navigationBars())
            } else {
                @Suppress("DEPRECATION")
                window.decorView.systemUiVisibility =
                    (window.decorView.systemUiVisibility or
                        View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                        View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY)
            }
        } catch (_: Throwable) {
        }
    }

    /** Панель жестов всплывает сама после свайпа — прячем обратно. */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    // API 33+ uses the platform OnBackInvokedDispatcher registered in onCreate.
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Suppress("DEPRECATION")
    @Deprecated("Legacy Android back dispatch")
    override fun onBackPressed() {
        if (!view.backToMenu()) super.onBackPressed()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("menu", view.inMenu)
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        updates.onResume()
        view.onResume()
    }

    override fun onDestroy() {
        languageDialog?.dismiss()
        updates.close()
        super.onDestroy()
    }

    override fun onPause() {
        super.onPause()
        updates.onPause()
        view.onPause()
    }

    /**
     * Отладка баланса: считает планы уровней 1..40 и печатает таблицу.
     * Запуск: adb shell am start -n ru.boboba.ryad/.MainActivity --ez dump true
     */
    private fun dumpBalance() {
        Thread {
            val t0 = System.currentTimeMillis()
            val sb = StringBuilder()
            sb.append("LV|MOVES|TARGET|EXPECTED|GREEDY|T/E\n")
            for (lv in 1..40) {
                val p = LevelGen.plan(lv)
                val ratio = if (p.expected > 0) p.target.toFloat() / p.expected else 0f
                sb.append(
                    String.format(
                        java.util.Locale.US,
                        "%d|%d|%d|%d|%d|%.2f\n",
                        p.level, p.moves, p.target, p.expected, p.greedy, ratio,
                    ),
                )
            }
            val dt = System.currentTimeMillis() - t0
            sb.append("gen_ms=").append(dt).append(" avg=").append(dt / 40)
            val lines = sb.toString().split("\n")
            for (l in lines) android.util.Log.i("RYADBAL", l)
        }.start()
    }
}
