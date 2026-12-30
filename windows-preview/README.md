# Engine beta · Windows portable builds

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
