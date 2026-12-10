package com.vchu.musichaptics

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

data class HeChunk(
    val startTimeMs: Long,
    val endTimeMs: Long,
    val json: String,
    val compiled: Any?,
    val eventCount: Int
)

data class HeLoadResult(
    val chunks: List<HeChunk>,
    val totalEvents: Int,
    val continuousCount: Int,
    val transientCount: Int,
    val he2CompiledCount: Int,
    val he1FallbackCount: Int
)

/**
 * Loads standard RichTap HE 2.0 (PatternList) or HE 1.0 (Pattern) JSON files.
 * Keeps native HE 2.0 ("Version": 2 + "PatternList" + Event.Index) intact when
 * calling DynamicEffect.create(), falling back to HE 1.0 only if HE 2.0 returns null.
 */
object HeFileLoader {

    fun load(context: Context, uri: Uri): HeLoadResult {
        val raw = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
            ?: throw IllegalStateException("Cannot read .he file")

        val root = JSONObject(raw)
        val chunks = ArrayList<HeChunk>()
        var totalEvents = 0
        var contCount = 0
        var transCount = 0
        var he2Count = 0
        var he1Count = 0

        fun addPatternGroup(baseAbs: Long, pat: JSONArray) {
            var start = 0
            while (start < pat.length()) {
                val end = minOf(start + 16, pat.length())
                val firstRel = pat.getJSONObject(start).getJSONObject("Event").optLong("RelativeTime", 0L)
                val chunkAbs = baseAbs + firstRel
                var maxRelEnd = 0L
                val subArr = JSONArray()

                for (k in start until end) {
                    val origEv = pat.getJSONObject(k).getJSONObject("Event")
                    val evType = origEv.optString("Type", "transient")
                    if (evType == "continuous") contCount++ else transCount++
                    totalEvents++

                    val copyEv = JSONObject(origEv.toString())
                    val rel = (copyEv.optLong("RelativeTime", 0L) - firstRel).coerceAtLeast(0L)
                    copyEv.put("RelativeTime", rel)
                    if (!copyEv.has("Index")) copyEv.put("Index", 0)
                    val dur = copyEv.optLong("Duration", 40L).coerceAtLeast(40L)
                    if (rel + dur > maxRelEnd) maxRelEnd = rel + dur
                    subArr.put(JSONObject().put("Event", copyEv))
                }

                // 1) Try native HE 2.0 (Version 2 + PatternList) first — matches RichTapAudioPlayer
                val he2Json = JSONObject()
                    .put(
                        "Metadata",
                        JSONObject()
                            .put("Version", 2)
                            .put("Created", "2026-01-01")
                            .put("Description", "HE2")
                    )
                    .put(
                        "PatternList",
                        JSONArray().put(
                            JSONObject()
                                .put("AbsoluteTime", 0)
                                .put("Pattern", subArr)
                        )
                    )
                    .toString()

                var compiled = RichTapBridge.compileEffect(he2Json)
                var chosenJson = he2Json

                if (compiled != null) {
                    he2Count++
                } else {
                    // 2) Fallback to HE 1.0 only if MIUI rejected Version 2
                    val he1Json = JSONObject()
                        .put(
                            "Metadata",
                            JSONObject()
                                .put("Version", 1)
                                .put("Created", "2026-01-01")
                                .put("Description", "HE1")
                        )
                        .put("Pattern", subArr)
                        .toString()
                    compiled = RichTapBridge.compileEffect(he1Json)
                    chosenJson = he1Json
                    he1Count++
                }

                chunks.add(
                    HeChunk(
                        startTimeMs = chunkAbs,
                        endTimeMs = chunkAbs + maxRelEnd,
                        json = chosenJson,
                        compiled = compiled,
                        eventCount = subArr.length()
                    )
                )
                start = end
            }
        }

        if (root.has("PatternList")) {
            val plist = root.getJSONArray("PatternList")
            for (i in 0 until plist.length()) {
                val entry = plist.getJSONObject(i)
                val absTime = entry.optLong("AbsoluteTime", 0L)
                val pat = entry.optJSONArray("Pattern") ?: continue
                if (pat.length() > 0) addPatternGroup(absTime, pat)
            }
        } else if (root.has("Pattern")) {
            val pat = root.getJSONArray("Pattern")
            if (pat.length() > 0) addPatternGroup(0L, pat)
        } else {
            throw IllegalArgumentException("Not a valid RichTap .he JSON file (missing PatternList/Pattern)")
        }

        chunks.sortBy { it.startTimeMs }
        return HeLoadResult(chunks, totalEvents, contCount, transCount, he2Count, he1Count)
    }
}
