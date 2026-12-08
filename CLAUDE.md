# HeliFlick : contexte pour Claude Code

Ce fichier reprend une longue discussion menée dans l'app Claude (octobre à décembre 2026). Claude Code le lit automatiquement.

## Le projet en bref
- **But** : remplacer le clavier **Fleksy** (abandonné en 2023) sur le Pixel 9 Pro (Android 17) de Steven. On garde les emojis récents (Unicode 17) et on reproduit les gestes de Fleksy.
- **Base** : fork de [HeliBoard](https://github.com/HeliBorg/HeliBoard) (GPL-3.0), renommé **HeliFlick**.
  - Identifiant : `io.github.brflsd.heliflick`.
  - Dépôt : `Brflsd/HeliFlick`, public.
- **Langues de frappe** : français, anglais, allemand, portugais.
- **Utilisateur** : Steven ne code pas lui-même (Android Studio il y a 7-8 ans). C'est Claude qui code ; Steven teste sur son téléphone et fait des retours, souvent avec des captures d'écran.
- **Langue** : on répond en **français**. On propose des idées et on pose les questions utiles avant de coder un changement ambigu.

## Compiler et publier
- **Pas de compilation locale nécessaire.** Le workflow `.github/workflows/build-heliflick.yml` compile à chaque push sur `main` (sauf `**.md` et `docs/**`).
- **Signature** : l'APK *release* est signée avec la clé tirée des secrets GitHub `SIGNING_KEYSTORE_B64` et `SIGNING_PASSWORD`.
  - L'alias de la clé est `swipelibre`, l'ancien nom du projet. **Ne pas le changer.**
  - Ne jamais committer de clé.
- **Vérifications automatiques** : la compilation vérifie la signature et que l'APK n'est pas déboguable.
- **Publication** : une Release `v1.<nombre de commits>` est créée, avec `HeliFlick-1.N.apk`.
  - Lien à donner à Steven : `https://github.com/Brflsd/HeliFlick/releases/latest`
  - Les mises à jour s'installent par-dessus la version précédente.
- **Suivi d'une compilation** : `gh run list -R Brflsd/HeliFlick --limit 1`, puis `gh run watch <id>`.
- **Synchronisation** : `sync-heliboard.yml` récupère HeliBoard chaque mois. En cas de conflit, il ouvre une issue.
- **Versionnage** : `versionCode = 100000 + nombre de commits` (propriété `-PswipeLibreBuild`).

## Code ajouté par rapport à HeliBoard
Toutes les modifications sont commentées en français (« Fleksy » / « HeliFlick »).

| Fichier | Rôle |
|---|---|
| `keyboard/PointerTracker.java` | Toute la détection tactile. Gestes sur les lettres : distance et durée réglables (`FleksySwipeSettings.kt` : 28 dp, ×1,4 à gauche, < 300 ms, axe principal ≥ 1,5 × l'autre) ; un toucher trop lent reste une frappe (`mFleksySwipeExpired`). `sFleksySwipeThreshold` (28 dp fixes) ne sert plus qu'à Maj, effacer et ABC. Gestes à deux pouces. Maj ↑ = emojis, Maj → = symboles (ou retour aux lettres). Effacer ↑ = Entrée/saut de ligne. ABC ↑ dans les emojis = lettres. Appui long en 2 temps (`startFleksySymbols` / `showFleksyAccents`). Changement de lettre pendant l'appui long, seulement sur la même rangée (`maybeSwitchPopupKey`). Doigt bloqué dans le panneau (`clampToPopupX/Y`). |
| `keyboard/FleksySwipeSettings.kt` | Durée maximale et distance minimale des gestes sur les lettres (réglages, valeurs mémorisées pour `PointerTracker`). |
| `keyboard/FleksyTouchCalibration.kt` + `KeyDetector.java` | Calibration du décalage horizontal du doigt : médiane de l'écart toucher / centre de la lettre attendue, pour chaque moitié du clavier (pouce gauche / droit), transition linéaire entre 25 % et 75 % de la largeur, ±12 dp max. Appliquée dans `KeyDetector.getTouchX` (clavier principal seulement, donc aussi aux coordonnées transmises à l'autocorrection). Touchers enregistrés depuis `PointerTracker.callListenerOnCodeInput` (position brute), espace / effacer signalés par `KeyboardActionListenerImpl`. Écran : `settings/screens/FleksyCalibrationScreen.kt` (32 mots, 25 touchers min. par côté, affiche les erreurs avant / après correction). |
| `keyboard/FleksyGestures.kt` | Actions : espace, point au 2e glissement à droite, effacer le mot (glisser à droite juste après le remet, pile de 10), parcours des corrections (haut = mot tapé puis ajout au dictionnaire, bas = suivante), masquer/afficher la rangée d'espace. Respecte le mode incognito. |
| `keyboard/KeyboardActionListener(.java, Impl.kt)` | Points d'entrée `onFleksySwipe`, `onFleksyTwoFingerSwipe`, `onFleksyNewlineOrEnter` (suit l'action IME du champ). |
| `keyboard/FleksyColors.kt` + `KeyboardView.java` | Couleur unie du clavier et teinte de la rangée du milieu, dessinées en bandes, sans fond de touche sauf à l'appui. |
| `keyboard/internal/keyboard_parser/KeyboardParser.kt` | Rangées étirées sur toute la largeur. Suppression de la rangée d'espace et de la touche espace dans les emojis quand elle est masquée. |
| `keyboard/internal/keyboard_parser/LayoutParser.kt`, `LocaleKeyboardInfos.kt` | Pas de touches accentuées sur le côté. Point et virgule sur l'appui long de « b ». |
| `latin/suggestions/SuggestionStripView.kt`, `FleksyToolbarPages.kt` | Barre d'outils en pages, changées par glissement horizontal : suggestions, édition, **chiffres (page par défaut)**, raccourcis texte, disposition. |
| `latin/suggestions/FleksyPreviewLine.kt`, `FleksyCorrectionDisplay.kt` | Fine ligne d'aperçu non cliquable sous la barre : [haut / 📖] mot [bas]. |
| `latin/suggestions/FleksyToolbarSizes.kt` | Hauteur de la barre, taille du texte, hauteur de la ligne d'aperçu (16 dp par défaut, 0 = masquée), délai avant les lettres spéciales. |
| `latin/LatinIME.java` | `onComputeInsets` compte la ligne d'aperçu, pour que le clavier ne recouvre pas le texte. |
| `settings/screens/Fleksy*Screen.kt`, `KeyboardTestField.kt` | Écrans de réglage : Couleurs, Barre d'outils et appui long, Raccourcis texte. Champ d'essai du clavier en direct. |
| `settings/FleksySettingsUi.kt`, `screens/MainSettingsScreen.kt`, `screens/FleksyGesturesHelpScreen.kt`, `preferences/Preference.kt` (`PreferenceCategory`) | Réglages lisibles : accueil en 4 chapitres colorés (Gestes et frappe, Langues et correction, Apparence, Général) avec pastilles emoji, page d'aide illustrée (`res/drawable-nodpi/fleksy_help_*.png`, copies de `docs/images/`), sections en cartes (`FleksySection`), titres de section HeliBoard en bandeau coloré. |
| `latin/settings/Defaults.kt` | Valeurs par défaut HeliFlick : appui long 500 ms, barre d'outils affichée automatiquement, toujours afficher les suggestions, correction automatique avancée. |

