// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard

import android.content.Context
import android.content.res.Resources
import androidx.core.content.edit
import helium314.keyboard.latin.utils.prefs
import kotlin.math.roundToInt

/**
 * HeliFlick : sensibilité des gestes sur les lettres, pour éviter les faux gestes
 * (un toucher lent qui glisse un peu ne doit pas devenir un espace ou un mot effacé).
 *  - durée maximale : le doigt doit franchir la distance minimale en moins de ce délai, sinon c'est une frappe ;
 *  - distance minimale : au-delà, le mouvement devient un geste (plus grande pour effacer, à gauche).
 */
object FleksySwipeSettings {
    const val PREF_MAX_DURATION = "fleksy_swipe_max_duration_ms"
    const val MAX_DURATION_DEFAULT = 300
    const val MAX_DURATION_MIN = 150
    const val MAX_DURATION_MAX = 1000

    const val PREF_MIN_DISTANCE = "fleksy_swipe_min_distance_dp"
    const val MIN_DISTANCE_DEFAULT = 28
    const val MIN_DISTANCE_MIN = 16
    const val MIN_DISTANCE_MAX = 60

    /** effacer (à gauche) demande un glissement plus long que les autres gestes */
    const val LEFT_DISTANCE_FACTOR = 1.4f

    /** l'axe principal du mouvement doit être au moins 1,5 fois plus long que l'autre (angle < ~34°) */
    const val STRAIGHTNESS_RATIO = 1.5f

    // valeurs mémorisées pour le code du clavier, qui n'a pas de Context sous la main
    @JvmStatic
    var maxDurationMs = MAX_DURATION_DEFAULT
        private set

    @JvmStatic
    var minDistancePx = dpToPx(MIN_DISTANCE_DEFAULT)
        private set

    @JvmStatic
    val minLeftDistancePx get() = (minDistancePx * LEFT_DISTANCE_FACTOR).roundToInt()

    fun maxDuration(context: Context) = context.prefs().getInt(PREF_MAX_DURATION, MAX_DURATION_DEFAULT)
        .coerceIn(MAX_DURATION_MIN, MAX_DURATION_MAX).also { maxDurationMs = it }

    fun minDistance(context: Context) = context.prefs().getInt(PREF_MIN_DISTANCE, MIN_DISTANCE_DEFAULT)
        .coerceIn(MIN_DISTANCE_MIN, MIN_DISTANCE_MAX).also { minDistancePx = dpToPx(it) }

    /** relit les deux valeurs (à l'ouverture du clavier) */
    @JvmStatic
    fun load(context: Context) {
        maxDuration(context)
        minDistance(context)
    }

    fun setMaxDuration(context: Context, ms: Int) {
        context.prefs().edit { putInt(PREF_MAX_DURATION, ms.coerceIn(MAX_DURATION_MIN, MAX_DURATION_MAX)) }
        maxDuration(context)
    }

    fun setMinDistance(context: Context, dp: Int) {
        context.prefs().edit { putInt(PREF_MIN_DISTANCE, dp.coerceIn(MIN_DISTANCE_MIN, MIN_DISTANCE_MAX)) }
        minDistance(context)
    }

    private fun dpToPx(dp: Int) = (dp * Resources.getSystem().displayMetrics.density).roundToInt()
}
