package com.xiaoqiu.mangatranslator

import android.app.Application
import com.xiaoqiu.mangatranslator.data.RunStore
import com.xiaoqiu.mangatranslator.data.SettingsStore
import com.xiaoqiu.mangatranslator.ocr.MlKitOcrEngine
import com.xiaoqiu.mangatranslator.pipeline.PipelineCoordinator
import com.xiaoqiu.mangatranslator.translate.DeepSeekTranslator
import com.xiaoqiu.mangatranslator.util.AppLog

class MangaTransApp : Application() {

    lateinit var settings: SettingsStore
        private set
    lateinit var runStore: RunStore
        private set
    lateinit var translator: DeepSeekTranslator
        private set
    lateinit var pipeline: PipelineCoordinator
        private set

    override fun onCreate() {
        super.onCreate()
        AppLog.init(this)
        settings = SettingsStore(this)
        runStore = RunStore(this)
        translator = DeepSeekTranslator(settings)
        pipeline = PipelineCoordinator(
            settings = settings,
            runStore = runStore,
            ocrEngine = MlKitOcrEngine(),
            translator = translator,
        )
    }
}
