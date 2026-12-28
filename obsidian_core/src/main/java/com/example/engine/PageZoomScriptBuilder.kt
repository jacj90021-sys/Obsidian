package com.example.engine

import kotlin.math.abs

/**
 * Mirrors Chromium's `PageZoomUtils` discrete preset progression and applies
 * Blink's native CSS `zoom` property on the document root so text, media,
 * buttons, and layout scale uniformly like Chrome for Android.
 */
object PageZoomScriptBuilder {
    const val PAGE_ZOOM_MIN = 50
    const val PAGE_ZOOM_MAX = 300
    const val PAGE_ZOOM_DEFAULT = 100

    /**
     * Discrete Chrome-style zoom levels (%).
     */
    val ZOOM_PRESETS: List<Int> = listOf(
        50, 65, 75, 80, 90, 100, 110, 125, 150, 175, 200, 250, 300
    )

    fun clampZoom(percent: Int): Int = percent.coerceIn(PAGE_ZOOM_MIN, PAGE_ZOOM_MAX)

    fun nearestPresetIndex(percent: Int): Int {
        val clamped = clampZoom(percent)
        var bestIdx = 0
        var bestDiff = Int.MAX_VALUE
        for (i in ZOOM_PRESETS.indices) {
            val diff = abs(ZOOM_PRESETS[i] - clamped)
            if (diff < bestDiff) {
                bestDiff = diff
                bestIdx = i
            }
        }
        return bestIdx
    }

    fun stepZoom(currentPercent: Int, increase: Boolean): Int {
        val clamped = clampZoom(currentPercent)
        return if (increase) {
            ZOOM_PRESETS.firstOrNull { it > clamped } ?: PAGE_ZOOM_MAX
        } else {
            ZOOM_PRESETS.lastOrNull { it < clamped } ?: PAGE_ZOOM_MIN
        }
    }

    fun buildApplyZoomScript(percent: Int): String {
        val clamped = clampZoom(percent)
        val zoomValue = if (clamped == PAGE_ZOOM_DEFAULT) {
            ""
        } else {
            val factor = clamped / 100.0
            if (factor % 1.0 == 0.0) factor.toInt().toString() else factor.toString()
        }
        return """
            (function() {
              try {
                if (window.top !== window) return;
                var protocol = location && location.protocol;
                if (protocol !== 'http:' && protocol !== 'https:') return;
                var target = '$zoomValue';
                var apply = function() {
                  var root = document.documentElement;
                  if (!root) return false;
                  if (root.style.zoom !== target) {
                    root.style.zoom = target;
                  }
                  return true;
                };
                if (!apply()) {
                  document.addEventListener('DOMContentLoaded', apply, { once: true });
                }
              } catch (e) {}
            })();
        """.trimIndent()
    }
}
