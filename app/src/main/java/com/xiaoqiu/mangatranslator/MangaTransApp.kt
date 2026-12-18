package com.xiaoqiu.mangatranslator

import android.app.Application
import com.xiaoqiu.mangatranslator.data.ChapterStore
import com.xiaoqiu.mangatranslator.data.RunStore
import com.xiaoqiu.mangatranslator.data.SettingsStore
import com.xiaoqiu.mangatranslator.ocr.MlKitOcrEngine
import com.xiaoqiu.mangatranslator.pipeline.PipelineCoordinator
import com.xiaoqiu.mangatranslator.translate.DeepSeekTranslator
import com.xiaoqiu.mangatranslator.util.AppLog
import com.xiaoqiu.mangatranslator.web.ChapterManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class MangaTransApp : Application() {

    lateinit var settings: SettingsStore
        private set
    lateinit var runStore: RunStore
        private set
    lateinit var translator: DeepSeekTranslator
        private set
    lateinit var pipeline: PipelineCoordinator
        private set
    lateinit var chapterStore: ChapterStore
        private set
    lateinit var chapterManager: ChapterManager
        private set

    /** 整话任务在应用级作用域里跑：退出网页入口/切到后台仍继续，完成后回到入口会自动打开阅读页。 */
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        AppLog.init(this)
        settings = SettingsStore(this)
        runStore = RunStore(this)
        translator = DeepSeekTranslator(settings)
        val ocrEngine = MlKitOcrEngine()
        pipeline = PipelineCoordinator(
            settings = settings,
            runStore = runStore,
            ocrEngine = ocrEngine,
            translator = translator,
        )
        chapterStore = ChapterStore(this)
        chapterManager = ChapterManager(
            settings = settings,
            store = chapterStore,
            ocrEngine = ocrEngine,
            translator = translator,
            scope = appScope,
        )
    }
}
