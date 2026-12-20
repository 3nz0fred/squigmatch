# Task 5 report: Android visual completion, bottom bar, Material seam, task 4 carry-ins

Tests: 599 Kotlin (app 307, shared 240, desktop 52), 0 failed. Brief's full check (cleanTestDebugUnitTest testDebugUnitTest :shared:desktopTest :desktop:desktopTest assembleDebug, --no-build-cache) passes with fresh XML. Not run on a device (rules).

## 1. Inventory: Material still on the Match tab (and what it opens)
Checked every import of `androidx.compose.material3` under :shared match/ui and ui/components, plus the :app pieces Match reaches.
- Already on Sm (task 3): Browse (BrowseScreen), curve colours (ColourSheet), target curves (TargetCurvePicker), import question, save-preset dialog, profiles dialog, export (Save/Copy/format via the shared view model), rig converter, fit/shape cards, result card.
- Material that remains inside those, deliberately: `ModalBottomSheet` (the sheet container, coloured with Sm tokens), `DropdownMenu` (inside SmDropdown, coloured with tokens), `Icon`, `Text` in SmText/tooltips, and the progress indicators (`LinearProgressIndicator`/`CircularProgressIndicator`, all given `t.acText`/`t.s3` colours). The shared Material3 has no Expressive/wavy variants and Sm has no progress control, so these stay.
- `ExportActions` / `ExportSheet` (:app) are NOT on the Match tab any more: only the EQ Editor's export sheet uses them. They belong to the Editor restyle (phase 5).
- The snackbar (Material `SnackbarHost`, used on Match and every other tab) was the one Match-visible Material piece still unthemed. It reads Material's inverse roles, so the bridge below now covers it app-wide (no per-screen change).
- Settings (opened from Match's gear) is its own Material screen; it follows the bridge and is restyled in phase 7.
Result: nothing on the Match tab needed a new Sm component; the remaining work was the bar and the seam.

## 2. Bottom bar (matches phone.html)
New shared `SmBottomBar(items: List<SmNavItem>, selected, onSelect)` in `ui/components/SmNav.kt`; Android's App.kt composes it (inside `SmAppTheme`) in place of Material `NavigationBar` and `GlassSurface`.
- phone.html values: 56x30 dp pill radius 15 with icon, 11.5 sp semibold label 4 dp below; chosen = `acs` pill + `onAcs` icon + `tx` label; others `tx2`; fill `s1` (Flat) or `s1` at 0.78 (Light) / 0.72 (Dark) over the Haze tint (Glass); 1 px `line` along the top; gesture inset inside the bar.
- Each tab is the full width of its fifth, at least 64 dp high (hit area well over 48 dp), `Role.Tab`, selected state, focus ring and hover/press fills.
- Tab order now follows phone.html: Match, Compare, Editor, Device, Presets (the bar only; `Route.entries` order and its test are unchanged). Flag: Presets and Device swapped relative to before. One-line revert in `BAR_TABS` (App.kt) if you want the old order.
- Icons kept (AutoFixHigh, ShowChart, Tune, Usb, LibraryMusic).

## 3. The seam with the Material tabs: decision = bridge
`SmTokens.bridge(base: ColorScheme)` (SmTokens.kt) returns the app's Material scheme with these roles replaced from the tokens: primary/onPrimary, primaryContainer and secondaryContainer (+on), background/onBackground, surface/onSurface/onSurfaceVariant, surfaceVariant, surfaceDim/Bright/Tint, the five surfaceContainer roles, outline/outlineVariant, error, and the inverse roles (snackbar). Tertiary and the error/tertiary containers stay as the theme made them.
Layering: Material card roles (Low, Container) = pane `s1`; High = `s2`; Highest = `s3` in dark modes but `s2` in Light (the first render showed Light's `s3` is exactly the window colour, so High/Highest cards disappeared; fixed and asserted by a test that no card role equals the window colour).
`SquigMatchTheme` (Theme.kt) now computes the style/appearance first and builds `MaterialExpressiveTheme(colorScheme = bridgedScheme(base, appearance))`, so every Material screen (Compare, Editor, Presets, Device, Settings, sheets, snackbars) takes the same Sm colours in every mode and material, including the wallpaper (Material You) seed, which `smAppearance` already derived. `schemeFor`/`blackened` are untouched (their tests unchanged). Settings' theme editor previews are unaffected (they build their own scheme).
Not bridged: shapes, typography and Glass cards on those screens (they keep GlassCard/Haze); only colours cross the seam.

## 4. T1.6 (Save/backup boxes): outcome
I could not pin down which page the user means: there is no page with that name in the code (grep for save/backup finds only Device "Restore backup"/slot backup, the Editor and Match export Save, and Settings profiles). I checked the Device write/backup area and the Settings profiles/Appearance cards: every box there takes Material roles with rounded shapes (no hard-coded colours), so the bridge makes them take the theme; the stand-in render below shows it. One genuinely square, solid box exists in the Editor's graph panel (`EqEditorScreen.kt:419`, `Surface(color = surface, tonalElevation = 1.dp)` with no shape in non-Glass style); it now takes the Sm surface colour but is still square. I did not change it (layout risk, and it is the Editor, phase 5) and could not confirm it is the one the user meant. Needs the user (or a device screenshot) to confirm which page; if it is the Editor's, give that Surface `MaterialTheme.shapes.large` (one line).

## 5. Render tests (`AndroidSeamRenderTest`, :desktop desktopTest) at 390x844
The :app screens are androidx (not Compose Multiplatform) and cannot be rendered in :desktop, so: the Match page is the REAL shared `MatchScreen` over real view models and a canned bridge, with the REAL shared `SmBottomBar`; the "other tab" and "Save/backup" pages are STAND-INS built from the same Material parts those screens use (Card, ListItem, Switch, chips, buttons, Surface with the Device screen's roles), under the bridged scheme. They show what the bridge does to those parts, not their layout. Each stand-in also has a `-before` render (stock Material scheme) for comparison. PNGs in `.design/overhaul/phase3/`; I opened every one.
- `android-match-bar-{dark-glass,light-flat,black}.png`: Match top of page, floating Fit bar, then the bottom bar. Seen: five tabs, Match pill filled with the signal's tonal colour, labels legible in all three; bar clearly separated by the top line; floating Fit bar sits just above the bar with no overlap. Dark+Glass bar is a plain tint here (offscreen Haze does not blur), so real glass depth can only be judged on a device.
- `android-seam-compare-*.png`: Material page with cards, chips, three buttons, switches, snackbar. Seen: cards, buttons, chips, switches and the snackbar share the Match colours and the same bar; Light+Flat cards visible on the grey window after the layering fix; `-before` shows the stock purple and a pale snackbar.
- `android-backup-*.png`: Device-style slot card, Restore backup, result boxes. Seen: card and slot boxes are rounded and theme-coloured in all three; the green/red result boxes are the secondary and error containers (blue-grey and red) and the "Slot 3" box is the old tertiary (pinkish) because tertiary is not bridged.
Assertions: images are 390x844 and not blank; the bridge changes the Material page; bridge role equalities (incl. every card role differs from the window colour); the bar has five `Role.Tab` nodes in order, one selected, each at least 48 dp, click reports the key.

## 6. Task 4 carry-ins
1. Output bar (MatchWide.kt): visible labels "Push to APO", "Send", "Edit EQ", "Save preset"; contentDescriptions "Push to Equalizer APO", "Send to device", "Edit in the EQ editor", "Save as preset"; tooltips "<name> \u2013 Phase 7" (Phase 5 for the editor). To make a text button accept a description, `SmButton` now applies `contentDescription` whenever it differs from the text (before: only icon-only). Two existing callers benefit ("Delete <profile name>", "Clear text"). Tests updated: disabled/state-description per control, visible labels, and `theOutputBarIsOneRowAt1440x900` still passes with the longer labels.
2. Hero search hits: close on a press outside the field and list (a `PagePress` watcher on the wide page, initial-pass, non-consuming) and when the field loses focus; typing a new query or focusing the field opens them again (the search text is kept). Tests: `theHeroSearchHitsCloseOnAPressOutsideAndOpenAgainOnTyping`, `theHeroSearchHitsCloseWhenTheFieldLosesFocus`.
3. `SmSearchField` passes `label` to the field as its description only when there is no SmLabelled caption (the hint still names the hero field). Test: `theSearchFieldIsNamedOnceNotTwice`.
4. "Remove converter": the page button was already Plain; the Primary-styled one was the confirm button "Remove" in the question dialog. It is now Plain (as Android's text button). Interpretation flagged: if you meant the page button, it was already neutral. No new test (dialog flow is not reachable without the converter engine states).
5. Phone Enter-picks-first-hit / Escape-clears: untouched.

## Concerns
- T1.6 page unidentified (section 4); one square Surface remains in the Editor graph panel.
- Android Glass look of the bar is Haze-less in offscreen renders; check on a device. The bar uses `smGlass()`, which blurs only when a Sm backdrop with a Haze source is above it (the Match page has one; on other tabs the bar is the 0.72/0.78 tint over the app's own glass backdrop).
- Bar order (Device before Presets) is a visible change.
- Material stand-ins are not the real Compare/Device screens; those need a device or an androidx screenshot test to verify for real.
- Settings/Compare/Device/Editor keep their own shapes and Glass cards; only colours are bridged (full restyle phases 4 to 7).
