// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings.screens

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import helium314.keyboard.latin.R
import helium314.keyboard.latin.utils.BackButton
import helium314.keyboard.settings.FleksyPalette
import helium314.keyboard.settings.FleksySection

/** HeliFlick : aide illustrée des gestes (mêmes schémas que le README). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FleksyGesturesHelpScreen(onClickBack: () -> Unit) {
    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = { TopAppBar(title = { Text("Les gestes en images") }, navigationIcon = { BackButton(onClickBack) }) }
    ) { innerPadding ->
        Column(Modifier.padding(innerPadding).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            KeyboardTestField()
            HelpCard("🔤", "Sur les lettres", "Glissez vite et droit, n'importe où sur les lettres", R.drawable.fleksy_help_letters)
            HelpCard("⇧", "Maj, effacer et barre d'outils", "Glissez depuis la touche", R.drawable.fleksy_help_keys)
            HelpCard("😀", "Symboles, raccourcis et emojis", "Appui long sur une lettre : symboles, puis lettres spéciales",
                R.drawable.fleksy_help_symbols)
            FleksySection("↩️", "Rattraper une erreur", FleksyPalette.gestures) {
                Text("Mot effacé par erreur : glissez à droite juste après, il revient.", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(6.dp))
                Text("Mauvaise correction : glissez vers le haut pour retrouver le mot tapé.", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(6.dp))
                Text("Un doigt qui glisse lentement tape la lettre : aucun geste n'est déclenché.", style = MaterialTheme.typography.bodyMedium)
            }
            Spacer(Modifier.height(32.dp))
        }
    }
}

@Composable
private fun HelpCard(emoji: String, title: String, subtitle: String, @DrawableRes image: Int) {
    FleksySection(emoji, title, FleksyPalette.gestures, subtitle) {
        Image(
            painterResource(image), title,
            contentScale = ContentScale.FillWidth,
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)),
        )
    }
}
