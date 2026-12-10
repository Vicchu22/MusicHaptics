package com.vchu.musichaptics

import android.content.Context
import dalvik.system.DexClassLoader
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy

/** Loads the RichTap SDK code (copied from RichTap's own demo app) and drives its RichTapPlayer by reflection. */
class RichTapSdk(ctx: Context, private val position: () -> Int, private val duration: () -> Int) {
    private val cl: ClassLoader
    private val playerCls: Class<*>
    private val syncCls: Class<*>
    private val player: Any
    private val sync: Any
    private val I = Int::class.javaPrimitiveType!!

    init {
        val dex = File(ctx.codeCacheDir, "richtap_sdk.dex")
        val size = ctx.assets.openFd("richtap_sdk.dex").use { it.length }
        if (!dex.exists() || dex.length() != size) {
            dex.setWritable(true); dex.delete()
            ctx.assets.open("richtap_sdk.dex").use { i -> dex.outputStream().use { o -> i.copyTo(o) } }
        }
        dex.setReadOnly()
        cl = DexClassLoader(dex.absolutePath, null, null, ctx.classLoader)
        playerCls = cl.loadClass("com.apprichtap.haptic.RichTapPlayer")
        syncCls = cl.loadClass("com.apprichtap.haptic.sync.SyncCallback")
        player = playerCls.getMethod("create", Context::class.java).invoke(null, ctx)!!
        sync = Proxy.newProxyInstance(cl, arrayOf(syncCls)) { _, m, _ ->
            when (m.name) {
                "getCurrentPosition" -> position()
                "getDuration" -> duration()
                "toString" -> "SyncProxy"
                "hashCode" -> 7
                "equals" -> false
                else -> null
            }
        }
    }

    private fun call(name: String, vararg types: Class<*>, args: Array<Any?> = emptyArray()) {
        try { playerCls.getMethod(name, *types).invoke(player, *args) }
        catch (e: InvocationTargetException) { throw e.targetException ?: e }
    }

    fun supported(): String = try {
        playerCls.getMethod("isSupportedRichTap").invoke(player).toString()
    } catch (t: Throwable) { "unknown ($t)" }

    fun reset() = call("reset")
    fun setData(heFile: File, amp: Int = 255, freq: Int = 0) =
        call("setDataSource", File::class.java, I, I, syncCls, args = arrayOf(heFile, amp, freq, sync))
    fun prepare() = call("prepare")
    fun start() = call("start")
    fun pause() = call("pause")
    fun stop() = call("stop")
    fun release() = call("release")
}