## État actuel et prochaines étapes
Dernière version publiée : **1.2545** (calibration du toucher ; 1.2544 : moins de faux gestes). Les issues du dépôt sont activées (8.12.2026) pour que la synchronisation HeliBoard puisse signaler ses conflits ; **la fusion HeliBoard échoue depuis novembre 2026** (conflits README, build.gradle.kts, LatinIME, SettingsValues, main_keyboard_frame.xml ; KeyboardSwitcher.java supprimé en amont) : à faire à la main.

Steven signale **des erreurs de frappe** qui le gênent. Un retour ergonomique a été rédigé à partir d'études (Palin 2019, Henze 2011, Azenkot & Zhai 2012, Gunawardana 2010, Hoggan 2008, Material 48 dp). Priorités proposées :
1. **Faux gestes** : un toucher lent est pris pour un glissement (espace, ou mot effacé).
   - N'accepter qu'un glissement rapide (< ~300 ms) et droit.
   - Seuil plus grand pour glisser à gauche (effacer).
   - Réglage de sensibilité.
   - Annuler l'effacement par un glissement inverse.
2. **Appui long trop disruptif** : la bascule complète en symboles est coûteuse si on tient une touche un peu longtemps.
   - Soit un panneau près du doigt, soit une annulation en relâchant sur la lettre d'origine.
3. **Géométrie des touches** : augmenter la hauteur du clavier ; option pour revenir au décalage classique des rangées.
4. **Calibration personnelle** du décalage du doigt (plus lourd à coder).
5. **Vibration** : vérifier qu'elle est activée et courte.
6. **Autocorrection multilingue** : configurer les langues secondaires de chaque disposition.
7. **Option de fines séparations** entre les touches (hypothèse, pas d'étude solide).
8. **Journal de diagnostic local** : effacements juste après une frappe, gestes annulés, bascules en symboles. Aucun envoi de données.

**Réponse de Steven (8.12.2026)** : surtout (a) une lettre voisine à la place de la bonne, et (b) des espaces ou mots effacés sans le vouloir.
- (b) traité : glissement rapide et droit uniquement, seuil plus grand à gauche, réglages durée/distance, annulation de l'effacement par un glissement à droite. **À faire tester par Steven.**
- (a) précisé par Steven : surtout **la lettre à côté sur la même rangée**. Traité par la calibration horizontale (piste 4). **À faire tester** : si la mesure ne montre pas de décalage net, essayer le décalage classique des rangées (rangée du milieu étirée à 9 touches dans `KeyboardParser`) ou de fines séparations.
  - **Résultat de la calibration (8.12.2026, 1.2545)** : pouce gauche 0,4 mm à droite, pouce droit 1,0 mm à gauche ; 16 touchers hors de la lettre sur 196 (~8 %), 18 avec la correction : **pas de biais régulier**, erreurs dispersées. Correction supprimée par Steven.
  - Steven confirme que la **correction automatique rattrape** ces lettres voisines à l'espace : (a) n'est plus prioritaire.
  - Observé pendant la calibration : « jard8n » — le pouce a touché le **8 de la barre des chiffres** (page par défaut) au-dessus du « i ». Piste si Steven voit souvent des chiffres dans ses mots : pendant la saisie d'un mot, un toucher en bas de la barre des chiffres = lettre en dessous, ou autre page par défaut.
  - Idée non faite : afficher dans la calibration les paires de lettres confondues (« i → o : 4 fois »).

## Règles à respecter
- Aucune permission Internet. Rien ne doit sortir du téléphone.
- Ne pas présenter HeliFlick comme officiel : ce n'est ni HeliBoard ni Fleksy (voir le README).
- Ne pas signaler de problème au projet HeliBoard (voir `AI_USAGE.md`).
- Captures annotées des gestes : `docs/images/` (utilisées dans le README).
