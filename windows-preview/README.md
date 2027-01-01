# SquigMatch for Windows

## Installed Windows preview

If a release lists **SquigMatch-Desktop-Setup.exe**, run it to install **SquigMatch Preview** alongside
the current app. Java and the Python engine are included. The usual **SquigMatch-Setup.exe** installs Qt.
The portable archives below predate this installer.

1. Close the Qt app so its latest changes are saved. If you set `SQUIGMATCH_HOME`, remove that override
   for the preview before launching it so the apps use separate folders.
2. Open **SquigMatch Preview** from Start. It can copy your Qt settings, lists, presets and EQ history
   once into `%APPDATA%\SquigMatch`. Check your saved presets. Changes in either app stay separate.
3. Use **Check now** in About to check the selected release channel. You can turn off checks at startup.
   If a preview update is available, choose to download it, then install it after verification.
4. To switch back, close the preview and open **SquigMatch**. Export any EQ you want to take back first.
   Removing **SquigMatch Preview** in Windows Settings leaves the Qt app and both data folders in place.

See the [privacy details](../PRIVACY.md#windows-preview) and [component notices](../THIRD_PARTY_NOTICES.md).
To build from source on Windows, run `py -3.10 packaging/build_compose_desktop.py` and then
`py -3.10 packaging/build_preview_installer.py` with Inno Setup installed.
Windows builds select icons from the compiled app and its dependencies automatically. To diagnose a
missing icon, pass `--full-icons` to the first command or `-PfullIcons=true` to Gradle.

### Installed files and diagnostics

The default installation folder is `%LOCALAPPDATA%\Programs\SquigMatch Preview`. It contains the preview
launcher, `LICENSE.txt`, `THIRD_PARTY_NOTICES.md` and `PRIVACY.md`. The Java runtime includes its own
licences in `runtime\legal`. The engine in `app\resources\sidecar` runs locally.

For startup problems, use **Settings & Appearance** and **Open log folder**. If the app cannot open,
look for `error.log` in the data folder, normally `%APPDATA%\SquigMatch`. The log is created only when
an error is recorded. Share only the file you intend to send. The folder also contains your saved data.

To save a device support dump, use **Save** in its dialog. To edit a proposed device EQ, select
**Edit in editor** in the write preview. This cancels the pending write. Preview the edited EQ and
confirm again to write it.

### If a preview upgrade stops partway through

1. Let any current operation finish, then close the preview. Keep the Qt installation and both
   data folders intact. If you need to keep working, open the original **SquigMatch** from Start.
   Its library still contains the edits made in Qt. New edits made in Compose stay in Compose.
2. Use the verified **SquigMatch-Desktop-Setup.exe** for the version you intended to install.
   Rerunning it can replace missing runtime files. Do not point it at the Qt installation.
3. If setup reports another version in the folder, stop and check the location. If you can confirm
   it is the damaged **SquigMatch Preview** program folder, close the app and rename that folder
   to an unused name to keep it for recovery. Leave the data in `%APPDATA%\SquigMatch` in place.
   Run the preview installer again. If you cannot identify the folder, leave it alone.
4. Open the preview and check your library, settings and a saved comparison before doing further
   work. If the app reports a newer data format, reinstall the compatible newer version.
   Keep the set-aside folder until you have checked the recovered installation.

### Restoring a backup

Open **Settings & Appearance → Data backups → Restore backup…**. Select a version and date, then
choose **Restore on next launch**. You can cancel in the same section before restarting.
Close and reopen the preview. It saves the current files first, then replaces only matching files
from the selected copy. This includes local settings, lists, presets and slot names. Device EQ,
device write backups and downloaded measurements stay untouched. To undo the replacements,
select the **before-restore** copy before it rotates out of the three most recent automatic backups.
The preview checks the list of saved files at selection and again on restart. If a data file is
missing or an unexpected data file appears, choose another intact backup. Cancel a pending
restore in Settings before choosing again. Older backups without an inventory remain available.
A backup containing extra files is kept. When copying trial data, the preview ignores pending restores and downloaded updates.

If the preview pauses saved data import because it cannot recognise `qt-import.json`, check that
you are running the correct app version. If needed, restore a known good backup that includes
the import record. Deleting the record can bring back items you removed after the original import.

### Browsing a large library

Open **Library** or **Browse**. The Windows preview shows up to 300 matches per page.
Choose **Next** or **Previous** to move through the results. Changing the filters or sort
order returns you to the first page. Use the star or check mark to update a saved list
without replacing a curve. **Source** and **Target** load the selected measurement.

### Exploring Match and Compare charts

In builds with mouse controls, point at a curve to read the frequency and levels. Roll the wheel
to zoom around that frequency, then drag left or right to move along the frequency axis.
Hold **Ctrl** while rolling to change the dB scale. Double-click to reset both axes.
Compare uses the current zoom when you export a PNG.

## Portable builds from 29 December

Use the files on the **engine/beta** branch. These are unsigned previews with matching EQ engines. The title bar still shows beta.5. No installer, update or change to the stable channel is involved. These packages are from 29 December: the source on this branch is newer ([what changed](../docs/plans/handoff-2026-12-30.md)).

- [Compose.zip](Compose.zip) includes the Compose app, local Python worker, bundled JVM and Check-SquigMatch.exe.
- [Qt6.zip](Qt6.zip) includes the desktop Qt app.
- [SHA256SUMS](SHA256SUMS) records the exact archive hashes.

Download each file through its GitHub file page or use Git LFS from a checkout of this branch. A tiny text file is only an LFS pointer. Avoid GitHub's source ZIP for the binaries.

```powershell
git lfs pull --include="windows-preview/*.zip"
Set-Location windows-preview
Get-FileHash -Algorithm SHA256 .\Compose.zip, .\Qt6.zip
Get-Content .\SHA256SUMS
```

Compare the two hashes before extracting to a new folder. Keep each application directory intact.

```powershell
Expand-Archive .\Compose.zip .\Pair
Expand-Archive .\Qt6.zip .\Pair
Set-Location Pair
.\Check-SquigMatch.exe --self-test
```

On some processors this older check reports "Unexpected fit" although nothing is wrong; the source is fixed. The check uses a disposable home and generated data. For an interactive preview use a **new PowerShell window** and the commands below. Direct launches use normal data locations. The interactive apps may fetch the catalogue. Keep hardware writes, updates and Equalizer APO changes outside the comparison.

```powershell
$preview = Join-Path $env:TEMP ("SquigMatch-" + [guid]::NewGuid())
$env:SQUIGMATCH_NO_DEVICE_SCAN = "1"
$env:SQUIGMATCH_HOME = Join-Path $preview "Qt6"
Start-Process .\Qt6\SquigMatch.exe
$env:SQUIGMATCH_HOME = Join-Path $preview "Compose"
$env:JAVA_TOOL_OPTIONS = '"-Dsquigmatch.home=' + $env:SQUIGMATCH_HOME + '"'
Start-Process .\Compose\SquigMatch.exe
```

## Rebuilding the diagnostic companion

From the repository root in a Windows Python 3.10 environment with psutil and PyInstaller, generate the manifest from this checkout and freeze the validation runner. Use the same source revision as the packaged app.

```powershell
python -c "import sys,json,pathlib;sys.path.insert(0,'packaging');import profile_windows as p;pathlib.Path('build').mkdir(exist_ok=True);pathlib.Path('build/package-check.json').write_text(json.dumps(p.manifest()))"
python -m PyInstaller --onefile --noupx --exclude-module check_bundle --exclude-module PyInstaller --add-data "build/package-check.json;." --name Check-SquigMatch packaging/profile_windows.py
```

Place the resulting EXE next to the Compose folder. See the [measurement report](../docs/plans/engine-beta.md), [engine review](../docs/plans/eq-engine-review-2026-12-29.md) and [roadmap](../docs/plans/roadmap.md).
