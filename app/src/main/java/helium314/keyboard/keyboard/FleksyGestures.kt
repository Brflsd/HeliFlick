// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard

import android.content.Context
import androidx.core.content.edit
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.InputStyle
import helium314.keyboard.latin.suggestions.PunctuationSuggestions
import helium314.keyboard.latin.suggestions.SuggestedWordInfo
import helium314.keyboard.latin.suggestions.SuggestedWords
import helium314.keyboard.latin.common.Constants
import helium314.keyboard.latin.RichInputMethodManager
import helium314.keyboard.latin.inputlogic.InputLogic
import helium314.keyboard.latin.suggestions.FleksyCorrectionDisplay
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import android.provider.UserDictionary
import java.text.BreakIterator
import kotlin.concurrent.thread

/**
 * Gestes façon Fleksy, déclenchés par un glissement qui part d'une touche de caractère :
 *  - droite : espace (deux fois de suite : point, grâce au « double espace = point » de HeliBoard)
 *  - gauche : effacer le mot précédent ; un glissement à droite juste après remet le mot effacé
 *  - bas / haut : suggestion suivante / précédente pour le dernier mot ;
 *    tout en haut se trouve le mot tapé (annule la correction), un haut de plus l'ajoute au dictionnaire
 *  - deux pouces vers le bas / le haut : cacher / afficher la rangée de la barre d'espace
 */
