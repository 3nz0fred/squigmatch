# Changelog

Every release of SquigMatch is listed here, newest first. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/).

Version numbers are `MAJOR.MINOR.PATCH`:

- **PATCH** (7.1.0 → 7.1.1): bug fixes only.
- **MINOR** (7.1.x → 7.2.0): new features; your saved lists and settings keep working.
- **MAJOR** (7.x → 8.0.0): changes that break saved settings, file formats or command-line options.

Versions 1.0.0 to 6.5.0 were the original single-file prototype, all made on 24 October 2026. They are kept
short at the end of this file (no copy of a 2.x was kept). 7.0.0 is where this repository's code begins.

## [Unreleased]

- The Windows preview remembers the USB list filter. Its EQ write preview offers a suggested or typed slot name and keeps the current name when left blank.
- First-time Windows preview imports now keep custom graph colours and flat EQ layouts from the Qt editor. The preview also brings over valid custom fitting limits when its own list is untouched.
- Command-line use of the single-file Python script no longer requires PyQt6 or pyqtgraph. A separate Windows console build is available from source with `--headless-cli`.

- Windows preview upgrades now remove obsolete Java runtime files along with old application files.

- The Windows preview now includes Java Access Bridge for users who enable it in Windows.

- Windows Browse shows more results at once and lets you page through every match without narrowing the filters.

- The Windows preview and its shortcuts now use the same taskbar identity, separate from the Qt app.

- The Windows preview checks the list of saved files before restoring a backup. If a listed file is missing or another data file was added, it leaves your current data alone.

- The Windows preview keeps earlier backups and unrelated folders when rotating its own backups. Copying trial data leaves pending restores and downloaded updates behind.
- If the saved import record is damaged or newer than the app understands, the Windows preview pauses the import so deleted items stay deleted.
- Windows preview updates accept only the Compose installer.
- Match uses the final polished fit for the last progress reading and keeps full precision until it displays the error by frequency range.

- The Windows preview installer passed install, upgrade and uninstall checks on GitHub and locally. The checks also verified the installed notices and privacy guide.

- Compare keeps drawing the graph when both channels match exactly or no measurement rig is selected.
- The Windows preview starts faster and uses less memory in local tests with repeated EQ fits.
- The Windows preview installer is smaller because it bundles only the Material icons the app uses.
- Use Browse to change favourites and Mine or load a row directly as source or target.
- In the Windows preview, search device presets, save a support dump or open a write preview in the editor. Editing cancels the pending write.
- The Windows preview stops Listen after wake or a display change and releases idle Bluetooth connections.
- Windows Settings can open the folder containing the size-limited error log. Startup failures show a message.

- In Compare, switch variants in place. On Windows, Ctrl or Shift selects measurements to stack in Match. Right-click opens curve actions.

- Choose a test signal or your own audio file directly in the Windows preview Listen controls.

- Select a fitted value in the Match filter table to change its type, frequency, gain or Q. Preference rows stay read-only.

- Windows preview and Android Settings can build a 711 to 5128 converter from two public measurement databases. You review the result before installing it.

- In the Windows preview, Settings now lets you restore a version backup on the next launch. You can cancel before restarting.

- In Match and Compare on the Windows preview and Android, hover to read levels, use the mouse wheel to zoom frequency or Ctrl+wheel to zoom dB, drag to pan across frequencies and double-click to reset.
- The Qt window closes promptly when a startup update or device list check is waiting for the network.

The engine preview branch includes a standalone Compose package check and optional Windows startup and memory measurements for both desktop apps.

The usual Windows installer and portable executable still run the Qt app. The separate Windows preview installer
(`SquigMatch-Desktop-Setup.exe`) installs Compose alongside Qt. It includes the privacy guide,
component notices and Java module licences.
Most desktop interface changes below apply to the preview. All fixes in 9.1.2 and 9.1.3 are included.

### Added
- **Own data folder for the new Windows app**: it keeps its settings in `%APPDATA%\SquigMatch`, apart from the current app's, and offers once to copy what you saved in the trial version. After an update it first keeps a copy of your files from the version before (the last three copies stay). A version that is too old for your saved data says so and changes nothing.
- **Device EQ over Bluetooth for more FiiO models**: among others the BTR7, BTR13, BTR15, BTR19, BTR25, K7, K9, K13, Q7, Q15, BT11, Air Link, EH11, EH13, SA1, FW3, FW5 and UTWS5. The BTR17 and Retro Nano now have full bands and all their user slots. Most of these are not tested on a real device yet; every write is backed up, read back and checked.
- **Device EQ over USB for Moondrop DACs** (Dawn Pro 2, Moonriver 3, FreeDSP Pro and Mini, Rays, Marigold, DHA15, MM3A, GM01 Pro and others) and more FiiO, SnowSky and JadeAudio models. Not tested on real devices yet.
- **Slot names and slot choice**: on devices that can store a name for a slot, SquigMatch shows it and can set it (Auto, Manual or Off). The Fit window lists every writable slot and writes to the one you choose.
- **New EQ tab, on Windows (the new app) and Android**: start from your fit, a saved or online EQ, a file, pasted text or a blank EQ; pick one of 14 shapes with its own strength; set six tone sliders (tilt, bass, warmth, voices, treble, low volume); then fine-tune bands. Shapes and tone sit on top of your own bands and never overwrite them, and "Turn into bands" makes them ordinary bands. The graph shows the result as a thick line and your own bands as a thin one. This replaces the ready-made shapes with Apply, Reverse and Add on top.
- **Wavelet files in the EQ tab** (Android and the new Windows app): import or paste Wavelet (GraphicEQ) text. The curve is turned into up to 12 bands, the app says how close it is, and you can cancel while it works.
- **EQ editor on the PC**: "Zero all gains" and "Clear all bands" (which asks first), each taken back by one Undo; Ctrl+Z undoes, Ctrl+Y or Ctrl+Shift+Z redoes.
- **Band menu and your own band colours on the PC**: right-click a band (on the graph, a fader, a knob or its number in the table) to change its type, turn it off, duplicate or delete it; "Edit colours…" makes, changes and deletes colour schemes, the same ones the current PC app shows.
- **Icon on the PC**: the new Windows app shows the SquigMatch icon on its shortcut, window, taskbar and title bar.
- **Your own colour themes on the PC**: make, edit, duplicate and delete themes from Settings, with the window showing the theme as you change it; Cancel puts the old look back. A theme of your own is kept after a restart, and if it cannot be found you are told that Ocean is shown instead.
- **Push to APO on the PC**: choose which output the profile is for and give it a name; what will change is shown again after each change, and if it changes before you confirm (another window, say), nothing is written and you are asked again. A folder you chose without a config.txt is refused.
- **Equalizer APO profiles in Settings on the PC**: see which output uses which profile, remove one (it asks first, and works for outputs that are unplugged), and choose Equalizer APO's config folder if it is not where it is expected. Outputs with the same name are told apart.
- **Your settings come along to the new Windows app**: the first time it starts it copies the start-up defaults, profiles, look, colour themes and update settings of the current app, and also your lists, presets, recent EQs, saved comparisons, the comparison you had open, band colours, device slot names and the EQ in the editor. It says what it copied. Anything you already set in the new app stays, and the current app's files are not changed.
- **All start-up defaults on the PC**: Settings now also has the device, Max out and "Add preferences as filters", any band count from 1 to 100, and your profiles. Android has the same page, and both can go back to no default device ("First in the list").
- **About and updates on the PC**: Settings shows the version, licence, GitHub page, Stable or Beta, "Check for updates on start", Check now and the supported-device list. A newer version is told quietly in the title bar.
- **Updates inside the new Windows app**: when it was installed with its installer, Settings can download a newer version and then "Restart and update". The download can be cancelled, is checked against SquigMatch's signature, and is never started while a device or Equalizer APO is being written. Nothing is downloaded or installed unless you press the button. A copy that was only unpacked opens the release page instead.
- **Preset library on the PC**: import a whole library file as well as a single preset, export the library or the favourites, export one preset for Equalizer APO, AutoEQ or Wavelet, show only IEM or headphone presets, see what an online search is doing, and be told when a file cannot be opened.
- **Colour theme editor**: a Randomise button picks a new colour and style. A theme whose text would be hard to read says so, and cannot be saved or used.

