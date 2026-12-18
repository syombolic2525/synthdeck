# SynthDeck TiMidity++ 2.15.0 engine for CFG Studio

The four `libtimiditycli.so` binaries are built from SynthDeck's
`jni/timidity` source tree. That tree is derived from TiMidity++ 2.15.0 and
contains SynthDeck's audio-quality changes, so the CFG Studio CLI is not an
unmodified upstream build. The same source tree is compiled for the Windows
`timidity.exe` and for Android playback.

The measurement CLI follows the Android playback pipeline: float mixing and
limiting, the Gaussian resampler (`--resample=g`), an 11-bit internal audio
buffer, and 16-bit WAV output with TPDF dither. Both the Windows and Android
builds use `-ffp-contract=off` and the same rounding and rint behaviour, so the
rendered PCM matches across the two platforms.

The source remains available under the GNU General Public License version 2.
See `app/src/main/assets/licenses/native/timidity-cli/COPYING` and the GPL-2.0
license at the repository root.

- Upstream project: https://timidity.sourceforge.net/
- Upstream archive: https://backup.salixos.org/daily.6/repo/x86_64/extra-15.0/source/audio/TiMidity%2B%2B/TiMidity%2B%2B-2.15.0.tar.xz
- Upstream archive SHA-256: `9eaf4fadb0e19eb8e35cd4ac16142d604c589e43d0e8798237333697e6381d39`

The Android build files are `Android.cli.mk` (copied into the staging tree as `Android.mk` by `build-cli.ps1`), `generated/config.h`,
`generated/interface.h`, and the generated `generated/newton_table.c`. They
disable desktop/network subsystems and select the 48 kHz-capable command-line
player used for offline rendering. Run `build-cli.ps1 -InstallToApp` to rebuild
the four `libtimiditycli.so` binaries from the SynthDeck source tree.
