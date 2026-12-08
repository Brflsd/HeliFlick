// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard

import android.content.Context
import android.content.res.Resources
import androidx.core.content.edit
import helium314.keyboard.latin.utils.prefs
import kotlin.math.abs

/**
 * HeliFlick : calibration personnelle du décalage horizontal du doigt.
 *
 * Chaque pouce touche un peu à côté de l'endroit visé, toujours du même côté (Henze 2011, Azenkot & Zhai 2012).
 * L'écran de calibration fait taper des mots imposés, mesure l'écart entre chaque toucher et le centre
 * de la lettre attendue, et en tire un décalage pour la moitié gauche (pouce gauche) et la moitié droite
 * (pouce droit) du clavier. Le décalage est ensuite retiré de chaque toucher par [KeyDetector].
 * Rien ne quitte le téléphone : les touchers ne sont gardés qu'en mémoire, le temps de la calibration.
 */
object FleksyTouchCalibration {
    private const val PREF_LEFT = "fleksy_touch_bias_left_dp"
    private const val PREF_RIGHT = "fleksy_touch_bias_right_dp"
    /** décalage maximal appliqué (dp) : reste nettement sous la demi-largeur d'une touche */
    const val MAX_BIAS_DP = 12f
    /** nombre minimal de touchers mesurés par moitié du clavier pour proposer une correction */
    const val MIN_SAMPLES_PER_SIDE = 25

    private val density get() = Resources.getSystem().displayMetrics.density

    // décalages appliqués (px, positif : les touchers tombent trop à droite), mémorisés pour le code du clavier
    @JvmStatic
    var leftBiasPx = 0f
        private set

    @JvmStatic
    var rightBiasPx = 0f
        private set

    fun leftBiasDp(context: Context) = context.prefs().getFloat(PREF_LEFT, 0f)
    fun rightBiasDp(context: Context) = context.prefs().getFloat(PREF_RIGHT, 0f)

    @JvmStatic
    fun load(context: Context) {
        leftBiasPx = leftBiasDp(context).coerceIn(-MAX_BIAS_DP, MAX_BIAS_DP) * density
        rightBiasPx = rightBiasDp(context).coerceIn(-MAX_BIAS_DP, MAX_BIAS_DP) * density
    }

    fun save(context: Context, leftDp: Float, rightDp: Float) {
        context.prefs().edit {
            putFloat(PREF_LEFT, leftDp.coerceIn(-MAX_BIAS_DP, MAX_BIAS_DP))
            putFloat(PREF_RIGHT, rightDp.coerceIn(-MAX_BIAS_DP, MAX_BIAS_DP))
        }
        load(context)
    }

    fun clear(context: Context) = save(context, 0f, 0f)

    /** Décalage (px) à retirer d'un toucher en [x] sur un clavier de largeur [width]. */
    @JvmStatic
    fun biasPx(x: Int, width: Int): Float {
        if ((leftBiasPx == 0f && rightBiasPx == 0f) || width <= 0) return 0f
        return biasAt(x.toFloat() / width, leftBiasPx, rightBiasPx)
    }

    /** Décalage du pouce gauche sur le quart gauche, du pouce droit sur le quart droit, transition linéaire au milieu. */
    private fun biasAt(u: Float, left: Float, right: Float): Float {
        val t = ((u - 0.25f) / 0.5f).coerceIn(0f, 1f)
        return left + (right - left) * t
    }

    // ------------------------------------------------------------------
    // Enregistrement des touchers pendant la calibration
    // ------------------------------------------------------------------

    sealed interface Event {
        /** lettre tapée : position brute (sans correction) dans le clavier */
        class Tap(val x: Int, val keyboard: Keyboard) : Event
        /** espace (touche ou glissement à droite) : fin du mot */
        data object Separator : Event
        /** effacement : le mot en cours est à recommencer */
        data object Reset : Event
    }

    /** écouteur de l'écran de calibration ; null en dehors de la calibration (aucun enregistrement) */
    @JvmStatic
    var listener: ((Event) -> Unit)? = null

    @JvmStatic
    fun isRecording() = listener != null

    @JvmStatic
    fun onLetterTap(rawX: Int, keyboard: Keyboard) { listener?.invoke(Event.Tap(rawX, keyboard)) }

    @JvmStatic
    fun onSeparator() { listener?.invoke(Event.Separator) }

    @JvmStatic
    fun onReset() { listener?.invoke(Event.Reset) }

    // ------------------------------------------------------------------
    // Analyse
    // ------------------------------------------------------------------

    /** Un toucher mesuré : position brute et limites horizontales de la lettre attendue (px, repère du clavier). */
    class Sample(val x: Int, val keyLeft: Int, val keyRight: Int, val keyboardWidth: Int) {
        val center get() = (keyLeft + keyRight) / 2f
        val dx get() = x - center
        val u get() = center / keyboardWidth
    }

    /** Associe chaque toucher à la lettre attendue ; null si le nombre de touchers ne correspond pas au mot. */
    fun samplesFor(word: String, taps: List<Event.Tap>): List<Sample>? {
        if (taps.size != word.length) return null
        val samples = ArrayList<Sample>()
        word.forEachIndexed { i, c ->
            val tap = taps[i]
            val key = tap.keyboard.sortedKeys.firstOrNull { it.code > 0 && Character.toLowerCase(it.code) == c.code }
                ?: return@forEachIndexed
            // toucher à plus d'une largeur de touche : faute de frappe (autre lettre), pas un décalage
            if (abs(tap.x - (key.x + key.width / 2f)) > key.width) return@forEachIndexed
            samples.add(Sample(tap.x, key.x, key.x + key.width, tap.keyboard.mOccupiedWidth))
        }
        return samples
    }

    class Result(
        val leftDp: Float, val rightDp: Float,
        val leftCount: Int, val rightCount: Int,
        /** touchers hors de la lettre attendue (horizontalement), sans puis avec la correction */
        val missesBefore: Int, val missesAfter: Int,
    ) {
        val total get() = leftCount + rightCount
        val isReliable get() = leftCount >= MIN_SAMPLES_PER_SIDE && rightCount >= MIN_SAMPLES_PER_SIDE
    }

    fun analyze(samples: List<Sample>): Result? {
        if (samples.isEmpty()) return null
        val (left, right) = samples.partition { it.u < 0.5f }
        // médiane : une faute isolée ne fausse pas le résultat
        val leftPx = median(left.map { it.dx })
        val rightPx = median(right.map { it.dx })
        val maxPx = MAX_BIAS_DP * density
        val l = leftPx.coerceIn(-maxPx, maxPx)
        val r = rightPx.coerceIn(-maxPx, maxPx)
        val before = samples.count { it.x < it.keyLeft || it.x >= it.keyRight }
        val after = samples.count {
            val corrected = it.x - biasAt(it.x.toFloat() / it.keyboardWidth, l, r)
            corrected < it.keyLeft || corrected >= it.keyRight
        }
        return Result(l / density, r / density, left.size, right.size, before, after)
    }

    private fun median(values: List<Float>): Float {
        if (values.isEmpty()) return 0f
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2f
    }

    /** dp -> mm, pour afficher le résultat de façon parlante */
    fun dpToMm(context: Context, dp: Float): Float {
        val metrics = context.resources.displayMetrics
        return dp * metrics.density / metrics.xdpi * 25.4f
    }
}