### Changed
- **Defaults you have not set** now show what the app really starts with, not the current settings (Android). Deleting a profile on the PC asks first, and a profile that could not be loaded says why.
- **EQ tab opens faster on the PC**: the graph comes first and the side panels right after, instead of the window standing still until all of it is ready.
- EQ fitting runs faster, including when a device accepts only peaking filters. Both Windows apps now default to one OpenBLAS thread and respect an existing `OPENBLAS_NUM_THREADS` setting.
- **Push to APO on the PC**: where Windows does not let SquigMatch write to Equalizer APO's folder, it says nothing was changed and offers to continue as administrator; closing waits while Windows is asking.
- **Push to APO on the PC**: a profile named "config" (Equalizer APO's own settings file) is now refused with the reason, instead of being saved under another name.
- **EQ editor on the PC**: presets and files, export, band colours and shapes are all in one column, with a Presets library button and Save as preset.
- **EQ editor on the PC**: "Show pair" draws Source + EQ and the target from your match; "Avoid clipping" is now a switch; the peak and clipping status stays when a message appears.
- **Device EQ on the PC**: your writable slots come first, with Edit in EQ editor, Copy EQ and Paste EQ (pasting never writes on its own), numbered band dots on the graph, and Undo and Restore backup at the bottom.
- **Device EQ on the phone**: the new layout. A device card with the EQ switch and your devices (one that is off says so), a row of slot chips with locked presets marked, the graph, and a write button that stays at the bottom, names the slot it writes to and says why when it cannot. Slot actions, every slot's curve, quick load, the band table, DAC settings and diagnostics follow. TalkBack reads out the slot, the preset and which slot is playing.
- Presets and dialogs: clearer band table and preset kinds; larger small print in device dialogs on the phone.
- **Match on the PC**: no search boxes above the sides (Browse opens ready to type, and the title bar search picks a model as Source or Target); each side has reviewer, rig and variant chips and a More button with the saved lists, the average, Every reviewer and target curves.
- **Match results**: all seven regions show the dB needed and the error left, the error by number of bands is always shown, filters sit in a grid with Q, and the columns end on one line.
- **Send buttons** name the connected device ("Send to KA15"), and Listen sits at the right end of the output bar with "level-matched" shown.
- **Match on the phone**: the IEMs / Headphones switch is in the top bar so the graph is on the first screen, the pick card shows reviewer, rig and variants, the floating bar has a play button, and the long explanations under Fit settings are behind "What these settings do".
- **Shared look**: text has normal letter and line spacing; segmented choices fill their box; in light themes curves and selection outlines use the darker tone, so they show on white, and filled buttons, switches and band dots are a deep tone with white on it.
- **Match graph**: quieter legend chips with line swatches, a duller EQ colour than Source + EQ, a dashed source curve, region names above the plot and an "EQ and error" label.
- **Phone**: Match and Compare have their own icons in the bottom bar, the floating bar is solid and its buttons are pills.
- **Title bar**: the search box shows its whole hint or just "Search", and the status dot appears only for a problem.
- **Compare**: the lower EQ graph marks both ends of its scale, and its caption is never cut off.
- **Compare, one colour per curve**: the curve list, the graph and the ranked results use the same colour for a curve, and the list shows every match on the graph with how far apart it is.
- **Compare graph controls**: Level, Smooth, L / R / Avg and a new Baseline switch stay above the graph while Find similar results show; "Back to Compare" takes the matches off the graph without throwing the results away.
- **Find similar**: the base is shown large with a Change button, the range is one row (More has every band and custom Hz), the ranked rows are smaller so eight fit, and names are written in full.
- **Compare export**: PNG of the graph (twice screen size, with title and legend) and a squig.link button; the bar says which curve is A and which is B.
- **Compare on the phone**: Find similar comes first, then the graph and the matches, with a floating Match A to B button. A curve now goes to IEMs or Headphones by its own kind, as on the PC.
- **Avoid clipping** never makes anything louder: it only lowers the preamp below the one your EQ had, and never above 0 dB. Switching it on can be undone, and Restore brings back the loaded preamp. The phone's "Avoid clipping" button follows the same rule.
- **Variant names** that do not fit in one box are shown as separate buttons on the PC, and as one button that opens the list on the phone, so every name can be read. Other segmented choices move to a second line instead of squeezing an option.
- **Find similar** has a "Clear results" button that empties the ranked list and keeps your curves.
- **Export PNG** shows "Saving…" while it works and no longer freezes the window while compressing the picture.
- **Device EQ** shows the Q range of the connected device.
- **EQ editor on the PC**: the export and band colour sections are tighter, so EQ shapes starts on the first screen at 1440 x 900.
- On the PC the start-up status no longer says "Search below", and "Add as separate filters" has its explanation as a tooltip again.

### Fixed
- **Package check of the new Windows app**: it no longer reports a wrong fit on processors that reach the same EQ with slightly different filters.
- **Renamed Bluetooth devices**: a BTR13, BTR15, BTR17, Q15 or Retro Nano is now recognised by its Bluetooth address, so it still works after you give it another name. Other models still go by name.
- **FiiO over USB: each slot shows its own EQ**: the BTR17 needs about half a second after a slot change, and SquigMatch read it sooner. Every slot then showed the EQ that was playing, and the backup made before a write to another slot could hold the wrong EQ. SquigMatch now waits a second on every FiiO model that hasn't been seen to be faster, and forgets the slot copies it read too early. Reading all slots takes longer.
- **FiiO over USB**: the BTR17, BTR19 and BTR25 are saved with the same command as the other models. The one used before is FiiO's factory reset; SquigMatch now refuses to send it.
- **FiiO over USB**: user slots, "EQ off", band counts, the Q range and the pauses between commands now follow FiiO's own app. The K15, K17, K17 R2R, K19 and KG13 use other protocols, so they are listed as not supported yet; so are the BT11 and Air Link in USB modes that have no EQ.
- **JCally JM12, Moondrop CHU II DSP, Kiwi Ears Allegro Mini, AD1 and AD1 Pro**: these restart after each save. SquigMatch now waits for them, connects again and checks the EQ, instead of showing an error although the EQ was saved. On Android you may have to allow USB access again. The JM12's EQ is also checked before it is saved.
- **EQ can no longer be written on more DACs SquigMatch got wrong**: WalkPlay DACs with USB product ids 2000–20FF and 2300–23FF use another protocol. Kiwi Ears Allegro Pro, Tanchjim One DSP and other unnamed DACs with USB id 31B2:0111 may store frequencies differently, which would put every band an octave off. They are still listed, with the reason.
- **Tanchjim Stargate II**: the gain, Q and pre-gain limits are those of Tanchjim's app, and its second USB id is recognised.
- A FiiO device that reports more bands than expected is left alone, instead of having only part of its EQ backed up.
- **Listen**: no more loud thump or clicks when the EQ changes to a very different one while playing (Windows and Android).
- **Device EQ**: a blank EQ in the editor is no longer offered before your fit.
- **EQ editor**: Restore leaves "Avoid clipping" as you set it; Undo and Restore bring back the EQ's name as well (the new Windows app); clicking in and out of Preamp changes nothing.
- **Preset library import**: importing the same library file again no longer adds copies of presets you renamed or edited, or of presets in a file without ids.
- **Presets with more than 12 bands** (some online and imported ones) can be copied and exported on Android and in the new Windows app; this used to fail.
- **Push to APO as administrator**: a profile or folder name with a quote mark in it (such as the curly apostrophe in “Bob’s”) no longer breaks the write, and a crafted name can no longer run commands with administrator rights.
- **Push to APO on the PC**: when the administrator write fails or takes too long, the message says where the dated copies of your earlier files are.
- **Colour themes**: saving over the theme in use with the name typed in other capitals keeps it chosen.
- **Compare on the PC**: your comparison comes back after the engine restarts, and curves from your own files that cannot come back are named.
- **Last comparison**: if it cannot be restored, adding a curve no longer saves over it; Compare offers Try again or Start a new comparison.
- **Saved comparisons** now open again: with any saved comparison, Compare could not read the list, so Last comparison never came back.
- **Compare after a restart**: curves added while nothing could be saved are kept by Try again or named, adding curves and targets works without switching kind, and opening another comparison over an unrestored one asks first.
- **Saving on the PC**: a save that fails (exported files, settings, your colour themes) keeps the file that was there.
- **Slate on the PC**: the Slate theme now stays Slate after a restart instead of turning into Ocean.
- **Undo after a device write** now goes back to what the device really held, also values or filter types outside SquigMatch's own limits (set by another app). If it couldn't be written back, the write is refused first.
- **Backups**: one made on another device is refused, and Undo no longer moves a pre-gain stored 1 dB outside SquigMatch's limit onto the limit.
- **Retro Nano undo** no longer fails for a band at 20 Hz.
- **BTR17 over Bluetooth**: Undo selects the factory preset that was playing again, and says so if it can't.
- **Phone**: closing the app during a device write no longer cuts it off, and a partly written result is shown when you come back.
- **Phone**: Bluetooth connect, disconnect and unpair are noticed again, and a late disconnect no longer closes a newer connection.
- **Phone**: a Bluetooth drop just before a BTR17 write now says nothing was written.
- **Desktop presets**: leaving an online preset while it loads shows no error, and an imported preset no longer keeps ".txt" in its name.
- **Avoid clipping**: Reset on flat bands adds no empty undo step, and a saved session opens with the preamp already at or below 0 dB.
- **Phone**: the floating bar shows the same error figure as the result card.
- **Title bar search**: switching between Source and Target searches the typed words again.
- **Fits with more than 12 filters**: Push to APO, Listen and device writes now use the whole fit, not the first 12 filters. The EQ editor and presets still hold 12, and now say when a fit was cut.
- **Push to APO**: a file you made yourself is no longer overwritten without asking, profiles you had assigned to other outputs (for example in the Qt app) are kept, a dated copy of config.txt is saved before it changes, and the result says which outputs now use the profile. A push that would play nowhere is reported as a failure, and you are warned when the EQ can clip.
- **Closing during a device write**: a write or restore that has started sending is now allowed to finish, instead of being cut off; one that hasn't started yet is refused, with nothing written.
- **Two SquigMatch windows**: two windows (or the Qt and desktop apps) can no longer talk to one device at the same time.
- **Retro Nano write refused part way**: it now says the slot may be partly written and where the earlier EQ is saved, instead of reading as if nothing had been written.
- **Equalizer APO in the Qt app**: pushing or removing a profile now keeps what the desktop app had assigned to other outputs, saves a dated copy of config.txt before changing it, and leaves a block it can't read untouched.
- **Preset library**: opening or searching it no longer waits for another window to finish saving, a successful save is no longer reported as failed, and presets can be saved on drives that don't support file locks.
- **Push to APO file names** that differ only in capital letters are now treated as the same file when saying which outputs use it.
- **Restore backup**: what a restore is about to replace is now saved first, so a restore can itself be undone. Only this device's own backups can be restored.
- **Device write results**: a write that worked is no longer reported as failed when the device can't be read back a second time afterwards, and a write or restore that stops part way now says the slot may be partly written and where the earlier EQ is saved.
- **Find similar**: now and then it failed with "no IEM with id … (search again)" for a curve you had added to Compare, when that curve happened to get an all-number internal id. It now always searches from the curve you picked.
- **Windows title bar**: the close button could be pushed off the edge of the window, for example with a device connected. Minimise, maximise and close now always keep their full size; when space is short the status text, search box and device name shrink first, then the tabs become icons.
- **Title bar status**: when there is no room for the status text it is hidden instead of cut off. Point at its dot to read it.
- **Undo after a device write**: undo now restores the backup taken by that write, not whichever backup is newest, and stays available if the restore fails (desktop and Android).
- **EQ sent to Device EQ**: an EQ sent from Match, the editor or Presets has its own row under "Load EQ to slot". It is never swapped for a different EQ before you write it.
- **Device writes in progress**: the result is always shown and names the device, even if you change the selection. Closing the window waits for the write to finish and says so. A device that is slow to answer is reported as unknown rather than failed.
- **Restore on desktop**: you can pick which backup to restore, with its slot, date and a summary of its filters.
- **Push to APO**: it now asks first, showing the file name, which outputs change and any clipping warning, and asks again before replacing a file SquigMatch didn't write.
- **Listen**: playback now follows the EQ as you edit it, re-fit or load a preset. The tooltip only says "level-matched" when level matching is on.
- **Desktop EQ editor**: your EQ is now saved as you work and is there when you open the app again.
- **Second launch**: opening SquigMatch again brings the open window to the front.
- **Compare sets**: deleting a saved set, or saving over one, now asks first.
- **Small fixes**: a failed APO file save is reported; a DAC setting the device didn't accept is reported; loading an EQ shape over your EQ on Android sets a safe preamp.
- **Restore on Android**: you can now pick which backup to restore, and undo that restore.
- **A write that stops part way, on Android**: a dialog says the slot may be partly written and offers to restore it, and Restore is now the main button there on both platforms.
- **A write with no answer**: if the engine stops during a write or restore, the app says the result is unknown and asks you to read the slot again.
- **Undo after turning the EQ off and on**: Undo no longer fails with "has no slot" and blocks the older undos.
- **A new-firmware KA15, first connection**: the write button and EQ switch now use the slot numbers the device reports.
- **A failed write is shown on every tab**, not only on Device EQ.
- **Closing while the device is busy**: reading no longer holds the window. A write or setting change does, and if the device still hasn't answered after two minutes you can choose to close anyway. Writing an Equalizer APO profile also holds it.
- **EQ editor saves**: a damaged saved EQ is kept aside, a failed save is tried again and reported, and an earlier damaged settings file is never overwritten.
- **Listen**: a change that didn't arrive is sent again, and the button shows stopped if the engine restarts.
- **More fixes**: a failed Restore keeps its button; the old fit is no longer offered for a moment after a new one; a data folder that can't be used now says so at start; Compare no longer saves over a set when it can't check your saved sets.
- **Closing just as a write starts**: a write or restore refused because the app is closing, or because the backup can't be saved, now leaves the device playing what it played before.
- **Closing during "Read all" or a slot read**: the device is switched back to the slot that was playing before the engine exits, and an Equalizer APO push that has begun is allowed to finish.
- **BTR17 over Bluetooth and Retro Nano refusals**: a write refused before anything changed (a parametric EQ in the Custom slot, or the Retro Nano's first command) no longer says the slot may be partly written.
- **Restore into a newer KA15's slots** right after a write to them stopped part way now works instead of saying the slot doesn't exist.
- **Qt app**: a device that fails to close after a finished write no longer turns it into an error.
- **After a refused write**: EQ on returns to the same slot as before, and a device that stopped answering still gets the advice about the cable.
- **Older KA15**: asking for one of the newer firmware's slots now leaves what was playing in place, and a restore into one never selects an older slot the unit doesn't have.
- **Closing during Read all** (Windows): the app now gives the engine up to 10 seconds to select the slot that was playing again.
- **A restore that stops part way** keeps the EQ it replaced under Undo, names the backup it was writing, and offers to try it again. A half-written slot is no longer shown as before, and Restore goes back to the slot that was playing.
- **Device EQ on Android**: the result and any problem show on every tab, the device can't be switched while busy, and an ignored DAC setting or an undo that couldn't go back to the earlier slot is no longer reported as done.
- **Settings file held by another program** (Windows): it is copied aside before anything replaces it, and a save that failed is tried again when you quit.
- **Closing and APO** (Windows): a failed push is shown on any tab, and closing no longer drops the "replace file?" question.
- **Closing while Restore looks for the device** (Windows): the window now waits and the restore runs, instead of the app closing without it. A close that waits for a read now says it is closing.
- **A search for devices that fails** shows why in the Restore dialog, instead of asking you to plug the device in.
- **A push to Equalizer APO with no answer** now says it isn't known whether the file was updated.
- **Settings changed together** are all tried again when you quit, not only the first.
- **Equalizer APO, your own files**: a file of yours that appears while the Qt app is asking something is no longer replaced without a question, a dated copy is kept when you confirm, and a config.txt changed while Windows asks for admin permission is no longer overwritten.
- **Equalizer APO, failed or declined push**: the profile and config.txt are left as they were, and a file that is briefly open elsewhere is waited for.
- **Equalizer APO, hand-edited block**: a block with extra lines between SquigMatch's marker and its Include line is left alone instead of getting a second profile added beside it.
- **Equalizer APO, several outputs**: you are told when a profile name is shared with another output, the default profile is remembered while every output has its own, a push nothing would play is refused, and Remove only removes what its row showed.
- **Preset library**: a change that couldn't be saved is no longer saved later, a copy is kept before an unreadable preset is dropped, a good library is no longer moved aside as damaged, and saving works again once a damaged file is deleted.
- **Equalizer APO, folder that refuses new files**: pushing and removing ask for admin rights (or say there is no permission) again instead of hanging, and so does saving a preset in such a folder.
- **Equalizer APO, a file another program is saving**: what it saves while SquigMatch waits is kept, and a file it only shares for reading is reported as open instead of bringing up the admin prompt.
- **Equalizer APO, smaller fixes**: a block typed as "Include :" no longer gets a second profile, and a remembered default is no longer reported as in use.
- **Qt app, file held open**: a push now fails, with nothing changed, while another program keeps config.txt open for reading, where it used to succeed.
- **Your small saved files** (recent EQs, band colours, output profiles, slot names, the rig converter and the device list) are no longer written over when they cannot be read; a damaged one is set aside, two SquigMatch apps keep each other's changes, and a replaced rig converter keeps one copy of the old one.
- **Listen** works again after the sound device is lost (press Play; no restart needed), your own loaded file can be chosen again after a test signal, and loading a long file is no longer cut off after 15 seconds.
- **The new Windows app** says "SquigMatch is incomplete. Please install it again." when its engine is missing, instead of trying to start Python from the PC.

## [9.2.0-beta.5] - 2026-12-22

### Added
- **Find Similar overhaul (Windows Qt6, Compose Desktop & Android)**: choose **Entire range** (`20 Hz – 10 kHz`, `20 Hz – 20 kHz`), one of **7 acoustic bands** (Sub-bass, Bass, Low mids, Mids, Presence, Treble, Air), or a **custom Hz range**; live progress bar + scrollable 60-line step log + **Stop** button; bounded online fetch fallback when the local cache is sparse; auto-detected base curve kind (IEM vs headphone); working **Use as target in Match**; and a new `FindSimilarDialog` in the shipping Windows Qt6 Compare tab.
- **Android EQ Shapes**: added collapsible `EqShapesCard` (backed by shared `eq_shapes.json`) to `EqEditorScreen` with undo and auto-save support.
- **New Windows app (in the source, not in the downloads yet)**: added `Ctrl+1..6` tab switching, kind-aware Compare → Match routing, and live **Push to APO** / **Listen (Play/Stop)** / **Original / EQ / Diff** in `SharedEqEditorScreen` and `FitCard`.

### Changed
- **One look for every Android screen**: the EQ editor, Device EQ, Presets, Settings and theme editor use the same fields, buttons and sliders as Match and Compare. Glass blurs behind the bottom bar, Glass dialogs are opaque, search fields have an icon and a clear button, the Device EQ graphs are readable in Light mode, and Settings rows fit narrow phones.
- **Windows Qt6 polish**: added `QComboBox:focus` accent border, uniform `#search` height with standard inputs/combos, translucent Glass input hover/focus without a dark top border, Glass-aware lists/tables and `DeviceTab` pills, and wrapped `LibraryWindow` filters in a `Card` with clear buttons.

### Fixed
- **Find similar and Compare on Android**: Find similar no longer fails when looking up a loaded curve. The IEM / Headphone switch, level match, smoothing, L / R / average choice and the messages are back in Compare.
- **Android Presets**: refresh library automatically on tab open so newly saved presets appear immediately.
- **Compose Desktop**: fixed `Ctrl+K` auto-focus and live filtering, unified `SettingsRepository` and `"flat"` style persistence, switched `SettingsDialog` to opaque `SmPane`, and replaced hardcoded error banner colours with `SmTokens`.
- **Review fixes and CI**: fixed frozen sidecar `__main__` import and clean exit/BLE pool teardown; acquired `device_lock` before open in `hw_desk_*`; fixed raw descriptor bytes in `hw_desk_probe`; fixed `ab_desk_*` (`AudioEngine`, `.is_playing`, mode mapping, locking); fixed offline URL-quoted cache reads in `similar.py`; pinned JVM 17 target on `:app`; made `SidecarBridge` restart deadlock-free; added device-switch guards in `SharedDeviceViewModel` and `previewJob` cancellation in `SharedPresetsViewModel`; added `beta` trigger, `pytest`, and `setup-java@v5` in `tests.yml`; added MSI stale-output cleanup; and fixed flaky Qt `offscreen` teardown (`dark_title_bar` + `aboutToQuit` `QPixmap` cache clear).

## [9.2.0-beta.4] - 2026-12-22

The first published build with the changes of 9.2.0-beta.2 and 9.2.0-beta.3.

### Added
- **Compose Desktop packaging prep**: added bundled sidecar discovery (`SidecarBridge.findBundledSidecar`), `jpackage` `nativeDistributions` (`Msi`/`Exe`), `packaging/build_compose_desktop.py` (with ML/GUI excludes to keep the frozen sidecar lean), and saved startup appearance + `-Dsquigmatch.home` override in `Main.kt`.

### Fixed
- **Release notes extraction**: removed the duplicated `## [Unreleased]` heading that broke `9.2.0-beta.3` release-notes extraction.

## [9.2.0-beta.3] - 2026-12-21

Tagged but never published: the release build failed. These changes were first published in 9.2.0-beta.4.

### Added
- **CI**: added an uncached `kotlin-tests` job in `tests.yml` covering `:app`, `:shared`, and `:desktop`.

### Fixed
- **Retro Nano Bluetooth LE (Windows)**: try cached WinRT GATT services first before falling back to uncached discovery on retry.
- **Android release CI**: pinned Kotlin `jvmTarget = 17` across `:shared` and `:desktop` and installed Temurin JDK 17 explicitly in `release.yml`.

## [9.2.0-beta.2] - 2026-12-21

Tagged but never published: the release build failed. These changes were first published in 9.2.0-beta.4. On Android
that means the new Match and Compare screens and Find similar; the desktop parts belong to the new Windows app, which is
in the source but not in the downloads.

### Added
- **Compose Multiplatform transition (`:shared` KMP & `:desktop`)**:
  - **Foundation & design system (Phase 1–2)**: added `:shared` (KMP) and `:desktop` modules, Python sidecar bridge (`squigmatch_mobile/sidecar.py`), theme & chart core in `:shared`, 64 MB DX12 Skia GPU resource cache cap, Reference Design 2 tokens/components/icons/fonts, custom desktop window chrome with native Windows JNA & Mica, and Android Match on the shared design system.
  - **Platform services & Match v2 (Phase 3)**: added platform services (settings, file picker, clipboard, share, URLs), shared `MatchViewModel` parity (profiles, defaults, import/export, device lock, hand-off events), and shared Match v2 on Android & Desktop (Headphones tab, title-bar `Ctrl+K` quick search, `IEM | Target curve` hero toggle, 1440×900 fit, phone summary/sheet/floating bar, 20 kHz chart, numbered markers, region tiles, `Filters | Stacks | APO text` views, `SmBottomBar`, and Material colour bridge).
  - **Compare & Find similar (Phase 4)**: added the `squigmatch/similar.py` engine, shared Compare + Find similar (Wide & Narrow), typed Tilt controls, and library browser.
  - **EQ editor & EQ shapes (Phase 5)**: added `eq_shapes.json` / `eq_shapes.py` (6 range shapes, 6 overall shapes, 6 ready-made presets, reverse/stack/amount/band budget) and the shared EQ editor with interactive drag response chart (Wide & Narrow).
  - **Device EQ (Phase 6)**: added desktop `hw_desk_*` sidecar bridge wrappers (USB HID & Windows Bluetooth), shared Device EQ UI (Wide & Narrow), live title-bar device chip, `Send to device` with `autoWriteKey`, `Edit in EQ editor`, and Device PEQ export problem check.
  - **Presets, Settings & output bar (Phase 7)**: added shared Presets library (`My Library`, `Favourites`, `Discover online`), desktop `Settings & Appearance` dialog (Dark/Black/Light × Flat/Glass, all 7 bundled themes, start-up defaults), Equalizer APO push (`apo_desk_*`), and A/B Listen (`ab_desk_*`).

### Changed
- **Device lock (Fit EQ, Windows & Android)**: picking a device greys out the Fit settings it fixes and sets them to suit it; leaving restores your own values.

### Fixed
- **Live-connected device filtering (Fit EQ, Windows & Android)**: only offer a USB or Bluetooth device that is connected right now; a paired device that is switched off no longer shows as connected, and unreadable status ages out.
- **Live fit preview chart**: stopped the live fit preview from re-easing the chart every tick (preventing desktop memory drift).
- **Retro Nano Bluetooth LE error message**: falls back to the exception class name (`type(last).__name__`) instead of empty `()` when the underlying timeout error has no text.

## [9.2.0-beta.1] - 2026-12-17

### Added
- **Fit EQ connected device (Windows & Android)**: a connected USB or Bluetooth EQ device appears at the top of the Device list so fits respect its exact limits, with **Send to device** to write it. Includes a rescan-before-write check verifying the same device is still connected.

### Fixed
- **Connected device lifecycle & startup**: handled disconnects by removing the device and restoring the user's previous selection (keeping the shelves preference off unless the device supports both `LSC` and `HSC`), added Windows startup scan retry, and ensured the Android startup gate is always released.

## [9.1.2] - 2026-12-23

### Fixed
- **Presets**: with two SquigMatch windows open, saving in one no longer erases what the other saved.
- **Themes (Android)**: duplicating a theme with a long name no longer freezes the app, and saved themes are no longer reset when their file can't be read for a moment.
- **A busy settings file**: if ui.json can't be read when the app starts, your saved EQ and comparison are no longer lost, and the window says so without freezing. If you make a new one meanwhile, a copy of the old file is kept next to it.
- **My IEMs, Favourites, settings, themes, profiles and saved comparisons**: a damaged or busy file, or a second window, no longer wipes them. A damaged file is kept as a copy and one that can't be read is never saved over.
- **IEM index**: a poor connection no longer replaces a full index with a partial one; databases that don't answer keep their entries, the status says how many answered, and an old index is used when offline. One badly formed database no longer stops the others.
- **Share codes**: at most 10 curves are loaded, addresses must be known databases or public https sites, and damaged codes and files give a plain message.
- **Measurement, target curve and online preset downloads** now have a size limit and an overall time limit.
- **Names from share codes and imported presets** are shown as plain text in the Qt app, never as HTML.
- **Online presets**: an OPRA result always opens the EQ you picked, even if the index was downloaded again in between.
- **Target curves**: names with non-English letters are no longer garbled.
- **Build a converter from two databases** (Qt app): equal addresses, too little coverage or no shared IEM are refused with the reason, and a missing final slash no longer matters.
- **Importing a share code** in the Qt app keeps a baseline that is a reference curve.

## [9.1.1] - 2026-12-22

### Fixed
- **Device EQ backup**: on a device that can't report which slot is playing (SnowSky Melody), the backup taken before a write could hold a different slot's EQ, so the overwritten one was lost. The slot being written is now selected and confirmed before it is backed up; if the device doesn't confirm it, nothing is written.

## [9.1.0] - 2026-12-15

### Added
- **Compare tab (Windows & Android)**: squig.link-style multi-curve comparison (up to 10 curves) with IEM/headphone/target/file loading, **References** (dashed target overlays with Tilt/bass/treble/ear-gain adjustments), loudness/frequency/phon level matching, baseline, smoothing, L/R/average channels with imbalance indicator, share codes (`sm2:` / `squig.link`), CSV export (and PNG on Windows), saved sets, and one-click handoff to Match.
- **Appearance gallery & Glass style (Windows & Android)**: live theme gallery with **Flat** and **Glass** styles, Dark / Black / Light modes, built-in presets (**Graphite**, **Slate**, **Colourful**, **Ocean**, **Forest**, **Sunset**, **High contrast**), custom seed-colour generator, and **Sunrise** / **Randomise** band-colour schemes.
- **Device EQ Quick-Load & UX Overhaul (Windows & Android)**: **Load EQ to slot** panel (`Current`, `Saved Presets`, `Recent` matches and verified DAC writes with persisted `eq_history.json`), promoted **Edit in EQ editor**, **Copy EQ**, **Paste EQ**, **Reset to flat**, **Undo**, and **Restore backup** actions, fast active-slot initial reads, lazy per-slot reads, inline dismissible error banner with Retry, and schema-2 `catalogue-v2.json` suggestions in *Dump for support*.
- **Device EQ over Bluetooth (Windows & Android)**: paired **FiiO Retro Nano** (full 10-band PEQ, preamp, on/off over BLE with pooled silent audio keep-alive) and **FiiO BTR17** (10-band fixed EQ gains over GAIA/SPP).
- **Schema-2 Device Catalogue (`devices/catalogue-v2.json`, v3)** & verified hardware support: per-device limits, shelf/preamp ranges, quirks, and verified live roundtrip support for **FiiO BTR17** (USB 10-band PEQ), **Tanchjim Bunny G DSP** (USB WalkPlay 8-band `PK`/`LSC`/`HSC` @ 96 kHz), **FiiO KA15** (dual-bank `USERS_A`/`USERS_B`), **SnowSky Retro Nano** (USB & BLE), and **TRN Black Pearl v1**.
- **Rig converter (`711 ↔ 5128`)**: load an average rig converter in Match and Compare (Windows & Android), or build one from two databases (Windows), with target curves no longer hard-blocking cross-rig fits.

### Changed
- **Windows Material UI parity**: unified palette, pill buttons, Material switches/sliders/checkboxes, and app font on graphs to match Android.
- **EQ editor (Windows & Android)**: **Add band** fills 12 fixed set points (20 Hz–16 kHz) lowest-free-first alongside **Remove band**, compact Android knob rows with deliberate horizontal drag, and collapsible live graph.
- **Android Match**: 3-step pinned headers, inline target picker, and direct Step 3 export actions.

### Fixed
- **USB HID & Protocol Drivers (Windows & Android)**: descriptor-aware report lengths, Report ID `0` framing, and bidirectional IN+OUT interface ranking (fixing FiiO BTR17 MQA/media interface conflicts and Retro Nano USB); WalkPlay/FiiO write pacing and automatic single-retry verification (fixing BTR17 band-8 drops and Black Pearl v1 read-back timeouts); KA15 `USERS_B` slot bank fallback; K13 R2R `switch_cmd` sync; JadeAudio JA11 post-save wait; Echo-A / Protocol Micro high-shelf pre-gain accounting; and safe whole-dB pre-gain rounding.
- **Bluetooth & Stability**: `TransportPool` + pooled `SilencePlayer`, GATT/RFCOMM connect & frame validation fixes, Android warm-plug `singleTop` USB intents, API 24 Base64 compatibility, lossless mobile bridge EQ serialization, clean Windows shutdown without hanging downloads, and bundled theme presets in packaged Windows/Android builds.

## [9.1.0-beta.11] - 2026-12-15

Tagged but never published: the release build failed. These changes were first published in 9.1.0.

### Added
- Device EQ (Windows & Android): **Quick-Load ("Load EQ to slot")** panel with `Current`, `Saved Presets`, and `Recent` (recent matches and verified DAC writes) tabs, persisted EQ history (`eq_history.json`), and lazy per-slot reading without switching playing audio.

### Changed
- Device EQ (Windows & Android): restructured the Device EQ page to promote **Edit in EQ editor**, **Copy EQ**, **Paste EQ**, **Reset to flat**, **Undo**, and **Restore backup** out of `More ▾` onto the main header and slot card (keeping `More ▾` for diagnostics), added fast active-slot initial connect reads, an inline dismissible error banner with Retry, and schema-2 `catalogue-v2.json` suggestions in *Dump for support*.

### Fixed
- Device EQ USB HID (Windows & Android): descriptor-aware report lengths and Report ID 0 framing; FiiO KA15 newer-firmware slot bank (`USERS_B` `160–162` & `off = 240`, including fallback against older cached catalogues); FiiO Retro Nano USB CRC false-latching and band-8 timeouts; TRN Black Pearl v1 / WalkPlay dropped write packet pacing and automatic single-retry verification; FiiO K13 R2R `switch_cmd` sync and JadeAudio JA11 post-save wait.
- Device EQ Bluetooth (Windows & Android): connection pooling (`TransportPool` + pooled `SilencePlayer`), GATT `g !== gatt` / MTU / auth status 5 & 15 no-retry, SPP bounded connect timeout + dual `"GAIA"` RFCOMM fallback + `0x03` frame validation, Android warm-plug `singleTop` USB intent handling, API 24 Base64 compatibility, and lossless mobile bridge EQ serialization.

## [9.1.0-beta.10] - 2026-12-14

### Changed
- Appearance is now one live gallery: Flat or Glass, Dark, Black or Light, and themes from subtle to colourful, all applied instantly with no restart. Make your own picks a colour and how colourful it is. Every combination stays readable. A hint of depth on cards and buttons, and a polish pass on spacing, alignment and corners.
- Renamed the `mono` and `default` themes to **Graphite** and **Slate** (ids and saved settings unchanged).

## [9.1.0-beta.9] - 2026-12-12

### Changed
- Windows: the app now uses the same colours, shapes and text sizes as Android. The default palette is Android's, and every colour theme now applies to everything: switches, warnings, errors and the loading window follow the theme, where some stayed fixed iOS colours before. Buttons are pills in Android's order (the main action filled, others tinted or plain), the selected tab is a tinted pill, selected choices get a tick, and switches, sliders and checkboxes are Material-style. The graphs use the app font. Saved custom themes and graph colours keep working; if you never changed your graph colours you get Android's set.
- Glass (Android): the switch is the theme's main colour instead of green, matching Windows.

### Fixed
- Android EQ editor: the band count and the Add / Remove band buttons no longer squeeze into one row on narrow screens (text wrapped one letter per line).

## [9.1.0-beta.8] - 2026-12-12

### Added
- A Glass style for the whole app (Windows and Android): frosted panels over a soft colour backdrop, glass knobs, sliders and band balls. Choose it in Settings → Style; the current look stays the default.

### Fixed
- Windows: the colour theme presets were missing from the built app (the data folder wasn't packaged), so only the built-in themes showed. They are included again, and the app's self-test now checks for them.
- The single-file script (SquigMatch.py) had the same gap: it carried no colour presets. It now carries the presets and the Glass values inside it.

## [9.1.0-beta.7] - 2026-12-08

### Changed
- EQ editor (Windows and Android): **Add band** now adds bands at 12 fixed set points, band 1 to band 12 (20, 32, 63, 125, 250, 500 Hz, 1, 2, 4, 8, 12 and 16 kHz), first to last, filling the lowest free one. A new **Remove band** button takes bands off last to first. Deleting a particular band from its card still works. Removed bands are no longer brought back by Add band; Undo does that.

### Added
- A richer device list (format 2, `devices/catalogue-v2.json`): each USB DAC carries its own limits (shelf gain and Q, minimum frequency, preamp range), its tested status and named corrections (shelf Q, shelf gain, frequency scale, filler bands, write pacing, filter sample rate), so fits respect them; Moondrop DACs without a driver yet are recognised and say so. The old list stays for older versions.
- Device EQ over Bluetooth (Windows): the FiiO Retro Nano gets its full 10-band parametric EQ, preamp and on/off over Bluetooth LE (it only accepts changes while audio is playing, so SquigMatch plays silence to it while it works, and it forgets the EQ when it powers off). The BTR17 can set the gains of its ten fixed bands over Bluetooth; its full PEQ stays on USB. The BTR11 has no Bluetooth control channel.
- Android: device EQ over Bluetooth for paired FiiO Retro Nano and BTR17 (turn on "Show Bluetooth devices" in the Device tab; the BTR11 has no Bluetooth control channel).

### Fixed
- Device EQ (Moondrop Echo-A, CrinEar Protocol Micro and other DACs whose high shelf is made from a low shelf plus pre-gain): a fit could pass and then be refused when sent, because the pre-gain the high shelf adds wasn't counted. Fits now leave room for it, and a high shelf that is rounded to whole dB (or to nothing, below 0.5 dB) says so. The refusal message now tells you to reduce a cut when the shelf is a cut, not a boost.
- Device EQ: a KT Micro DAC with "JCally" in its USB name but another product id was taken for the JCally JM12. Only the JM12's own id is matched now (device list version 2).
- Device EQ: the optimizer could use shelf Q values far outside the range where a shelf behaves well (0.4 to 1.5) when a device allows a wider range; it now stays inside both.
- Device EQ (WalkPlay and KT Micro): a pre-gain between whole dB is rounded down (more attenuation) instead of to the nearest dB, so it can't let clipping back. Device-list entries for these families that would lose or misstate the pre-gain, or that describe a high shelf the app can't make, are now rejected with a reason.
- Windows: closing SquigMatch saves the manual EQ first, closes Bluetooth links before a forced exit, and keeps the self-test's exit code.
- Bluetooth: a link handed out again just as its idle timer fired could be closed under the operation using it; a failed connection retry no longer leaves the old socket open; Android no longer lets a late Bluetooth LE reply complete the next operation.
- Windows: closing SquigMatch while it was still downloading (for example the squig.link index at start-up) could hang or crash on exit. It now always closes promptly; an unfinished download is simply dropped.
- Windows preset library: starting a new online search while a result was selected could log an error; the old selection is now cleared quietly.
- Device EQ: the FiiO Retro Nano now works over USB. SquigMatch was talking to the wrong one of its USB interfaces, so every write failed; it now picks the right one. The Retro Nano has no pre-gain over USB, so none is read or written, and it is marked as verified.
- Device EQ: the FiiO KA15 and SnowSky Melody store the pre-gain in whole dB, so it is now shown and written in whole dB (3.4 dB used to read back as 3).
- Device EQ: corrected the JadeAudio JIEZI (report id, EQ-off slot) and JA11 (user slot 3, EQ-off slot 4, and its pre-gain register that holds the value plus 12 dB).
- Device EQ: corrected the limits SquigMatch assumes without a downloaded device list: JCally JM12 and Kiwi Ears AD1 (five bands, no pre-gain, shelves up to 6 dB, frequencies halved on the wire), Kiwi Ears Allegro Mini, Moondrop CHU II DSP and CrinEar Protocol Max. The Kiwi Ears AD1 was being treated as a WalkPlay device.
- Device EQ: the CrinEar Protocol Micro and Moondrop Echo-A have no high-shelf filter, so a high shelf is now written as a low shelf plus pre-gain, in whole dB (not tested on hardware yet).
- Device EQ: writing to a TRN Black Pearl v1 (it reports itself as "TTGK TE-C") and other WalkPlay and KT Micro dongles no longer reports "didn't answer (band 1)" when the write worked; the chip is given a moment to finish saving and an unanswered read is retried once.

## [9.1.0-beta.3] - 2026-12-05

### Fixed
- Android release build: the shared colour-theme presets are copied before every lint step. 9.1.0-beta.2 was tagged but never published because of this; 9.1.0-beta.3 contains the same changes.

## [9.1.0-beta.2] - 2026-12-05

Tagged but never published: the release build failed. These changes were first published in 9.1.0-beta.3.

### Added
- EQ editor, both platforms: a new default band-colour scheme, **Sunrise** (violet, magenta, coral, orange, warm yellow). It applies to new installs and to anyone who never picked a scheme; a scheme you chose or saved is kept.
- EQ editor, both platforms: **Randomise** in the colour scheme picker makes a pleasant random gradient (2 to 4 stops spaced in hue, never brown), shown live; Save colours keeps it.
- Android editor: the EQ graph is pinned at the top (about 30% of the screen, live as you change values) and collapses to a slim strip with the handle under it.

### Changed
- Android Match: the target curve picker moved from Fit into the target card ("What you want"), as an either/or with the model search; the step headers (1 Pick, 2 Fit, 3 Result, with the part you are in) stay pinned at the top as you scroll; a tiny live graph next to the settings gear jumps to the result; the Fit EQ bar and Stop are normal-sized buttons with a slim progress line.
- Android Match: the export formats (Wavelet, Wavelet smoothed clone, ParametricEQ, Device PEQ) are shown in step 3 with Save / Share / Copy, instead of behind an Export sheet.
- Band colours no longer turn brown or olive: warm oranges and yellows are lifted to a clean, lighter colour on both platforms (the built-in schemes' stops were already clean; the rendered ramp was not, especially on the light theme).
- Android editor: the knob view is denser (one compact row per band, 48 dp knobs, about twice as many bands on screen), and knobs only change on a deliberate sideways drag; swipes up and down scroll the list even when they start on a knob. A short hint explains this the first time.
- Colour themes on Android and the PC app: presets (Colourful, Ocean, Forest, Sunset, Mono, High contrast) and your own themes built from a seed colour (optional secondary and tertiary colours, contrast, light / dark, true black, a live light and dark preview), with Save as, Load, Rename, Duplicate and Delete. Themes are generated by one algorithm shared by both apps, with the presets in `squigmatch/data/themes.json`. Text on surfaces keeps at least 4.5:1 contrast in every preset.
- Android Settings: the Wallpaper colours switch says what changes, shows swatches of the colours in use, and is disabled with a reason before Android 12.
- Android: choosing a colour theme turns Wallpaper colours off, since the wallpaper scheme would otherwise hide it.
- Compare: **References**. Load target curves (JM-1 DF, Super 22, Harman…) separately from the curves you compare: they have their own list, are drawn dashed in muted colours, are not removed by Clear, never become the baseline unless you choose them, and are kept in saved sets and share codes (now `sm2:`; older `sm1:` codes still open). Up to 4; on Android they do not count toward the 10-curve limit. Windows and Android.
- Compare: **Tilt** panel at the bottom of the Compare view: squig.link's own preference adjustments (tilt dB/octave, bass shelf, treble shelf, ear gain), ported from its graph tool, applied to references and target curves; the legend shows it ("JM-1 DF (tilt −0.8)"). Reset puts it back.
- **Rig converter** (711 ↔ 5128): *Load converter…* next to the rig message in Match and Compare (Windows and Android) loads a converter file, after a plain-words note that it is an average difference between two rigs, can be several dB off for a particular IEM and is for rough matching, not as a measurement. Windows can also build one from a reviewer's two databases. Converted curves carry a "converted 711→5128" badge; *Remove converter* is in Settings.
- A target curve's rig no longer blocks a fit or a comparison. It is converted when a converter is installed and both rigs are 711 / 5128, otherwise it is used as it is, with a one-line note. Only IEM measurement against IEM measurement across rigs still asks for a converter.

## [9.1.0-beta.1] - 2026-12-05

### Added
- Android: a Compare tab (a fifth item in the bottom bar) for squig.link-style comparisons of up to 10 curves: add IEMs, headphones, target curves or a local file by search, Browse or import; normalise by loudness, frequency or phon; baseline, smoothing and left/right/average channels (with the "!" imbalance flag); a chart that reads every curve at the touched frequency; per-curve colour, offset, pin, hide and remove; Use as source / target hands a curve to Match, and Match sides have a Compare button; share codes and squig links, saved sets, CSV export, and the last comparison is restored at start-up.
- Compare (engine): the shared maths and the `cmp_*` bridge calls for a squig.link-style comparison of many curves.
  Left, right and seating files are now kept next to the averaged curve (fits are unchanged), the channel average is in
  linear amplitude like CrinGraph, with its left/right imbalance flag; level match by 300-3000 Hz mean, by frequency, or
  by squig's phon loudness; baseline, smoothing, per-curve offset, rig warning, CSV, saved sets, and share links (a
  squig.link `?share=` link for one-site sets, a self-contained SquigMatch code otherwise). No screens yet.
- Compare tab (Windows): a squig.link-style graph of many curves between Headphones and EQ editor. Search IEMs or
  headphones and click to add, add target curves (dashed) and your own files, and give each curve a colour, hide, pin,
  dB offset and variant. Level match (300-3000 Hz, at a frequency, or phon), baseline, smoothing and left / right /
  average, a "!" for left-right imbalance, a hover readout of every curve, share codes and squig.link links,
  PNG and CSV export, saved sets, and the comparison is remembered between runs. Curves hand off to Match: use as
  source or target, match one to another and start the fit, or stack several measurements.

## [9.0.5] - 2026-12-05

### Upgrading on Windows
- Copies at 9.0.2 or earlier can hang on a blank console window when they update themselves (fixed in 9.0.3: the
  replacement step now runs without a console). If yours does, close it and run the new `SquigMatch-Setup.exe` once;
  updates from 9.0.3 onwards finish on their own.

### Added
- Android: A/B listening. A "Listen" card under the fitted result and in the EQ editor plays test sounds or your own
  audio file through the EQ, in Bypass, EQ or Difference, with the K-weighted loudness match and a level control;
  edits are heard live and playback stops when you leave the app or unplug headphones.
- Preset library: "Send to DAC…" loads the selected preset into the EQ editor (one undo step), switches to Device EQ and
  starts the usual write (fit preview, confirm, write, read back). With no supported device it says the EQ is in the
  editor ready to write. It replaces the disabled "Write to USER slot".
- Android: **Import file…** on each side card uses a REW / squig .txt or .csv measurement as the source or target, replacing the side or adding it to the side's average (it asks when the side already has something), like the PC app.
- Android: manual stacking on each side card, matching the PC app: **+ Stack** adds the next measurement you pick to the average (same rules: no mixing rigs, no repeats, a target curve is replaced), **Stack all** loads every reviewer's measurement of the model, and the members of the average are listed with a remove button each and **Clear stack**. The curve is the median of the members, as on the PC.
- Android: **Browse…** on each side card opens the library browser: every index entry or just My IEMs / Favourites, filtered by brand, text, tips, nozzle / mode, rig and "only models with variants", sortable, with Clear filters; picking a row loads it into that side (or adds it to the average after + Stack). It filters the index already on the phone.
- Android: the EQ editor's menu has "Import file…" (an Equalizer APO / AutoEQ text file), like the PC editor.
### Changed
- Android: the app now has a bottom bar with four labelled tabs, Match, Editor, Presets and Device, instead of five
  unlabelled icons. Each tab keeps its place while you visit another, Back goes back to where you came from (for
  example Presets, Open in editor, Back returns to Presets), and Settings is a gear on Match. Re-index moved to the
  Match menu.
- Android: Match is now three numbered steps: 1 pick what you have and what you want (with an "A → B" summary),
  2 Fit, 3 Result. Fit EQ is a bar fixed above the tab bar that shows progress and Stop, and a finished fit scrolls to
  the result. Shelf filters, Smooth first, reviewer agreement, Level match, 711 ↔ 5128, Advanced and Your preferences
  are under "More options" (closed at first, with a "changed" badge when something differs from the defaults). A
  short "how it works" card shows until you pick something.
- Android: under the result, "Next steps" are Send to DAC, Edit in editor (was "Edit by hand"), Save as preset and
  Export (a sheet with the format and Save, Share and Copy). Save as preset saves the fit without opening the editor.
- Android: switching between IEMs and Headphones keeps the other one's picks, fit and result instead of clearing them.
- Android: the Editor has Save as preset, Export and Send to DAC in its top bar, and an empty editor offers Load IEM
  fit, Load headphone fit and Open a preset. Loading a fit, preset or pasted EQ over an EQ that has bands offers Undo.
- Android: Device has a "What to write" choice (Editor EQ, last IEM fit, last headphone fit, Clipboard; only ones that
  exist) above the Write button, which now says what goes where. Send to DAC from a result starts the preview as soon
  as a device and slot are ready, or says what is missing. Presets can now be sent to the DAC too (the disabled
  "Write to USER slot" button is now "Send to DAC").

## [9.0.4] - 2026-12-05

### Added
- Device EQ: "Dump for support" (More menu) for any plugged-in USB device, listed or not: it reads the USB ids, the HID
  report descriptor and a few read-only protocol answers, then shows a text dump to copy or save plus a suggested
  device-list entry. It never writes to the device. Android has `hw_probe` for the same.
- The list of supported USB DACs can now be updated without a new app version: a signed device list
  (`devices/catalogue.json`) is downloaded at most once a day (and from Settings, "Check for new devices"), and
  adds or overrides devices on the FiiO, WalkPlay and KT Micro protocols. It only downloads a public file; it is
  verified with the same key as app updates, and a list that fails the check is ignored.
- Device EQ: the TTGK TE-C (USB 3302:43E8, a WalkPlay-chip dongle) is supported: 10 bands with shelves.
  Tested on the device: read, write with read-back, and restore.
- Android: the supported-devices list can now update itself (checked when Device EQ opens, if update checks are on)
  and from Settings > "Check for new devices"; the device report names the list version.
- Android: Device EQ has a "Dump for support" action (also for devices that are not supported yet): it reads
  the device's HID report descriptor and runs a read-only probe, then lets you copy or share the text. Nothing is
  written to the device.

## [9.0.3] - 2026-12-04

### Fixed
- Windows "Update now" (installed and portable exe) opened a stack of command windows, hung on
  `system32\find.exe` and never applied the update: its helper script ran with no console. It now runs hidden and
  finishes. The fix is in the copy doing the updating, so getting this version from 9.0.2 or earlier still needs
  the installer (or the exe) from the release page once; Update now works from then on.

## [9.0.2] - 2026-12-04

### Added
- Android EQ editor: Reset now spreads the bands evenly from 20 Hz to 20 kHz like Windows (the old reset is "Zero
  all gains" in Tools), plus Clear all bands, and "At frequency…" to add a band at a typed frequency (20 Hz to
  20 kHz). Load either side's fit (IEM or headphone), and a device EQ's low-pass/high-pass bands are noted as left out.
- Android EQ editor: your EQ is kept when the app closes, and comes back as it was (Restore goes back to it).
- Android EQ editor: band colour schemes like Windows (Spectrum, Ocean, Sunset, Aurora, Ember, Orchid, Mono accent,
  your own custom 2 to 5 colour gradients and saved schemes). Bands are coloured by frequency rank, with a lightness
  ramp for the dark and light theme; the choice is kept.
- Android presets: the IEMs / Headphones filter now also narrows My Library and Favourites; Favourites can be
  exported on their own; a single preset can be exported to a file as Equalizer APO, AutoEQ or Wavelet (named like
  the PC); an import tells you how many presets were added or already there and lists what it skipped; the "Fits 12
  bands" tile explains the limit; online search accepts a one-character query.
- Android Device EQ: rename a USER slot with the pencil on its card. Names are kept on the phone in the same file and
  format as Windows (names are trimmed and cut at 40 characters, on Windows too).
- Android Device EQ: DAC settings show friendly labels and a dropdown of choices ("DAC filter", "Filter 3") instead of
  raw values, as on Windows.
- Android Device EQ: the Undo button says what it undoes ("Undo: switch back to USER1").
- Android Device EQ: an unread slot offers "Activate and read" right under the chart.
- Android Device EQ: when no DAC is found, "Show all USB devices" is a button on the empty page.
- Android Device EQ: unsupported devices carry a "Not supported" pill and are marked in the device list.
- Android Device EQ: Pre-gain, Bands and Active slot tiles, and a chart legend whose compared slots have an x to stop
  comparing them.
- Android Device EQ: opening a device EQ in the editor first says which bands (low-pass, high-pass...) can't come along.
- Android: the Fit page's number boxes and ranges now match Windows: tilt ±3 dB/oct and ear gain ±8 dB, a number box next to every preference slider, a Reset button for the preferences, bands typed in (1 to 100), the "Fit EQ · placebo strength" button, and the fit's hints under the numbers.
- Android: Advanced limits (match range, max boost and cut, max Q, treble trust and boost cap), Smooth first, Weight by reviewer agreement, Level match (average or at a frequency) and the 711 / 5128 compensation switch; Max out shows the limits it really fits with.
- Android: pick a target curve (Harman, diffuse field, reviewers' own; starred ones first) instead of a target IEM.
- Android: profiles keep every fit setting, the limits, the smoothing and agreement switches, the level match and the target curve, and are listed like Windows (bands, device); the Defaults gain the tab to open on, Smooth first and a typed band count.
- Android: results show the error over the whole matched range next to the error up to 8 kHz, coloured green, yellow or orange; a By frequency range table; the reviewers' spread band; an error-by-number-of-bands chart; the EQ drawing live on the chart while a fit runs; the part outside the matched range dimmed; and a dB-axis zoom in the full-screen chart.

### Fixed
- Fits with **Max out** spent bands on 16-20 kHz: ±12 dB peaks and cuts chasing what is mostly the measuring rig
  (four identical -12 dB cuts at 19.6 kHz on a SnowSky Melody). Max out now fits 20 Hz - 16 kHz, like the normal
  mode, with its widest gain and Q kept; on 12 random IEM pairs that used no bands above 16 kHz (instead of 15) and
  matched 20 Hz - 12 kHz better (0.29 vs 0.35 dB). Shelves still shape the top end.
- When an EQ has more bands than a device (or the editor) holds, a peak above 16 kHz now ranks as a tenth of its
  size when choosing which to keep, and the device re-fit and its "how close" figures look at 20 Hz - 16 kHz.

### Security
- Android: the in-app updater now checks the release's signed `SHA256SUMS` before installing, like Windows.
  An APK that doesn't match, or a release without a signature, is refused (and deleted).

## [9.0.1] - 2026-12-04

### Fixed
- Android Device EQ: FiiO dongles (KA15, SnowSky Melody and others) didn't answer, or only some of the time. The
  app only listened for a reply while it was waiting for one, and these dongles keep just one reply, so most were
  lost. It now listens all the time and keeps every reply, the way Windows does. This applies to every device
  family (FiiO, WalkPlay, KT Micro).
- Device EQ (PC and Android): a FiiO request that gets no answer is sent once more before giving up, and a reply
  whose check byte doesn't match (CRC-8/MAXIM, now understood) is ignored instead of being read as data.
- Device EQ, SnowSky Melody: every write reported "active slot: selected 160, device reports 0" (or 255). The
  Melody's "which slot is playing?" answer just repeats its previous reply, so SquigMatch now only asks right after
  selecting a slot. Read-all finds the playing slot by its EQ and puts it back.
- Device EQ, SnowSky Melody: the pre-gain is stored in whole dB with the fraction dropped (-9.5 became -9, a little
  louder than planned). It is now rounded down to the whole dB before writing.
- Device EQ: a Q read back up to 1 % off what was written (the Melody stores 6.28 as 6.30) no longer counts as a
  failed write.
- Android: importing a fit on the Device EQ page, and sending an EQ from the editor or a preset to the engine,
  failed with "type" whenever a band was a plain peak: default values were left out of the JSON.

## [9.0.0] - 2026-12-03

### Added
- A Windows installer, `SquigMatch-Setup.exe`: installs SquigMatch for your user only (no admin prompt), adds a
  Start-menu shortcut (and a desktop one if you tick it) and an uninstaller in Windows Settings › Apps. The in-app
  updater keeps working. The portable `SquigMatch.exe` is still published too.
- Device EQ: a fit preview before every write. It shows your EQ and the device's version on one graph, how
  close they are, and in plain words what had to change. When an EQ has more bands or filter types than the
  device can store, SquigMatch now re-fits it to the same curve within the device's limits instead of just
  dropping the weakest bands, and keeps it as loud as the original.
- Device EQ: click any slot to see its EQ on the graph, and compare slots against each other. The device can
  only report the playing slot, so other slots show what SquigMatch last read, wrote or restored there.

- Device EQ: Undo for the last device action (switching slots, EQ on/off, DAC settings, writes), a visible
  Restore backup button and "Reset slot to flat".
- EQ editor: Restore (back to the EQ as last loaded), Reset (all bands to 0 dB) and a reset button on each band.
  A removed band comes back with its old settings when you add a band again; a new band goes into the widest
  free gap instead of always at 1 kHz.

- Android: the same Device EQ and EQ editor improvements: fit preview before writing, tap a slot to see
  its EQ and compare slots, the redesigned device screen, Undo / Restore backup / Reset slot, non-audio
  USB devices hidden, 3D knobs, raised band cards in a full-width grid, re-added bands keep their
  settings, and Undo / Redo / Restore / Reset in the editor.

- Equalizer APO: a different profile per output device. Push to Equalizer APO now asks "Use it for:" all
  outputs, or one connected output (say your DAC, while the speakers keep their own profile). Settings lists
  which profile each output uses, with Remove, and flags outputs where Equalizer APO isn't installed. With
  no per-output profiles, config.txt gets exactly the same block as before.
- Target curves: a "Target curve" dropdown on the target card (IEMs and headphones) with the standard targets
  (Harman, Diffuse/Free Field, ISO, KEMAR/5128 DF, Etymotic, IEF Neutral…) and reviewers' own curves (Super 22,
  HBB's Bad Guy, Timmy, Precog and many more), collected from every squig.link site's target list. Fit to a
  curve like to any IEM; curves can be starred, show in Quick pick and are saved in profiles.
- EQ editor: band colour schemes (Spectrum, Ocean, Sunset, Aurora, Ember, Orchid, Mono accent), a custom
  gradient from 2–5 swatches, and saved schemes. Colours follow frequency, low bands darker and high bands
  lighter, and no two bands share a colour.
- Graphs: an Air region (10–20 kHz) on every graph and in the range table; Treble is now 4–10 kHz. The fit
  preview and Android's device charts show the regions too.
- A loading screen while the app starts: the exe shows its icon, large and sharp, straight away while it
  unpacks; the icon then glides up into a card with a progress bar and a checklist that ticks off each part as
  it loads, and the card fades away when the main window is ready.
- Device EQ: connecting a DAC (or choosing it) while on the Device EQ tab reads every slot, not just the playing
  one, and puts the playing slot back. The refresh button looks for devices and reads every slot again.
- Device EQ: slots a unit doesn't really have are found while reading and hidden (the SnowSky Melody's model
  lists USER1–10; a unit may have 3).
- Android: the same on the Device EQ screen. A device is read slot by slot when it's attached or chosen, the
  refresh button reads every slot again, and slots the unit doesn't have are hidden.

### Changed
- EQ editor: 3D knobs, band cards spread across the full width, raised cards and faders.
- EQ editor and Device EQ are much faster: a drag update went from about 64 ms to about 3 ms (smooth at
  240 Hz), and clicking a slot from 34 ms to about 9 ms.
- Device EQ tab redesigned: slot cards with curve thumbnails, a header with the device, an EQ switch and a
  "Write to USER2" button, and a More menu for the rest.
- Mice, keyboards and other non-audio USB devices are hidden from the device list ("Show all USB devices"
  brings them back).
- EQ editor: Reset now resets everything but the number of bands (flat peaks spread evenly across 20 Hz–20 kHz,
  preamp 0 dB); "Zero all gains (keep frequencies)" in Tools is the old behaviour. New bands go into their place
  by frequency, and after "Clear all bands", Add band brings the cleared bands back lowest first.
- EQ editor: faders (and the preamp slider) no longer need the handle hit exactly. Press anywhere on a fader's
  column and it jumps there and follows the drag; Shift drags finely; double-click goes back to 0 dB. They're
  drawn in the band's colour from 0 dB. On Android a tap anywhere on a fader strip sets it too.
- Start-up is a little quicker: the audio filter library now loads in the background after the window opens.

### Fixed
- A small window flickered on screen while the app started (and on the Device EQ tab): some labels and switches
  were shown for a moment as windows of their own before being placed.
- Device EQ: DACs whose name doesn't say "DAC" or "audio" (NiceHCK NK1 MAX) were hidden from the device list.
  Any device Windows has an audio output for is now listed.
- Device EQ on the FiiO KA15 (and other models that always keep 10 bands): writing fewer bands, including
  "Reset slot to flat", left the remaining bands with their old boosts and cuts and failed with "band count:
  wrote 1, device has 10". The unused bands are now written flat, so the slot really is what you asked for.
- The exe crashed on restart after changing the theme ("No module named PyQt6.QtOpenGL"), and the in-app
  update's relaunch had the same problem: the new copy reused the old copy's unpacked files as they were deleted.
- Device EQ found nothing in the 8.6.0-beta.1 exe (the device code wasn't bundled), and Read hung on the
  desktop app. Both fixed and tested on a FiiO KA15, BTR17 and SnowSky Melody.
- A slot switch the device ignores is now reported instead of silently showing "EQ off".
- Device EQ no longer "blinks" every 2 seconds: the background device scan greyed out every control and closed
  open menus.

## [8.6.0-beta.1] - 2026-12-02

### Added
- **Device EQ** (PC: new *Device EQ* tab; Android: USB button in the top bar, or plug the device in): read and
  write the parametric EQ stored inside USB DACs and dongles, so it plays on any phone or computer.
  - **FiiO** (KA15, KA17, BTR13/BTR17, Retro Nano, SnowSky Melody, QX13, K-series, JA11): user slots, choose the
    active slot, EQ off.
  - **WalkPlay-chip dongles** (Moondrop Dawn Pro 2 / Marigold, CrinEar Protocol Max, EPZ, Tanchjim, NiceHCK,
    Truthear KeyX and more): the Custom slot, EQ on/off, DAC filter and gain mode.
  - **KT Micro dongles** (KT02H20, Kiwi Ears, Chu2, Tanchjim One/Bunny/Fission).
  - Write the EQ editor's EQ or the last fit to a slot. It is fitted to the device first (band count, ranges,
    filter types), with a pre-gain that avoids clipping. Copy and paste between slots and devices; open a device's
    EQ in the editor; rename slots.
  - **Safe by design:** every write is backed up first (*Restore backup* puts it back) and read back afterwards to
    check the device stored what was sent. Reset and erase commands are never sent.
  - Devices without a known USB protocol say why: FiiO BTR5 2021 / BTR11 (Bluetooth-only EQ), Qudelix 5K,
    Topping D90. *Copy device report* gathers what's needed to add a new device.
  - Protocols ported from [devicePEQ](https://github.com/jeromeof/devicePEQ) (0BSD) and
    [fiio-k13-control](https://github.com/SmookeyDev/fiio-k13-control) (MIT). **Beta:** tested against simulated
    devices only; please report how your device behaves.

## [8.5.0-beta.1] - 2026-12-02

Hardening release, from an external review of 8.4 (see `docs/review-8.4-response.md`).

### Security
- **Android: new private signing key.** Earlier APKs were signed with a key that was public in the repository.
  **Android users must uninstall the old app once and install this version** (export or note your saved lists
  first). Updates install in place again after that.
- Every release now carries `SHA256SUMS` and an Ed25519 signature. The Windows updater refuses unsigned releases
  and any download that doesn't match, and deletes it.
- Pushing to Equalizer APO with admin rights no longer runs a script from the Temp folder. The commands and a
  hash of every file go straight to the elevated process; a file changed in the meantime is refused. The window
  stays responsive while the UAC prompt is open.
- OPRA presets are downloaded over HTTPS. The update script copes with `%` in folder names.

### Fixed
- Clicks: switching A/B, changing the signal and changing the number of bands now crossfade (25 ms).
- PC and Android agree on the preamp after loading a fit, and on the clipping peak (Android now searches as
  finely as the PC).
- Imported EQ files: a shelf without a Q gets 0.707 (not 1.0), and when a file has more than 12 bands the 12
  strongest are kept, not the first 12.
- Android: switching IEMs/Headphones no longer drops a pending update or download; Variant and Every reviewer
  now work for saved items; the IEMs/Headphones switch waits for the engine; a failed engine start says so.
- Faster: dragging EQ points redraws at most once a frame; the main window does one peak search per change
  instead of three; replaced background tasks are stopped instead of left to finish.
- The "Difference" listening mode explains that it includes the EQ's phase shift.
- The app sends its real version to the measurement sites.

## [8.4.0-beta.1] - 2026-12-02

### Added
- **Preset library** (PC: *Presets* button in the EQ editor; Android: Presets screen):
  - **My Library** and **Favourites**: save the current EQ as a preset, then rename, duplicate, delete,
    favourite and search. Open any preset in the EQ editor; a preset with more than 12 bands keeps its 12 strongest.
  - **Discover**: search about 21,000 published EQs from [AutoEQ](https://github.com/jaakkopasanen/AutoEq)
    (MIT) and the [OPRA](https://github.com/opra-project/OPRA) database (CC BY-SA 4.0), filtered by source and
    IEM / headphone. You can look at a preset without saving it. The indexes are cached for a week and still
    work offline.
  - Import Equalizer APO / AutoEQ text files and SquigMatch library files. Export one preset (APO, AutoEQ,
    Wavelet) or the whole library.

### Fixed
- A failed start-up update check (offline, or GitHub's rate limit) is no longer written to error.log.

## [8.3.0-beta.2] - 2026-12-01

### Fixed
- The release smoke test still expected only the IEMs and Headphones tabs, so 8.3.0-beta.1 was never published.

## [8.3.0-beta.1] - 2026-12-01

### Added
- **Manual EQ editor** (PC: new *EQ editor* tab; Android: *Edit by hand* on the result, or the EQ editor button),
  up to 12 bands:
  - Graph with numbered, coloured band points: drag to set frequency and gain, mouse wheel / pinch for Q,
    double-click to add a band, right-click / long-press for bypass, duplicate, delete and shape. The selected
    band's own curve is shaded; optionally shows the loaded source and target behind.
  - Band inspector (shape, frequency, gain, Q, bypass) and three views of every band: **Knobs**, **Faders** and
    **Table**.
  - Preamp with a clipping warning and **Avoid clipping**; undo / redo.
  - **Load from fit** (a fit with more than 12 bands keeps its 12 strongest), import or paste Equalizer APO /
    AutoEQ text, export or copy APO, AutoEQ and Wavelet files, and **Push to Equalizer APO** on PC. The PC A/B
    player plays the edited EQ while the editor is open.

## [8.2.0-beta.2] - 2026-11-30

### Fixed
- The Windows build failed on beta version numbers (8.2.0-beta.1 was never published); the exe's file
  version now carries the beta number in its last place (8.2.0-beta.2 -> 8.2.0.2).

## [8.2.0-beta.1] - 2026-11-30

### Added
- **Settings** on PC (⚙ Settings, top right) and Android (gear in the title bar):
  - **Themes**: Dark, Light and True black on PC; System, Light, Dark and Black (OLED) on Android, plus a
    wallpaper-colours switch (Android 12+).
  - **Start-up defaults**: bands, device, Max out, shelves and more.
  - **Profiles**: save the current fit settings and preferences under a name; load, rename or delete them.
  - **About & updates**: version, licence, and a **one-click updater** with a Stable / Beta channel. The PC app
    downloads the new exe and swaps itself after closing; Android downloads the APK and opens the system install
    prompt. Optionally checks once at start.
- **Beta channel**: new features are released first from the `beta` branch as `X.Y.Z-beta.N` pre-releases;
  `main` keeps the stable releases.

## [8.1.0] - 2026-11-30

### Added
- **Graph colours** (PC and Android): pick each curve's colour, roll random colours, or reset. Remembered between
  sessions.
- **Full screen graph** (PC: *Full screen*, Esc to return; Android: the expand button).
- **Zoom**: PC: mouse wheel zooms the frequency axis, Ctrl + wheel the dB axis, drag to pan, double-click or
  *Reset view* to return. Android: pinch and two-finger pan in full screen, plus zoom buttons and double-tap reset.
- **Sound regions on the Android graph** (sub-bass to treble), like the PC graph, and faint shading of alternate
  regions on both.

## [8.0.1] - 2026-11-30

### Changed
- Licensed under the MIT License (was the GNU Affero General Public License v3.0 or later).
- The README is now a proper front page: what SquigMatch does, a download link and screenshots of both apps.

## [8.0.0] - 2026-11-29

### Changed
- **The Android app is now native**: Kotlin and Jetpack Compose with Material 3 Expressive, replacing the Toga
  interface. It runs the same Python engine as before (through Chaquopy), so fits match the PC app exactly.
  - Follows the phone's light/dark setting and wallpaper colours (Android 12+), with expressive motion, a
    collapsing title bar, toggle-button groups, the morphing loading indicator and wavy progress bars.
  - Search results appear as you type and scroll into view above the keyboard.
  - The graph animates between fits; drag sideways or press and hold on it to read every curve's value.
  - Installs over the previous app (same id and signing key) and keeps My IEMs, Favourites and the caches.
- The APK is built with Gradle (`android/`); `packaging/build_android.py` runs it. Briefcase is no longer used.

### Removed
- The Toga phone interface (`squigmatch_mobile/app.py` and its helpers), `pyproject.toml` and
  `requirements-android.txt`.

## [7.4.0] - 2026-11-28

### Changed
- **Android app redesigned in Material 3 Expressive** (dark): a large title, an IEMs / Headphones button group,
  big rounded cards, filled rounded fields, pill buttons, connected band-preset groups, Material switches and
  a dark status bar.
- **Phone graph** now matches the PC app: the response chart (target as a soft band with source + EQ inside it)
  with a separate EQ and error chart underneath, each scaled to fit.
- The phone shows the error before → after as a large result tile.

## [7.3.0] - 2026-11-28

### Added
- **Max out** switch (PC and phone, `--max-out` on the command line): the full 20 Hz – 20 kHz range, the most
  gain and Q the device allows, every frequency trusted equally and no soft limits, so the EQ follows even
  extreme differences. A ±20 dB V-shape is matched to within 0.1 dB with 20 bands; a 20 dB notch to within 1 dB.
- Band presets 5, 8, 10, 15, 20, 30, 50 and 100.
- **Push to Equalizer APO** asks Windows for admin rights (one prompt) when the config folder is protected,
  instead of failing. Declining the prompt changes nothing.

### Changed
- **New look** in the style of macOS / iOS: rounded cards, switches, segmented controls, Apple's system colours,
  a dark title bar and Windows 11's Segoe UI Variable font.
- **Easier-to-read graph.** The EQ and the remaining error now have their own chart under the response, so the
  target, source and source + EQ no longer share space with curves around 0 dB. The target is drawn as a soft
  band the green "source + EQ" should run inside. Both scales fit the data (nothing runs off the chart), faint
  grid lines, dimmed area outside the match range, click a legend chip to hide a curve, and hovering shows
  every value at that frequency.
- Fit results are shown as tiles: error before → after, error up to 8 kHz, filter count and preamp.
- The fit follows the curve more closely by default: lighter smoothing (1/24 octave below 5 kHz), Max Q 10
  instead of 6, a start point for every narrow peak or notch, and a final pass that moves the least useful band
  to where it helps most.

## [7.2.1] - 2026-11-16

### Changed
- Licensed under the GNU Affero General Public License v3.0 or later (was all rights reserved).

## [7.2.0] - 2026-11-15

### Added
- **Android app** (`SquigMatch.apk`): search and pick a source and target (or every reviewer's median), fit up to
  100 bands with a device profile and preferences, see the graph and the error, and save, share or copy the EQ
  for Wavelet, Poweramp or a device app. IEMs and headphones, with the same Quick pick lists as the PC app.
  Built with BeeWare Briefcase and Toga; each release now includes the APK.

### Fixed

The rest of the 7.1.0 code review (the interface and number-crunching reviews finished after 7.1.1 was released).

**Interface**
- A fit still running when you loaded another source or target, or pressed Swap, was applied to the new pair and
  reported as done. It is now stopped and discarded.
- After a fit, loading a different IEM kept the old pair's EQ under the new pair's name, so Export and Push wrote
  the wrong EQ. The EQ is now cleared with a note to fit again.
- A slow **+ Stack** download that arrived after you had loaded something else was added to the new IEM's average.
- **+ Stack** with nothing new to add counted the same measurement twice and called it a 2-reviewer median.
- Adding an imported file to a squig.link average made the average "mixed rig" and blocked fitting.
- Library window: a star shown on a model with several variants couldn't be switched off (it added a second
  favourite instead), stars appeared on variants that weren't saved, and sorting moved the selection to a
  different IEM.
- **C: Difference** played the preamp's level drop instead of what the EQ changes. It is now silent wherever the
  EQ is flat.

**Fit and export**
- Shelf filters ignored the Max Q setting and the device's Q range.
- A Max Q below the device's lowest Q stopped the fit with an error.
- The fit pulled a large mid-range difference towards 0 dB (an exact +8 dB came out as +7.6 dB).
- Where a measurement file ends, the missing part of the curve could bend the fit inside the measured range.
- The preamp could miss a narrow peak near 20 kHz by up to 2.6 dB, so the EQ could clip.
- Device tables now warn about any gain, Q or frequency the device can't store, instead of quietly rounding it.
- Stacking a measurement that covers less of the range made the average jump where it ended, and counted the
  part only one reviewer measured as full agreement.
- A file with a hole in it (no points for over half an octave) had the guessed part treated as measured.

**Settings files**
- A `devices.json` of the wrong shape stopped the app from starting, and badly typed entries crashed it later.
  Unusable entries are now skipped and the rest still load.
- A broken rig-compensation file raised errors instead of being ignored.

## [7.1.1] - 2026-11-14

Fixes from a full code review of 7.1.0. The squig.link index is rebuilt once after updating.

### Fixed

**Push to Equalizer APO**
- A profile named `config` replaced Equalizer APO's own `config.txt`, losing your settings. That name is now refused.
- A push could leave `config.txt` empty when it was saved as ANSI and the profile name had characters ANSI can't
  hold (for example `Ω`). The name is now checked before anything is written.
- `config.txt` is kept byte for byte outside SquigMatch's own block: no byte-order mark is added, line endings and
  blank lines stay as they were, and UTF-16 files are no longer scrambled.
- A file in the config folder that SquigMatch didn't write is no longer replaced without asking.
- The pushed profile applies to every device and channel. Before, if `config.txt` ended in a `Device:` or
  `Channel:` section, the profile only applied to that one.

**Finding and loading**
- IEMs whose name ends in a word like "Reference", "Silver" or "Red" were indexed without it ("CrinEar Reference"
  became "CrinEar") and could not be found by name. Such a word is now only treated as a variant when the same
  reviewer also lists the plain model or another version of it. "Zero:RED" is no longer merged into "Zero".
- Search matched the "(3 variants)" tag in the list text, so "aria" returned thousands of unrelated IEMs and
  "blessing 3" returned the Blessing 2. Search now looks at the model, brand, reviewer, rig and variant names.
- **Stack all** and `--stack-all` silently stopped at 12 reviewers and could leave out the one you picked. They now
  use every reviewer, count different spellings of a model ("Blessing 2", "Blessing2") as the same one, and say how
  many were used.
- After **Stack all**, **+ Mine** and **☆** saved the wrong reviewer's measurement.
- Two variants with the same name could not both be saved, and loading the second gave you the first.
- Variant names lost a bracket ("Pre-2019) (Tips: Stock").
- A sign-in or error page received instead of a measurement made that measurement count as missing for a day.
- A damaged `library.json` could stop the app from starting.

**EQ and export**
- The preamp ignored boost below 20 Hz and above 20 kHz, so a low shelf could clip by up to about 4 dB.
- For a device without shelf filters, the device table listed shelves as peaking filters, with no warning, which
  sounds several dB different. Shelves are now shown as shelves, with a warning in the file.
- Device values could be rounded to just outside the device's limits.
- Measurement files with decimal commas and spaces or tabs between columns ("20,000 85,376") were misread
  without any error.
- **Loudness-match bypass** was only accurate for pink noise. With a bass boost, the kick-drum test signal played
  about 5 dB louder than its bypass. The match is now worked out for whichever signal or file is playing.

**Command line**
- `--bands 0` or a negative number quietly fitted one band; it is now an error.
- The "give a source or target" message named options that don't exist, and only appeared after the whole index
  had been built.
- Device limit warnings are shown for the default output format too, not only `--format device`.
- `match --src-file mine.txt "Hexa"` now treats the one name as the target.

### Changed
- The app starts without the listening panel if the audio system fails to start, instead of not starting at all.

### Added
- `SquigMatch.exe --self-test report.json` starts the app without showing a window, writes what it found and
  exits. The release build uses it to check each exe before it is published.

## [7.1.0] - 2026-11-08

### Added
- **Headphones tab** with every feature of the IEM tab and its own index of squig.link's headphone databases.
  On the command line, use `--headphones`.
- **My IEMs / My headphones and Favourites.** Save the loaded source or target (including its exact tip, nozzle
  or mode variant) and load it again from the Quick pick menus.
- **Library window** to browse every IEM or headphone, or just your lists, filtered by brand, model, reviewer,
  tips, nozzle/filter/mode and rig.
- **Up to 100 bands**, with placebo mode above 30. Fits above 24 bands polish only the new band's neighbours,
  which keeps a 100-band fit to seconds rather than minutes.
- Measurements stored as several seatings per channel (`L1`, `L2`, …) are found and averaged.

### Changed
- **Push to Equalizer APO** saves the profile as `<source> to <target>.txt` (editable before saving) and makes it
  the active profile through one marked `Include:` line in `config.txt`.
- Exports default to the same `<source> to <target>` name.
- The frequency axis shows 20 / 50 / 100 … 10k / 20k labels.

### Fixed
- Two headphone databases were listed among the IEMs.
- The frequency-range shading on the graph was solid red and green instead of faint tints.

## [7.0.0] - 2026-11-07

A complete rewrite of the 6.5.0 single-file script as a tested package.

### Added
- Command line (`python -m squigmatch match / search / devices`).
- Unit tests for the maths, squig.link parsing, exports, audio and the interface.
- Device profiles that limit the fit to what a device's PEQ can do, with a table export.
- Median averaging across reviewers, with a spread band on the graph and more weight where reviewers agree.
- Error-versus-bands chart showing where extra bands stop helping.
- Loudness-matched A/B listening (K-weighted).
- Index cache (3 days) and measurement cache (30 days).
- Single-file script (`SquigMatch.py`) and Windows exes (`SquigMatch.exe`, `squigmatch-cli.exe`).

### Changed
- **New fitting method:** the level difference is solved directly, bands are added one at a time where they help
  most, gradients are exact, and the treble is trusted less. Same accuracy as the old 72-start search in about a
  tenth of the time.
- Preferences (tilt, bass, treble, ear gain) are built from real filters, so the target on screen is what gets exported.
- Start-up dropped from 8.6 s to 2.4 s.

### Fixed
- The squig.link directory was parsed wrongly: 10 bogus URLs instead of 124 databases.
- Measurements that didn't cover 20 Hz–20 kHz were extrapolated to absurd values (−150 dB).
- Preference shelves were counted twice after a fit.
- A slow download could overwrite a newer selection.
- Any error inside a button handler closed the app without a message.
- Filter markers were drawn off-screen.
- Changing the band count during playback could crash the audio stream.
- Swap didn't swap the variant lists.
- Measurements from different rigs (711 and 5128) could be averaged or matched without warning.
- Push to Equalizer APO wrote a file that Equalizer APO never loaded.

### Removed
- Unused GPU, SIMD and telemetry code, and the torch, cupy and numba imports it needed.

## [6.5.0] - 2026-10-24

The version 7.0.0 was rebuilt from.

### Added
- 5 to 100 bands, with quick presets and a separate window for long filter lists.

### Removed
- The USB uploader and preset file for FiiO and Qudelix devices, the FIR impulse export, GPU fitting
  (the inspector still checks for CuPy) and the environment repair tool.

## [6.0.0] - 2026-10-24

### Added
- Variant picker for IEMs measured with several nozzles, filters or modes.
- Lower and upper frequency limits for the match, shown on the graph.
- Fit depth presets, from the defaults up to Max.

## [5.3.0] - 2026-10-24

### Changed
- Faster fitting: the error and its gradient are worked out for a whole batch of candidate EQs at once.
- Numba is only used when its version matches the installed NumPy.

## [5.2.0] - 2026-10-24

### Added
- Fallbacks that keep the app running when SciPy or Numba are missing or broken, and a one-click repair.

## [5.1.0] - 2026-10-24

### Fixed
- 5.0.0 didn't start on Python older than 3.12 (a syntax error).

## [5.0.0] - 2026-10-24

### Added
- GPU fitting through CuPy, with a button to install it.
- SIMD and GPU inspector tab showing what the CPU (AVX2 / AVX-512) and graphics card support.

## [4.0.0] - 2026-10-24

### Added
- Preference controls (tilt, bass, treble) applied on top of the target.
- **Stop & Keep Best** during a fit, and an estimate of how long a fit will take.

## [3.0.0] - 2026-10-24

### Added
- Multi-reviewer averager: stack several reviewers' measurements of the same IEM, or all of them at once.
- USB uploader that sends the EQ to FiiO and Qudelix devices, plus a preset file for their apps.
- CPU and GPU load readout.

## [1.0.0] - 2026-10-24

First version.

### Added
- Search across squig.link's reviewer databases with autocomplete; left and right channels are averaged.
- Parametric EQ fit (peaking and shelf filters) from the source IEM to the target, on the CPU or an NVIDIA GPU.
- Graph of the source, target and EQ'd source, with a breakdown by frequency range.
- A/B/difference listening with built-in test sounds or your own files.
- Exports for Equalizer APO (with one-click push), Wavelet (127-band GraphicEQ) and a minimum-phase FIR
  impulse (.wav).

[Unreleased]: https://github.com/3nz0fred/squigmatch/compare/v9.2.0-beta.5...HEAD
[9.2.0-beta.5]: https://github.com/3nz0fred/squigmatch/releases/tag/v9.2.0-beta.5
[9.2.0-beta.4]: https://github.com/3nz0fred/squigmatch/releases/tag/v9.2.0-beta.4
[9.2.0-beta.3]: https://github.com/3nz0fred/squigmatch/releases/tag/v9.2.0-beta.3
[9.2.0-beta.2]: https://github.com/3nz0fred/squigmatch/releases/tag/v9.2.0-beta.2
[9.2.0-beta.1]: https://github.com/3nz0fred/squigmatch/releases/tag/v9.2.0-beta.1
[9.1.2]: https://github.com/3nz0fred/squigmatch/releases/tag/v9.1.2
[9.1.1]: https://github.com/3nz0fred/squigmatch/releases/tag/v9.1.1
[9.1.0]: https://github.com/3nz0fred/squigmatch/releases/tag/v9.1.0
[9.1.0-beta.11]: https://github.com/3nz0fred/squigmatch/releases/tag/v9.1.0-beta.11
[9.1.0-beta.10]: https://github.com/3nz0fred/squigmatch/releases/tag/v9.1.0-beta.10
[9.1.0-beta.9]: https://github.com/3nz0fred/squigmatch/releases/tag/v9.1.0-beta.9
[9.1.0-beta.8]: https://github.com/3nz0fred/squigmatch/releases/tag/v9.1.0-beta.8
[9.1.0-beta.7]: https://github.com/3nz0fred/squigmatch/releases/tag/v9.1.0-beta.7
[9.1.0-beta.3]: https://github.com/3nz0fred/squigmatch/releases/tag/v9.1.0-beta.3
[9.1.0-beta.2]: https://github.com/3nz0fred/squigmatch/releases/tag/v9.1.0-beta.2
[9.1.0-beta.1]: https://github.com/3nz0fred/squigmatch/releases/tag/v9.1.0-beta.1
[9.0.5]: https://github.com/3nz0fred/squigmatch/releases/tag/v9.0.5
[9.0.4]: https://github.com/3nz0fred/squigmatch/releases/tag/v9.0.4
[9.0.3]: https://github.com/3nz0fred/squigmatch/releases/tag/v9.0.3
[9.0.2]: https://github.com/3nz0fred/squigmatch/releases/tag/v9.0.2
[9.0.1]: https://github.com/3nz0fred/squigmatch/releases/tag/v9.0.1
[9.0.0]: https://github.com/3nz0fred/squigmatch/releases/tag/v9.0.0
[8.6.0-beta.1]: https://github.com/3nz0fred/squigmatch/releases/tag/v8.6.0-beta.1
[8.5.0-beta.1]: https://github.com/3nz0fred/squigmatch/releases/tag/v8.5.0-beta.1
[8.4.0-beta.1]: https://github.com/3nz0fred/squigmatch/releases/tag/v8.4.0-beta.1
[8.3.0-beta.2]: https://github.com/3nz0fred/squigmatch/releases/tag/v8.3.0-beta.2
[8.3.0-beta.1]: https://github.com/3nz0fred/squigmatch/releases/tag/v8.3.0-beta.1
[8.2.0-beta.2]: https://github.com/3nz0fred/squigmatch/releases/tag/v8.2.0-beta.2
[8.2.0-beta.1]: https://github.com/3nz0fred/squigmatch/releases/tag/v8.2.0-beta.1
[8.1.0]: https://github.com/3nz0fred/squigmatch/releases/tag/v8.1.0
[8.0.1]: https://github.com/3nz0fred/squigmatch/releases/tag/v8.0.1
[8.0.0]: https://github.com/3nz0fred/squigmatch/releases/tag/v8.0.0
[7.4.0]: https://github.com/3nz0fred/squigmatch/releases/tag/v7.4.0
[7.3.0]: https://github.com/3nz0fred/squigmatch/releases/tag/v7.3.0
[7.2.1]: https://github.com/3nz0fred/squigmatch/releases/tag/v7.2.1
[7.2.0]: https://github.com/3nz0fred/squigmatch/releases/tag/v7.2.0
[7.1.1]: https://github.com/3nz0fred/squigmatch/releases/tag/v7.1.1
[7.1.0]: https://github.com/3nz0fred/squigmatch/releases/tag/v7.1.0
[7.0.0]: https://github.com/3nz0fred/squigmatch/blob/v7.1.0/CHANGELOG.md
