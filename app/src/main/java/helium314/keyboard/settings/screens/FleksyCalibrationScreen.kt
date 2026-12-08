// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import helium314.keyboard.keyboard.FleksyTouchCalibration
import helium314.keyboard.latin.utils.BackButton
import helium314.keyboard.settings.FleksyPalette
import helium314.keyboard.settings.FleksySection
import java.util.Locale
import kotlin.math.abs

/** Mots à taper : toutes les lettres, sans accents, répartis sur tout le clavier. */
private val CALIBRATION_WORDS = listOf(
    "bonjour", "maison", "famille", "village", "voiture", "quatre", "jardin", "exemple",
    "kiwi", "wagon", "zone", "hiver", "phrase", "journal", "question", "fourchette",
    "table", "montagne", "bureau", "chocolat", "sujet", "glace", "yaourt", "parking",
    "travail", "demain", "lundi", "musique", "fromage", "kayak", "pizza", "whisky",
)

/**
 * Calibration du toucher : on tape des mots imposés, HeliFlick mesure de combien chaque pouce
 * touche à gauche ou à droite des lettres, puis propose de corriger ce décalage.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FleksyCalibrationScreen(onClickBack: () -> Unit) {
    val ctx = LocalContext.current
    var wordIndex by remember { mutableIntStateOf(0) }
    val samples = remember { mutableStateListOf<FleksyTouchCalibration.Sample>() }
    var message by remember { mutableStateOf<String?>(null) }
    var text by remember { mutableStateOf("") }
    var finished by remember { mutableStateOf(false) }
    var applied by remember { mutableStateOf(
        FleksyTouchCalibration.leftBiasDp(ctx) to FleksyTouchCalibration.rightBiasDp(ctx)) }

    // les touchers du mot en cours, envoyés par le clavier
    DisposableEffect(Unit) {
        val taps = ArrayList<FleksyTouchCalibration.Event.Tap>()
        FleksyTouchCalibration.listener = listener@{ event ->
            if (finished) return@listener
            when (event) {
                is FleksyTouchCalibration.Event.Tap -> taps.add(event)
                FleksyTouchCalibration.Event.Reset -> taps.clear()
                FleksyTouchCalibration.Event.Separator -> {
                    if (taps.isEmpty()) return@listener
                    val word = CALIBRATION_WORDS[wordIndex]
                    val result = FleksyTouchCalibration.samplesFor(word, taps)
                    taps.clear()
                    if (result == null) {
                        message = "Nombre de lettres différent de « $word » : recommencez ce mot."
                    } else {
                        samples.addAll(result)
                        message = null
                        text = ""
                        if (wordIndex + 1 >= CALIBRATION_WORDS.size) finished = true else wordIndex++
                    }
                }
            }
        }
        onDispose { FleksyTouchCalibration.listener = null }
    }

    val analysis = FleksyTouchCalibration.analyze(samples)

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = { TopAppBar(title = { Text("Calibration du toucher") }, navigationIcon = { BackButton(onClickBack) }) }
    ) { innerPadding ->
        Column(Modifier.padding(innerPadding).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            FleksySection("📝", "Comment faire", FleksyPalette.general) {
                Text(
                    "Tapez chaque mot normalement, à deux pouces, sans chercher à être précis, puis glissez à droite " +
                        "(ou tapez espace). Ne corrigez pas les fautes : elles font partie de la mesure. " +
                        "Si vous vous trompez de nombre de lettres, effacez et recommencez le mot.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }

            FleksySection("🎯", if (finished) "Résultat" else "Mesure", FleksyPalette.gestures) {
                if (!finished) {
                    Text("Mot ${wordIndex + 1} sur ${CALIBRATION_WORDS.size}", style = MaterialTheme.typography.labelLarge)
                    LinearProgressIndicator(
                        progress = { wordIndex.toFloat() / CALIBRATION_WORDS.size },
                        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    )
                    Text(
                        CALIBRATION_WORDS[wordIndex],
                        fontSize = 32.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                    OutlinedTextField(
                        value = text,
                        onValueChange = { text = it },
                        label = { Text("Tapez le mot ici") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    message?.let {
                        Spacer(Modifier.height(8.dp))
                        Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                    }
                    Spacer(Modifier.height(8.dp))
                    Text("${samples.size} touchers mesurés", style = MaterialTheme.typography.bodySmall)
                    if (analysis?.isReliable == true) {
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(onClick = { finished = true }) { Text("Assez de mesures : voir le résultat") }
                    }
                } else {
                    Text("Mesure terminée", style = MaterialTheme.typography.titleLarge)
                }

                if (finished && analysis != null) {
                    Spacer(Modifier.height(16.dp))
                    ResultView(analysis)
                    Spacer(Modifier.height(16.dp))
                    if (analysis.isReliable) {
                        Button(onClick = {
                            FleksyTouchCalibration.save(ctx, analysis.leftDp, analysis.rightDp)
                            applied = analysis.leftDp to analysis.rightDp
                        }) { Text("Appliquer la correction") }
                    } else {
                        Text(
                            "Pas assez de touchers de chaque côté (${FleksyTouchCalibration.MIN_SAMPLES_PER_SIDE} minimum) : " +
                                "recommencez la mesure.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }

            FleksySection("⚙️", "Correction actuelle", FleksyPalette.languages) {
                Text(
                    if (applied.first == 0f && applied.second == 0f) "Aucune"
                    else "Pouce gauche : ${describe(ctx, applied.first)}\nPouce droit : ${describe(ctx, applied.second)}",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        samples.clear(); wordIndex = 0; finished = false; message = null; text = ""
                    }) { Text("Recommencer la mesure") }
                    if (applied.first != 0f || applied.second != 0f) OutlinedButton(onClick = {
                        FleksyTouchCalibration.clear(ctx)
                        applied = 0f to 0f
                    }) { Text("Supprimer") }
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "Les touchers ne sont gardés qu'en mémoire pendant la mesure ; seul le décalage final est enregistré. " +
                    "La correction s'applique immédiatement, y compris pendant une nouvelle mesure (qui reste faite sans correction).",
                style = MaterialTheme.typography.bodySmall,
            )
            Spacer(Modifier.height(32.dp))
        }
    }
}

@Composable
private fun ResultView(result: FleksyTouchCalibration.Result) {
    val ctx = LocalContext.current
    Text("Pouce gauche : ${describe(ctx, result.leftDp)} (${result.leftCount} touchers)", style = MaterialTheme.typography.bodyLarge)
    Text("Pouce droit : ${describe(ctx, result.rightDp)} (${result.rightCount} touchers)", style = MaterialTheme.typography.bodyLarge)
    Spacer(Modifier.height(8.dp))
    Text(
        "Touchers à côté de la bonne lettre : ${result.missesBefore} sur ${result.total} ; " +
            "avec la correction : ${result.missesAfter}.",
        style = MaterialTheme.typography.bodyLarge,
    )
    if (result.missesAfter >= result.missesBefore)
        Text(
            "La correction n'aide pas : vos erreurs ne viennent pas d'un décalage régulier. Inutile de l'appliquer.",
            style = MaterialTheme.typography.bodyMedium,
        )
}

/** « 1,2 mm trop à droite », « centré »… */
private fun describe(ctx: android.content.Context, dp: Float): String {
    val mm = FleksyTouchCalibration.dpToMm(ctx, dp)
    if (abs(mm) < 0.2f) return "centré"
    val value = String.format(Locale.FRANCE, "%.1f", abs(mm))
    return "$value mm trop à ${if (mm > 0) "droite" else "gauche"}"
}
