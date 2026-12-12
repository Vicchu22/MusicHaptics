package com.vchu.musichaptics

import android.content.Context
import dalvik.system.DexClassLoader
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy

/**
 * Drives RichTap's own RichTapPlayer (the exact SDK code shipped inside RichTap's demo app, bundled as an asset)
 * by reflection, exactly like the demo does: create(context) -> setDataSource(file, 255, 0, sync) -> prepare -> start.
 */
class RichTapSdk private constructor(private val player: Any, private val cls: Class<*>, private val syncCls: Class<*>, private val sync: Any) {

    companion object {
        private var loader: ClassLoader? = null
        private val INT = Int::class.javaPrimitiveType!!

        private fun loader(ctx: Context): ClassLoader {
            loader?.let { return it }
            val dex = File(ctx.codeCacheDir, "richtap_sdk.dex")
            val size = ctx.assets.openFd("richtap_sdk.dex").use { it.length }
            if (!dex.exists() || dex.length() != size) {
                dex.setWritable(true); dex.delete()
                ctx.assets.open("richtap_sdk.dex").use { i -> dex.outputStream().use { o -> i.copyTo(o) } }
            }
            dex.setReadOnly()
            return DexClassLoader(dex.absolutePath, null, null, ctx.classLoader).also { loader = it }
        }

        fun create(ctx: Context, position: () -> Int, duration: () -> Int): RichTapSdk {
            val cl = loader(ctx)
            val cls = cl.loadClass("com.apprichtap.haptic.RichTapPlayer")
            val syncCls = cl.loadClass("com.apprichtap.haptic.sync.SyncCallback")
            val p = try { cls.getMethod("create", Context::class.java).invoke(null, ctx)!! }
                    catch (e: InvocationTargetException) { throw e.targetException ?: e }
            val sync = Proxy.newProxyInstance(cl, arrayOf(syncCls)) { _, m, _ ->
                when (m.name) {
                    "getCurrentPosition" -> position()
                    "getDuration" -> duration()
                    "toString" -> "SyncProxy"
                    "hashCode" -> 7
                    "equals" -> false
                    else -> null
                }
            }
            return RichTapSdk(p, cls, syncCls, sync)
        }

        fun isSupported(ctx: Context): Boolean {
            val cls = loader(ctx).loadClass("com.apprichtap.haptic.RichTapPlayer")
            return cls.getMethod("isSupportedRichTap").invoke(null) as Boolean
        }
    }

    private fun call(name: String, types: Array<Class<*>> = emptyArray(), args: Array<Any?> = emptyArray()) {
        try { cls.getMethod(name, *types).invoke(player, *args) }
        catch (e: InvocationTargetException) { throw e.targetException ?: e }
    }

    fun setData(heFile: File, amp: Int, freq: Int) =
        call("setDataSource", arrayOf(File::class.java, INT, INT, syncCls), arrayOf(heFile, amp, freq, sync))
    fun prepare() = call("prepare")
    fun start() = call("start")
    fun pause() = call("pause")
    fun stop() = call("stop")
    fun release() = call("release")
    fun seekTo(ms: Int) = call("seekTo", arrayOf(INT), arrayOf(ms))
}
