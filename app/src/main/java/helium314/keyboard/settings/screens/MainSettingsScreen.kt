// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import helium314.keyboard.latin.BuildConfig
import helium314.keyboard.latin.R
import helium314.keyboard.latin.utils.JniUtils
import helium314.keyboard.latin.utils.SubtypeLocaleUtils.displayName
import helium314.keyboard.latin.utils.SubtypeSettings
import helium314.keyboard.settings.EmojiBubble
import helium314.keyboard.settings.FleksyChapter
import helium314.keyboard.settings.FleksyEntry
import helium314.keyboard.settings.FleksyPalette
import helium314.keyboard.settings.SearchSettingsScreen
import helium314.keyboard.settings.SettingsDestination
import helium314.keyboard.latin.utils.Theme
import helium314.keyboard.settings.initPreview
import helium314.keyboard.latin.utils.previewDark
import helium314.keyboard.settings.screens.gesturedata.END_DATE_EPOCH_MILLIS
import helium314.keyboard.settings.screens.gesturedata.TWO_WEEKS_IN_MILLIS

@Composable
fun MainSettingsScreen(
    onClickAbout: () -> Unit,
    onClickTextCorrection: () -> Unit,
    onClickPreferences: () -> Unit,
    onClickToolbar: () -> Unit,
    onClickGestureTyping: () -> Unit,
    onClickDataGathering: () -> Unit,
    onClickAdvanced: () -> Unit,
    onClickAppearance: () -> Unit,
    onClickLanguage: () -> Unit,
    onClickLayouts: () -> Unit,
    onClickDictionaries: () -> Unit,
    onClickBack: () -> Unit,
) {
    SearchSettingsScreen(
        onClickBack = onClickBack,
        title = stringResource(R.string.ime_settings),
        settings = emptyList(),
    ) {
        val enabledSubtypes = SubtypeSettings.getEnabledSubtypes(true)
        Scaffold(contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)) { innerPadding ->
            Column(
                Modifier.verticalScroll(rememberScrollState()).then(Modifier.padding(innerPadding))
            ) {
                // HeliFlick : réglages regroupés en chapitres colorés, avec une pastille par entrée
                Row(
                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    EmojiBubble("⌨️", FleksyPalette.gestures, 52)
                    Column {
                        Text("HeliFlick", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                        Text(
                            "Version ${BuildConfig.VERSION_NAME.substringBefore(" ")} · 100 % hors ligne",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) { KeyboardTestField() }

                FleksyChapter("Gestes et frappe", FleksyPalette.gestures) {
                    FleksyEntry("🖐️", FleksyPalette.gestures, "Les gestes en images",
                        "Espace, effacer, suggestions, symboles, emojis") {
                        SettingsDestination.navigateTo(SettingsDestination.FleksyGesturesHelp)
                    }
                    FleksyEntry("👆", FleksyPalette.gestures, "Gestes, barre d'outils et appui long",
                        "Sensibilité des glissements, taille de la barre, délais") {
                        SettingsDestination.navigateTo(SettingsDestination.FleksyToolbar)
                    }
                    FleksyEntry("🎯", FleksyPalette.gestures, "Calibration du toucher",
                        "Moins de lettres voisines tapées par erreur") {
                        SettingsDestination.navigateTo(SettingsDestination.FleksyCalibration)
                    }
                    FleksyEntry("✍️", FleksyPalette.gestures, "Raccourcis texte",
                        "Adresse e-mail, téléphone… depuis la barre d'outils") {
                        SettingsDestination.navigateTo(SettingsDestination.FleksyShortcuts)
                    }
                    if (JniUtils.sHaveGestureLib)
                        FleksyEntry("〰️", FleksyPalette.gestures, stringResource(R.string.settings_screen_gesture),
                            "Écrire en glissant d'une lettre à l'autre", onClickGestureTyping)
                }

                FleksyChapter("Langues et correction", FleksyPalette.languages) {
                    FleksyEntry("🌍", FleksyPalette.languages, stringResource(R.string.language_and_layouts_title),
                        enabledSubtypes.joinToString(", ") { it.displayName() }, onClickLanguage)
                    FleksyEntry("✅", FleksyPalette.languages, stringResource(R.string.settings_screen_correction),
                        "Correction automatique, suggestions, majuscules", onClickTextCorrection)
                    FleksyEntry("📖", FleksyPalette.languages, stringResource(R.string.dictionary_settings_category),
                        "Dictionnaires et mots ajoutés", onClickDictionaries)
                    FleksyEntry("🔢", FleksyPalette.languages, stringResource(R.string.settings_screen_secondary_layouts),
                        "Symboles, chiffres, téléphone", onClickLayouts)
                }

                FleksyChapter("Apparence", FleksyPalette.appearance) {
                    FleksyEntry("🎨", FleksyPalette.appearance, "Couleurs du clavier",
                        "Teinte du clavier et de la rangée du milieu") {
                        SettingsDestination.navigateTo(SettingsDestination.FleksyColors)
                    }
                    FleksyEntry("🖼️", FleksyPalette.appearance, stringResource(R.string.settings_screen_appearance),
                        "Thème, hauteur du clavier, taille du texte, image de fond", onClickAppearance)
                    FleksyEntry("🧰", FleksyPalette.appearance, stringResource(R.string.settings_screen_toolbar),
                        "Boutons de la barre d'outils", onClickToolbar)
                }

                FleksyChapter("Général", FleksyPalette.general) {
                    FleksyEntry("⚙️", FleksyPalette.general, stringResource(R.string.settings_screen_preferences),
                        "Vibration, son, rangée de chiffres, presse-papiers", onClickPreferences)
                    FleksyEntry("🛠️", FleksyPalette.general, stringResource(R.string.settings_screen_advanced),
                        "Sauvegarde, options expertes", onClickAdvanced)
                    // we don't even show the menu if data gathering phase ended more than 2 weeks ago
                    if (JniUtils.sHaveGestureLib && System.currentTimeMillis() < END_DATE_EPOCH_MILLIS + TWO_WEEKS_IN_MILLIS)
                        FleksyEntry("📊", FleksyPalette.general, stringResource(R.string.gesture_data_screen), null, onClickDataGathering)
                    FleksyEntry("ℹ️", FleksyPalette.general, stringResource(R.string.settings_screen_about),
                        "Version, licence, crédits", onClickAbout)
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }
}

@Preview
@Composable
private fun PreviewScreen() {
    initPreview(LocalContext.current)
    Theme(previewDark) {
        Surface {
            MainSettingsScreen({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})
        }
    }
}
