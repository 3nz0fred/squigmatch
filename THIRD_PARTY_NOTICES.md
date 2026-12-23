# Third-party notices

SquigMatch's own code is released under the [MIT License](LICENSE). It uses the components below. Each one stays
under its own licence, and each project keeps its own copyright. Versions are the ones the Windows builds are made
with (`requirements-lock.txt`) and the Android app is made with (`android/app/build.gradle.kts`).

## The Windows builds (SquigMatch.exe, squigmatch-cli.exe, SquigMatch-Setup.exe)

The exes are made with PyInstaller. They contain the Python interpreter and the libraries below, so the whole
program is distributed under terms that are compatible with the GNU GPL v3, because it includes PyQt6 (see the
Licence section of the [README](README.md)). SquigMatch's own source code is still MIT, and the full source is in
this repository. `SquigMatch.py` (the single-file script) does not contain any third-party code; it needs the
packages to be installed separately.

| Component | Used for | Licence |
|---|---|---|
| [Python](https://www.python.org/) 3.10 | The interpreter inside the exes | PSF License (Python Software Foundation) |
| [PyQt6](https://www.riverbankcomputing.com/software/pyqt/) 6.11 | The windows and widgets | GPL v3 (a commercial licence also exists; this project uses the GPL one) |
| [Qt 6](https://www.qt.io/) (PyQt6-Qt6 6.11) | The toolkit PyQt6 wraps, shipped as DLLs | LGPL v3 (some Qt modules are GPL v3 or other open licences, as listed in Qt's own notices) |
| [PyQt6-sip](https://github.com/Python-SIP/sip) 13.13 | The binding module PyQt6 needs | BSD 2-Clause |
| [NumPy](https://numpy.org/) 2.2 | Number crunching | BSD 3-Clause (the wheel also bundles OpenBLAS and parts of GCC's runtime, under BSD and GPL-with-GCC-exception terms) |
| [SciPy](https://scipy.org/) 1.15 | The optimiser and filters | BSD 3-Clause (also bundles OpenBLAS and the GCC runtime) |
| [pyqtgraph](https://www.pyqtgraph.org/) 0.14 | Graphs | MIT |
| [bleak](https://github.com/hbldh/bleak) 3.1 | Bluetooth LE for Device EQ (Windows) | MIT |
| [winrt](https://github.com/pywinrt/pywinrt) projections 3.2 | Windows Bluetooth APIs for Device EQ (Windows) | MIT |
| [requests](https://requests.readthedocs.io/) | Downloads from squig.link, GitHub and the preset sources | Apache 2.0 |
| [urllib3](https://urllib3.readthedocs.io/), [idna](https://github.com/kjd/idna), [charset-normalizer](https://github.com/Ousret/charset_normalizer) | Used by requests | MIT |
| [certifi](https://github.com/certifi/python-certifi) | HTTPS certificate bundle | MPL 2.0 |
| [sounddevice](https://python-sounddevice.readthedocs.io/) 0.5 | A/B listening output | MIT |
| [PortAudio](http://www.portaudio.com/) | Bundled with sounddevice | MIT-style PortAudio licence |
| [python-soundfile](https://github.com/bastibe/python-soundfile) 0.14 | Reading your own audio files for A/B listening | BSD 3-Clause |
| [libsndfile](https://libsndfile.github.io/libsndfile/) | Bundled with soundfile | LGPL v2.1 or later (the codecs it contains, such as libFLAC, Ogg, Vorbis, Opus and LAME, have BSD and LGPL licences; see soundfile's `licensing/license_notes.md`) |
| [hidapi](https://github.com/trezor/cython-hidapi) 0.15 (cython-hidapi, with the HIDAPI library) | Talking to USB DACs in Device EQ | cython-hidapi and HIDAPI are offered under GPL v3, a BSD-style licence or the original HIDAPI licence; SquigMatch uses the BSD-style one |
| [PyInstaller](https://pyinstaller.org/) 6.22 | Builds the exes (build tool; its bootloader is inside each exe) | GPL v2 or later, with an exception that allows distributing the built programs under any licence |
| [Inno Setup](https://jrsoftware.org/isinfo.php) | Builds `SquigMatch-Setup.exe` (build tool only) | Inno Setup licence (free, permissive) |

Qt is dynamically linked as separate DLLs, so you can replace them. PyQt6, Qt and PyQt6's source are available from
the projects' own websites and from PyPI, under the same versions.

## The Android app (SquigMatch.apk)

| Component | Used for | Licence |
|---|---|---|
| [Chaquopy](https://chaquo.com/chaquopy/) 17 | Runs the Python engine on the phone | MIT |
| [Python](https://www.python.org/) 3.10 (built by Chaquopy) | The interpreter inside the app | PSF License |
| NumPy 1.23.3 and SciPy 1.8.1 | The engine's maths (the versions Chaquopy publishes for Python 3.10) | BSD 3-Clause |
| requests | Downloads (same as above) | Apache 2.0 |
| [Haze](https://github.com/chrisbanes/haze) 2.2 | Blur behind the Glass style | Apache 2.0 |
| [Jetpack Compose](https://developer.android.com/jetpack/compose) (UI, Material 3, extended icons), AndroidX Activity and Lifecycle | The interface | Apache 2.0 |
| [Compose Multiplatform](https://github.com/JetBrains/compose-multiplatform) and its Lifecycle library | Screens shared with the desktop app in development | Apache 2.0 |
| [Kotlin](https://kotlinlang.org/), [kotlinx.coroutines](https://github.com/Kotlin/kotlinx.coroutines), [kotlinx.serialization](https://github.com/Kotlin/kotlinx.serialization) | Language and libraries | Apache 2.0 |

Material icons are by Google, under the Apache 2.0 licence. The Android SDK and build tools are not part of the app.

## Data and protocol sources

* **[squig.link](https://squig.link) and the measurement sites** (the reviewers' own squig.link pages). Their
  frequency-response measurements and target curves are their authors' work and stay their property. SquigMatch
  downloads them on demand to your device, keeps a cache there and does not redistribute them. This repository
  contains no measurement data. Please credit the reviewers when you share an EQ made from their data.
* **[AutoEq](https://github.com/jaakkopasanen/AutoEq)** by Jaakko Pasanen: published EQ presets shown in
  *Discover*, downloaded on demand. MIT licence.
* **[OPRA](https://github.com/opra-project/OPRA)**: published EQ presets shown in *Discover*, downloaded on demand.
  Data under CC BY-SA 4.0.
* **[devicePEQ](https://github.com/jeromeof/devicePEQ)** by Jerome O'Flaherty (0BSD) and
  **[fiio-k13-control](https://github.com/SmookeyDev/fiio-k13-control)** by SmookeyDev (MIT): the USB protocols for
  Device EQ were ported from these. No code or binaries from device makers' apps are included.
* **[CrinGraph](https://github.com/mlochbaum/CrinGraph)** (the squig.link graph tool): SquigMatch's comparison view
  re-implements its documented behaviour (channel averaging, imbalance, normalisation) in Python. No CrinGraph
  source code is copied into this repository.
* **[fiio-bta30-protocol](https://github.com/Hypfer/fiio-bta30-protocol)** by Hypfer (the FiiO BTA30 Bluetooth protocol): the
  protocol description used for the Bluetooth Device EQ support. WTFPL (do what you want).
* **[Equalizer APO](https://sourceforge.net/projects/equalizerapo/)** is a separate program (GPL v2). SquigMatch
  does not include it; it only writes text files for it.

All product and company names are trademarks of their owners. SquigMatch is not affiliated with or endorsed by any
of them.

If you think a notice is missing or wrong, please open an issue at <https://github.com/3nz0fred/squigmatch/issues>.