class FleksyGestures(
    private val inputLogic: InputLogic,
    /** envoie un code de touche comme si elle avait été tapée (passe par toute la logique normale) */
    private val sendCode: (Int) -> Unit,
    private val haptic: () -> Unit,
    /** recharge le clavier après un changement de disposition */
    private val reloadKeyboard: () -> Unit,
    /** met à jour la majuscule automatique (après un point inséré directement) */
    private val updateShiftState: () -> Unit,
    private val context: Context,
) {
    private val connection get() = inputLogic.mConnection

    // --- état du cycle de suggestions ---
    /** mots proposés pour le dernier mot tapé (le mot tapé lui-même en fait partie) */
    private var candidates: List<String> = emptyList()
    private var candidateIndex = 0
    /** texte exact que le cycle a laissé juste avant le curseur (mot, éventuellement suivi d'un espace) */
    private var insertedText: String? = null
    /** true si le mot tapé vient d'être ajouté au dictionnaire personnel */
    private var addedToDictionary = false

    // --- annulation d'un effacement ---
    /** textes effacés par les derniers glissements à gauche (le plus récent à la fin), pour les remettre en glissant à droite */
    private val deletedTexts = ArrayList<DeletedText>()
    /** true pendant le traitement d'un geste : les touches qu'il envoie ne vident pas [deletedTexts] */
    private var inSwipe = false

    private class DeletedText(val text: String, /** position du curseur juste après l'effacement */ val position: Int)

    init {
        // toucher le mot de gauche / droite de la barre = glisser vers le haut / le bas
        FleksyCorrectionDisplay.onTapPrevious = { cycleSuggestion(-1); haptic() }
        FleksyCorrectionDisplay.onTapNext = { cycleSuggestion(+1); haptic() }
    }

    fun onSwipe(direction: Int) {
        if (direction != KeyboardActionListener.FLEKSY_SWIPE_LEFT && direction != KeyboardActionListener.FLEKSY_SWIPE_RIGHT)
            deletedTexts.clear()
        inSwipe = true
        try {
            when (direction) {
                KeyboardActionListener.FLEKSY_SWIPE_RIGHT ->
                    if (!restoreDeletedText() && !replaceSpaceWithPeriod()) sendCode(Constants.CODE_SPACE)
                KeyboardActionListener.FLEKSY_SWIPE_LEFT -> deleteWord()
                KeyboardActionListener.FLEKSY_SWIPE_DOWN -> cycleSuggestion(+1)
                KeyboardActionListener.FLEKSY_SWIPE_UP -> cycleSuggestion(-1)
                else -> return
            }
        } finally {
            inSwipe = false
        }
        haptic()
    }

    fun onTwoFingerSwipe(direction: Int) {
        val hide = direction == KeyboardActionListener.FLEKSY_SWIPE_DOWN
        if (isSpaceRowHidden(context) == hide) return
        setSpaceRowHidden(context, hide)
        haptic()
        reloadKeyboard()
    }

    /** 2e glissement à droite après un mot : « mot␣ » devient « mot.␣ » (quel que soit le délai). */
    private fun replaceSpaceWithPeriod(): Boolean {
        if (connection.hasSelection() || inputLogic.isComposingWordForFleksy) return false
        val before = connection.getTextBeforeCursor(2, 0)?.toString() ?: return false
        if (before.length != 2 || before[1] != ' ' || !before[0].isLetterOrDigit()) return false
        resetCycle()
        inputLogic.finishInput()
        connection.beginBatchEdit()
        connection.deleteTextBeforeCursor(1)
        connection.commitText(". ", 1)
        connection.endBatchEdit()
        updateShiftState()
        return true
    }

    // ------------------------------------------------------------------
    // Espace : on mémorise les suggestions du mot qui vient d'être validé
    // ------------------------------------------------------------------

    /** À appeler juste avant le traitement de chaque touche. */
    fun beforeCodeInput(code: Int): PendingCommit? {
        resetCycle()
        if (!inSwipe) deletedTexts.clear() // une frappe après l'effacement : on ne le remettra plus
        if (code != Constants.CODE_SPACE || !inputLogic.isComposingWordForFleksy) return null
        val typed = inputLogic.typedWordForFleksy
        if (typed.isEmpty()) return null
        return PendingCommit(typed, collectCandidates(typed, refreshIfStale = true))
    }

    /** À appeler juste après le traitement d'un espace qui a validé un mot. */
    fun afterCodeInput(pending: PendingCommit?) {
        if (pending == null) return
        // après la validation, la liste des suggestions est parfois plus complète : on la préfère si elle correspond
        val fresh = collectCandidates(pending.typed, refreshIfStale = false)
        val list = if (fresh.size > pending.candidates.size) fresh else pending.candidates
        val maxLength = list.maxOf { it.length }
        val before = connection.getTextBeforeCursor(maxLength + 2, 0)?.toString() ?: return
        if (!before.endsWith(" ")) return
        val body = before.dropLast(1)
        // le mot réellement inséré (mot tapé ou correction automatique)
        val committed = list.filter { endsWithWord(body, it) }.maxByOrNull { it.length } ?: return
        candidates = list
        candidateIndex = list.indexOf(committed)
        insertedText = "$committed "
        publishDisplay() // visible dans la ligne d'aperçu (gauche : haut, droite : bas)
    }

    class PendingCommit(val typed: String, val candidates: List<String>)

    // ------------------------------------------------------------------
    // Haut / bas : naviguer dans la correction automatique
    //  - bas : suggestion suivante
    //  - haut : suggestion précédente ; on finit sur le mot tapé tel quel (annule la correction)
    //  - haut alors que le mot tapé est affiché : ajout au dictionnaire personnel
    // ------------------------------------------------------------------

    private fun cycleSuggestion(step: Int) {
        if (connection.hasSelection()) return
        var current = insertedText
        if (current != null && connection.getTextBeforeCursor(current.length, 0)?.toString() != current) {
            // le texte a changé depuis (curseur déplacé, autre saisie…) : le cycle n'est plus valable
            resetCycle()
            current = null
        }
        if (current == null) {
            // pas de mot validé récemment : on travaille sur le mot en cours de saisie
            if (!inputLogic.isComposingWordForFleksy) return
            val typed = inputLogic.typedWordForFleksy
            if (typed.isEmpty()) return
            val list = collectCandidates(typed, refreshIfStale = true)
            inputLogic.finishInput() // fige le mot tel qu'il a été tapé
            if (connection.getTextBeforeCursor(typed.length, 0)?.toString() != typed) return
            candidates = list
            candidateIndex = TYPED_WORD_INDEX
            current = typed
            insertedText = typed
        }
        if (candidates.isEmpty()) return

        if (step < 0 && candidateIndex == TYPED_WORD_INDEX) {
            // le mot tapé est déjà affiché : un nouveau glissement vers le haut l'ajoute au dictionnaire
            if (!addedToDictionary) {
                addToPersonalDictionary(candidates[TYPED_WORD_INDEX])
                addedToDictionary = true
                publishDisplay()
            }
            return
        }
        if (candidates.size < 2) return

        candidateIndex = Math.floorMod(candidateIndex + step, candidates.size)
        val word = candidates[candidateIndex]
        val replacement = if (current.endsWith(" ")) "$word " else word
        if (replacement == current) return
        inputLogic.finishInput()
        connection.beginBatchEdit()
        connection.deleteTextBeforeCursor(current.length)
        connection.commitText(replacement, 1)
        connection.endBatchEdit()
        insertedText = replacement
        publishDisplay()
    }

    /** Met à jour la barre : [vers le haut] mot actuel [vers le bas]. */
    private fun publishDisplay(visible: Boolean = true) {
        if (candidates.isEmpty()) return
        val onTypedWord = candidateIndex == TYPED_WORD_INDEX
        val state = FleksyCorrectionDisplay.State(
                previous = if (onTypedWord) null else candidates[candidateIndex - 1],
                upAddsToDictionary = onTypedWord && !addedToDictionary,
                justAdded = onTypedWord && addedToDictionary,
                current = candidates[candidateIndex],
                next = if (candidates.size > 1) candidates[(candidateIndex + 1) % candidates.size] else null,
            )
        if (visible) FleksyCorrectionDisplay.show(state) else FleksyCorrectionDisplay.setSilently(state)
    }

    private fun addToPersonalDictionary(word: String) {
        val trimmed = word.trim()
        if (trimmed.isEmpty()) return
        // mode incognito (ou champ qui interdit l'apprentissage) : on n'enregistre rien
        if (Settings.getValues().mIncognitoModeEnabled) {
            KeyboardSwitcher.getInstance().showToast("Mode incognito : mot non enregistré", true)
            return
        }
        val locale = runCatching { RichInputMethodManager.getInstance().currentSubtypeLocale }.getOrNull()
        thread {
            // l'ajout peut échouer sur certains appareils sans dictionnaire personnel système
            runCatching { UserDictionary.Words.addWord(context, trimmed, 250, null, locale) }
        }
        KeyboardSwitcher.getInstance().showToast("« $trimmed » ajouté au dictionnaire personnel", true)
    }

    /**
     * Liste des mots à proposer pour le mot tapé : le mot tapé en premier, puis les suggestions
     * de HeliBoard dans leur ordre (la correction automatique est la première d'entre elles).
     */
    private fun collectCandidates(typed: String, refreshIfStale: Boolean): List<String> {
        var suggestions = inputLogic.mSuggestedWords
        if (refreshIfStale && suggestions.typedWordInfo?.word != typed && inputLogic.isComposingWordForFleksy) {
            // les suggestions sont calculées en arrière-plan ; si on va plus vite qu'elles, on les calcule tout de suite
            inputLogic.performUpdateSuggestionStripSync(Settings.getValues(), InputStyle.TYPING)
            suggestions = inputLogic.mSuggestedWords
        }
        if (suggestions is PunctuationSuggestions || suggestions.typedWordInfo?.word != typed)
            return listOf(typed) // suggestions périmées ou absentes
        val words = LinkedHashSet<String>()
        words.add(typed)
        for (i in 0 until suggestions.size) {
            val info = suggestions.getInfo(i)
            if (info.isKindOf(SuggestedWordInfo.KIND_PREDICTION)) continue
            if (info.word.isNotEmpty()) words.add(info.word)
            if (words.size >= MAX_CANDIDATES) break
        }
        return words.toList()
    }

    private fun resetCycle() {
        candidates = emptyList()
        candidateIndex = 0
        insertedText = null
        addedToDictionary = false
        FleksyCorrectionDisplay.clear()
    }

    // ------------------------------------------------------------------
    // Gauche : effacer le mot précédent
    // ------------------------------------------------------------------

    private fun deleteWord() {
        resetCycle()
        if (connection.hasSelection()) {
            deletedTexts.clear() // une sélection effacée n'est pas remise
            sendCode(KeyCode.DELETE)
            return
        }
        inputLogic.finishInput() // le mot en cours de saisie devient du texte normal, puis on l'efface
        val before = connection.getTextBeforeCursor(MAX_WORD_LOOKBACK, 0)?.toString() ?: return
        val count = charsToDelete(before)
        if (count <= 0) return
        val end = connection.expectedSelectionEnd
        val start = end - count
        if (start < 0) return
        // on sélectionne puis on efface : HeliBoard met ainsi à jour majuscules, suggestions et annulation
        connection.setSelection(start, end)
        sendCode(KeyCode.DELETE)
        if (deletedTexts.size >= MAX_RESTORABLE) deletedTexts.removeAt(0)
        deletedTexts.add(DeletedText(before.substring(before.length - count), start))
    }

    /** Glissement à droite juste après un effacement : remet le dernier texte effacé (faux geste rattrapé). */
    private fun restoreDeletedText(): Boolean {
        val last = deletedTexts.lastOrNull() ?: return false
        deletedTexts.removeAt(deletedTexts.size - 1)
        // le curseur a bougé depuis l'effacement : on ne remet rien, l'espace habituel s'applique
        if (connection.hasSelection() || connection.expectedSelectionEnd != last.position) {
            deletedTexts.clear()
            return false
        }
        inputLogic.finishInput()
        connection.beginBatchEdit()
        connection.commitText(last.text, 1)
        connection.endBatchEdit()
        updateShiftState()
        return true
    }

    companion object {
        private const val MAX_CANDIDATES = 8
        private const val TYPED_WORD_INDEX = 0
        private const val MAX_WORD_LOOKBACK = 100
        private const val MAX_RESTORABLE = 10
        private const val PREF_HIDE_SPACE_ROW = "fleksy_hide_space_row"

        @Volatile
        private var spaceRowHiddenCache: Boolean? = null

        /** true si la rangée de la barre d'espace est cachée (lu par le constructeur de clavier). */
        @JvmStatic
        fun isSpaceRowHidden(context: Context): Boolean =
            spaceRowHiddenCache ?: context.prefs().getBoolean(PREF_HIDE_SPACE_ROW, false).also { spaceRowHiddenCache = it }

        private fun setSpaceRowHidden(context: Context, hidden: Boolean) {
            spaceRowHiddenCache = hidden
            context.prefs().edit { putBoolean(PREF_HIDE_SPACE_ROW, hidden) }
        }

        /** Nombre de caractères à effacer : espaces de fin + mot ; sinon un seul symbole (ponctuation, emoji). */
        internal fun charsToDelete(text: String): Int {
            if (text.isEmpty()) return 0
            if (text.last() == '\n') return 1 // un retour à la ligne s'efface seul
            var i = text.length
            while (i > 0 && text[i - 1].isWhitespace() && text[i - 1] != '\n') i--
            val wordEnd = i
            while (i > 0) {
                val cp = text.codePointBefore(i)
                if (!isWordCodePoint(cp)) break
                i -= Character.charCount(cp)
            }
            if (i == wordEnd && i > 0) {
                // pas de lettre avant le curseur : on efface un seul caractère visible (emoji compris)
                val iterator = BreakIterator.getCharacterInstance()
                iterator.setText(text.substring(0, i))
                val previous = iterator.preceding(i)
                i = if (previous == BreakIterator.DONE) 0 else previous
            }
            return text.length - i
        }

        private fun isWordCodePoint(cp: Int): Boolean =
            Character.isLetterOrDigit(cp) || cp == '\''.code || cp == '’'.code
                || Character.getType(cp) == Character.NON_SPACING_MARK.toInt()

        /** true si [text] se termine par [word] précédé d'un début de texte ou d'un caractère hors mot. */
        private fun endsWithWord(text: String, word: String): Boolean {
            if (!text.endsWith(word)) return false
            val start = text.length - word.length
            return start == 0 || !isWordCodePoint(text.codePointBefore(start))
        }
    }
}
