# Privacy

SquigMatch has no accounts, no analytics and no telemetry. It does not send any personal data anywhere, and it has
no servers of its own. Everything it does with your EQs, library and devices happens on your own PC or phone.

## What it sends over the network

SquigMatch only makes plain download requests (HTTPS) to these places, and only when you use the feature that
needs them:

| To | Why | When |
|---|---|---|
| squig.link and the reviewers' own sites listed there | The site list, the list of measured IEMs and headphones, measurement files and target curves | When you search or load something, and when a cached index is older than 3 days (measurements: 30 days) |
| `raw.githubusercontent.com` (AutoEq) and `opra.roonlabs.net` (OPRA) | The lists of published EQ presets, and the preset you open, in *Discover* | When you open *Discover* (the indexes are kept for a week) |
| `api.github.com` and `github.com` (this project's releases) | Checking for a new version, and downloading it with its signature file | The check: when you press *Check for updates* or *Check now*, and at start unless you turn that off in Settings. The download: only when you ask for it |
| `github.com` (this project's `devices` release) | The signed list of supported USB DACs (`catalogue-v2.json`, `catalogue.json` and their signatures) | When you press *Check for new devices*, and at most once a day while update checks at start are on (the default) |

Every request carries the usual information any web request does: your IP address, and a User-Agent that says
`SquigMatch/<version>` (or `SquigMatch-updater`). Those sites may log that, as any website does. Nothing you
type, save or fit is included in a request. The model you search for appears only as the name of the file being
downloaded.

In 9.2.0, *Find similar* can also download up to 40 more measurements when few are cached. You can switch that off.

A share code or link you import, and database addresses you enter to build a rig converter, can point at other sites; the app downloads from those too.

If you are offline, the app keeps working with what is cached.

## What it stores on your device

### Windows preview

The installed preview keeps its own files in `%APPDATA%\SquigMatch` by default. On first use it can copy
settings, lists, presets, recent EQs, saved comparisons, band colours, slot names and the open EQ from
the Qt app. This happens locally. Later changes stay in the app where you made them. The preview keeps
up to three copies of selected user files under `backups` across version changes and restores.
Choosing a backup in Settings stages a local copy until you cancel or restart to apply it. Uninstalling leaves
this folder and your data in place. Setting `SQUIGMATCH_HOME` overrides the default for both Windows apps.

The preview records unexpected errors locally in `error.log` in the data folder. Each entry contains a
timestamp, the stage that failed, the exception type and locations in the app code. It leaves out error
messages, file paths, request contents and engine output. The log starts over when the next entry would
take it past 256 KiB. **Open log folder** in Settings opens the data folder. The app does not upload the log.
A support dump is separate. If you choose **Save**, you choose where to store the text file.

Release checks use GitHub as described above. The installed preview requests its own installer
(`SquigMatch-Desktop-Setup.exe`) when you choose to download an update. You choose when to install it.

### Current Windows app

The Qt app stores its files in `%USERPROFILE%\.squigmatch` (or the folder in the `SQUIGMATCH_HOME` environment
variable):

* settings (`ui.json`), your graph colours and band colour schemes;
* My IEMs, favourites, profiles and your preset library (`library.json`, `presets.json`), and your own device
  limits (`devices.json`);
* saved comparisons (`compare-sets.json`), your recent EQs (`eq_history.json`), the downloaded device list, and a
  rig converter if you load one;
* caches of the squig.link indexes, measurements, target curves and online preset lists;
* Device EQ: a backup of a slot before every write, and the slot names and last-known EQs the app keeps, per device
  (`device-backups`, `device-slots`);
* which Equalizer APO profile each output device uses (`apo-outputs.json`);
* an error log (`error.log`), which stays on your PC. It is never sent. If you report a bug, you choose whether to
  share it.

The Android app keeps the same kind of files in its own private app storage. Other apps cannot read it. Uninstalling
the app removes it. If Android backup is on, Android may copy these files to your Google account.

You can delete these folders or files at any time; the app creates what it needs again. Uninstalling SquigMatch
on Windows does not remove `.squigmatch`, so delete it yourself if you want it gone.

## Devices and other programs

* **Device EQ** talks only to USB DACs and paired Bluetooth DACs. It reads and writes the EQ and DAC settings of
  the device you are working with, and sends nothing to the internet. On Android, USB access needs your permission
  for each device.
* **Equalizer APO:** SquigMatch writes `config.txt` and profile files in Equalizer APO's folder only when you press
  *Push*. It asks Windows for admin rights only if that folder is protected.
* **A/B listening** plays through the sound device you choose. Your own music files are read on your PC and are not
  uploaded.
* **Android permissions:** Internet (for the downloads above), "install packages" (so the in-app updater can
  open the system install screen), Bluetooth ("Nearby devices" on Android 12 and newer, for paired DACs; nothing
  is scanned) and keeping the phone awake during Bluetooth DAC operations. USB access for Device EQ is asked for
  per device. Saving and sharing go through Android's own screens.

## Questions

Open an issue at <https://github.com/3nz0fred/squigmatch/issues>.
