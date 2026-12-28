# Deliverable 11 — Vendor Android Audio Evidence (Step 2A discovery) & AIP-001 Baseline

**Read-only scope.** All vendor material below was inspected from
`/Users/nicolaskheirallah/Documents/GitHub/公版_7870_2000x1200_国外_带语音_20260918_LiJun/`
without modifying that corpus. Every path in that tree is a vendor artifact, not part of
this repository; line numbers refer to the exact files as inspected on 2026-12-28. Nothing
here proves what is soldered on the owner's 1280×720 board, and no firmware, APK, policy or
DSP setting was changed.

## 1. AIP-001 — authoritative branch HEAD baseline and stale-artifact retirement

Rebuild branch HEAD `40034a8` (`Tune inlining, drop -fno-tree-forwprop and check F1-F6 replies (#7)`)
on `impl/audio-architecture-backlog` into a clean directory and record:

| Artifact | Size | Status |
|---|---|---|
| `openfyt.bin`, fresh branch HEAD `40034a8` | **43,932 B** | **Authoritative branch baseline** |
| `size` text, fresh `40034a8` | **43,912 B** | Authoritative branch baseline |
| `size` bss (`.bss` + `.noinit`), fresh `40034a8` | **5,156 B** | Authoritative branch baseline |
| Flash margin vs `48,128 B` (`LIMIT - BASE = 0x0800E000 - 0x08002000`) | **4,196 B** | Authoritative branch baseline |
| Stack high-water | **3,016 B**, floor `1,536 B` | Authoritative branch baseline |
| `72bb4d6` (`Remove panel-supply options and settle the remaining guesses (#6)`) | `44,200 B` bin, `44,180 B` text, `5,156 B` bss, `3,928 B` margin | **Historical** — the base commit cited by the original audit |
| `build-m0/openfyt.bin` | `47,616 B` (`.bss` `5,176 B`) | **Stale** — do not cite for flash/RAM/CPU decisions |
| `build/openfyt.bin` | `23,284 B` | **Stale** — fails `target/n32g031/tests/board_audio_test.py`; do not use for validation |

`docs/flash-budget.md` (owned by `impl-ci`) carries the same authoritative `40034a8` numbers,
the historical `72bb4d6` record and the stale-artifact caveats. All subsequent AIP-037
flash/stack guards and `audio-board-validation.md` measurements use the fresh branch HEAD
baseline, never `build-m0` or `build/`.

## 2. Export identity, vendor HAL inventory and devicetree audio nodes

Source archive: `headunit-display-export-2026-10-31.zip` (top-level prefix
`headunit-display-export-2026-10-31/`; line anchors below are within the named files).

### 2.1 `evidence/identity.txt`

| Anchor | Observed fact |
|---|---|
| `identity.txt:26` | `ro.board.platform = ums9620` (Unisoc UMS9620 / SC7870) |
| `identity.txt:28`, `:63`, `:76`, `:82` | `ro.boot.hardware = ro.hardware = ro.product.board = ro.product.hardware = uis7870sc_2h10` |
| `identity.txt:33-35`, `:54-57` | Android `13`, SDK `33` (`TP1A.220624.014`); `identity.txt:31`, `:45` fingerprint `UNISOC/uis7870sc_2h10_nosec/uis7870sc_2h10:13/TP1A.220624.014/ls_yyl10251224:user/release-keys` |
| `identity.txt:59` | `ro.fota.platform = SC7870` |
| `identity.txt:60-62`, `:121-122` | `ro.fyt.boardtype = F`, `ro.fyt.platform = ro.fyt.realplatform = sys.fyt.platform = 6318`, `sys.fyt.subplatform = 1` |
| `identity.txt:64` | **`ro.hardware.audio.primary = whale`** — the primary HAL module the vendor Android loads |
| `identity.txt:123-124` | `Physical size: 1280x720`, `Physical density: 160` (matches the owner's 1280×720 unit, not the 2000×1200 app archive) |

### 2.2 `evidence/vendor-library-index.txt`

Only a filename inventory exists in the export; **no `.so` binary bytes were captured**.

| Anchor | Library |
|---|---|
| `vendor-library-index.txt:200` | `/vendor/lib/libsprdaudiohalv7.so` |
| `vendor-library-index.txt:493` | `/vendor/lib64/libsprdaudiohalv7.so` |
| `vendor-library-index.txt:550`, `:593` | `android.hardware.audio.effect@7.0-impl.so` in `/vendor/lib/hw` and `/vendor/lib64/hw` |
| `vendor-library-index.txt:564` | `audio.primary.whale.so` in `/vendor/lib/hw` (matching `ro.hardware.audio.primary=whale`) |
| `vendor-library-index.txt:577-584` | `audio.bluetooth.ums9620.so`, `audio.dp.ums9620.so`, `audio.primary.default.so`, `audio.r_submix.default.so`, `audio.usb.default.so`, `sound_trigger.primary.ums9620.so` |
| `vendor-library-index.txt:15-20`, `:61-63`, `:95`, `:67` | HIDL 7.0/7.1 audio interfaces, `libaudiomiscctl_whale.so`, `android.hardware.soundtrigger@2.3.so` |

### 2.3 Devicetree audio nodes

`evidence/device-tree-index.txt` and `analysis/live-device-tree.dts` inside the same zip:

| Anchor | Node / property |
|---|---|
| `live-device-tree.dts:6867-6875` | `sound@0`: `compatible = "unisoc,vbc-v4-codec-sc2730"`, `sprd-audio-card,name = "sprdphone-sc2730"`, `status = "okay"`, routing to `"Ext Spk"`, `"HeadPhone Jack"`, `"PDM DMIC2"`; `dai-link@0` at `:6876-6898` is `FE_NORMAL_AP01` |
| `live-device-tree.dts:8469-8487` | `sound@1`: `compatible = "unisoc,i2s-null-codec"`, `sprd-audio-card,name = "all-i2s"`, `status = "okay"` — an I2S DAI link with a null codec |
| `live-device-tree.dts:2258-2280` (`device-tree-index.txt:2332-2352`) | `soc/agcp/i2s@56270800`: `compatible = "sprd,agcp-i2s-dai"`, `status` `okay`, `multi-ch = <1>`, `rate-multi = <0x200>` |
| `live-device-tree.dts:3194-3210` (`device-tree-index.txt:1815-1834`) | `soc/aon/spi@400000/pmic@0/audio-codec@1000`: `compatible = "unisoc,ump9620-audio-codec", "sprd,sc27xx-audio-codec"`, `reg = <0x1000>`, `hp-use-inter-pa = <1>` — a PMIC audio codec, not a car amplifier |
| `device-tree-index.txt:124-133`, `:143-146`, `:395-400` | `sprd-pcm-iis` (`unisoc,sharkl5-pcm-platform`), `sprd-routing-pcm` (`unisoc,pcm-routing`), `sprd-compr-audio` |
| `live-device-tree.dts:683-783` | `unisoc,audio_dsp_log`, `audio_dsp_pcm`, `audio_dsp_mem`, `audio_sipc`, `audio_pipe_effect`, `audio_pipe_voice`, `audio-mem-sharkl5` — a Unisoc Audio DSP exists in the SoC devicetree |

**What this establishes:** the Android 13 / UMS9620 host has a real Unisoc audio HAL/DSP path
(`audio.primary.whale.so`, `sprd-audio-card`, UMP9620 PMIC codec, I2S/PCM DAIs). It does
**not** identify the external car amplifier or any DSP/EQ chip wired behind the head unit's
analog outputs.

## 3. LSEC app-layer sound / amplifier constants (JADX sources)

All paths under `jadx_us/sources/com/lsec/core/`.

### 3.1 `util/data/FinalSound.java` — 36-band EQ and sound controls

| Anchor | Constant(s) |
|---|---|
| `FinalSound.java:48`, `:87` | `EQ_BAND_CNT_MAX = 36`, `SRS_BAND_CNT_MAX = 36` |
| `FinalSound.java:14-18`, `:101-105` | `C_EQ_CF=15`, `C_EQ_GAIN=1`, `C_EQ_Q=16`, `C_EQ_TYPE=35`, `U_EQ_CF=18`, `U_EQ_GAIN=9`, `U_EQ_Q=20`, `U_EQ_TYPE=37` — EQ frequency/gain/Q/type |
| `FinalSound.java:22`, `:108`, `:13`, `:100` | `C_HPF_FREQ=29` / `U_HPF_FREQ=31` (HPF), `C_DYNAMIC=38` / `U_DYNAMIC=40` |
| `FinalSound.java:27-30`, `:116-119`, `:38-40`, `:126-128` | `C_P2BASS=34`, `C_P2BASS_FREQ=28`, `C_P2BASS_GAIN=27`, `C_P2BASS_ON=26`, `U_P2BASS*`; `C_SUBWOOF_ON=36`, `C_SUBWOOF_GAIN=23`, `C_SUBWOOF_FREQ=25`, `U_SUBWOOF*` |
| `FinalSound.java:30-44`, `:129-132` | `C_SURROUND_ON=30`, `C_SURROUND_MODE=31`, `C_SURROUND_LEVEL=32`, `C_SURROUND_GAIN=33`, `U_SURROUND_*` |
| `FinalSound.java:23`, `:110`, `:8-9`, `:94-95`, `:60-65` | `C_LOUD=5` / `U_LOUD=11`, `C_BAL_FADE=3` / `U_BAL_FADE=8`, `FIELD_BAL/FADE`, `FIELD_MODE_*` |
| `FinalSound.java:66-73` | Supported sound **module IDs**: `MODULE_NULL=0`, `MODULE_BD3702=1` (+ `MODULE_BD3702_PORT=5`), `MODULE_SPHE8288=2`, `MODULE_SPHE8700=3`, `MODULE_SYS=4`, `MODULE_C32107=6`, `MODULE_C7602=7` |
| `FinalSound.java:46-50`, `:80-86`, `:96` | `C_VOL=0`, `SB_*` 12 sources (`SB_CNT_MAX=48`), `U_CNT_MAX=250` |

### 3.2 IPC sound and amplifier layers

| Anchor | Evidence |
|---|---|
| `util/data/Ipc786_FinalSound.java:5-12`, `:30-38`, `:58-67` | 786 IPC command IDs: `C_SET_LOUDNESS_ON=0`, `C_SET_AMP_ON=1`, `C_SET_SPECTRUM_ON=2`, `C_SET_EQ_MODE=3`, `C_SET_EQ_POINT=4`, `C_SET_FIELD_MODE=5`, `C_FILED_BAL_FADE=6`, `C_SET_SB=7`; `U_AMP_ON=1`, `U_EQ_MODE=3`, `U_EQ_POINT=4`, `U_FIELD_BALANCE=6`, `U_FIELD_FADE=7`, `U_FIELD_MODE=5`, `U_SOUND_BALANCE=8`, `U_SPECTRUM_DATA=9` |
| `ipc/module/main/Sound.java:20-23`, `:62`, `:68-70`, `:96-142` | `DATA = new int[250]`, `mBarVals = new int[36]`, `SB = new int[48]`; `toolkit.getRemoteModule(4)`; registers update codes `0..249`; case `9` writes one of 36 EQ bar values, case `12` handles sound-source state |
| `ipc/module/main/Amp.java:18`, `:42`, `:48-50`, `:76-88` | `DATA = new int[120]`; `toolkit.getRemoteModule(15)`; registers update codes `100..119`; cases `100` and `104` use `updateNotify` |
| `util/data/FinalAmp.java:5-11`, `:20-26` | `C_AMP_TYPE=101`, `C_MISC_BEGIN=100`, **`MODULE_AD83586B=1`**, `MODULE_AD83586B_MCU_PACKET=2`, **`U_AMP_ENABLE=102`**, `U_VER=103`, **`U_AMP_TYPE=104`**, `U_CNT_MAX=120` |

### 3.3 App-layer documentation and customer config

| Anchor | Evidence |
|---|---|
| `docs/12-APP-LAYER-AND-SIGNATURES.md:115`, `:117` | `com.syu.eq` (`190000000_com.syu.eq_a13`, `android.uid.system`, debuggable, 42,496,470 B); EQ presets `sound_mode` (9), `sound_new_mode` (14 incl. `customize_1..5`), `MyEqData` preferences, `sys.lsec.eqconfig`, `sys.lsec.eq_multi_custome`; "new named presets need LSEC signing" |
| `docs/12-APP-LAYER-AND-SIGNATURES.md:19`, `:23` | LSEC is the de-facto platform key; **private key unavailable**; `com.syu.eq` and `com.syu.ms` are `android.uid.system` (`com.syu.eq` also `android:debuggable=true`), neither replaceable without LSEC signing |
| `firmware-audit/appendices/media-connectivity.md:274-282` | `com.syu.eq` fragments (`SoundFragment7738a13`, `DtsFragment7738a13`, `SoundFieldFragment7738a13`, `DynamicBassFragment7738a13`, `SurroundSoundFragment7738a13`, `highpass/Slider`), `MyEqData` prefs `customize_0`, `customize_9..13`, `sys.lsec.eqconfig`; "Changing EQ values directly is MCU/DSP-domain" |
| `firmware-audit/configs-decoded/customer_config.properties:3-4` | `#音效芯片配置 32107/7602` ("sound effect chip config 32107/7602"), **`audio_module = AUTO`** — auto-detection, not a pinned chip choice |

## 4. Explicit caveats and status of AIP-002 / AIP-041 / AIP-043

1. **Constants are supported options, not soldered-chip proof.** `MODULE_BD3702`,
   `MODULE_C32107`, `MODULE_C7602`, `MODULE_SPHE8288`, `MODULE_SPHE8700`, `MODULE_SYS`
   (`FinalSound.java:66-73`) and `MODULE_AD83586B` (`FinalAmp.java:9`) are selectable IDs
   in vendor app code; `customer_config.properties:3-4` sets `audio_module = AUTO` with
   "32107/7602" as comment options. None of these proves which IC is actually on the
   owner's board or wired to PB6/PA13/PB13/PB7/PF0/PF1.
2. **Missing binaries/configs in the export.** `audio.primary.whale.so`,
   `libsprdaudiohalv7.so`, `android.hardware.audio.effect@7.0-impl.so` appear **only as
   filenames** in `evidence/vendor-library-index.txt`; the export contains no
   `audio_policy_configuration.xml`, no `dumpsys media.audio_flinger`, no `lshal`, and no
   audio HAL ELF bytes. Effects, mixer ports, stream routing and DSP control surfaces
   therefore remain **unverified**.
3. **2000×1200 package vs 1280×720 export mismatch.** The corpus directory name and
   `docs/12-APP-LAYER-AND-SIGNATURES.md:3`, `docs/01-EXECUTIVE-SUMMARY.md:3` describe a
   **2000×1200** app-layer build, while `headunit-display-export-2026-10-31.zip/evidence/identity.txt:123`
   reports **1280×720** from the owner's live unit. `docs/18-COM-SYU-MS-MODIFICATION-KEYS.md:7`
   explicitly warns: the owner's unit is 1280×720 and the 2000×1200 `2026-09-18` archive,
   its `config.txt` (`ro.sf.lcd_density=240`, `sys.lsec.status_bar_height=100`) and its
   2000×1200 APKs **must not be flashed on it**. Static constants from that archive are
   evidence of vendor capability, not a flashable or device-matched configuration.
4. **LSEC platform-key signing blocker.** `docs/12-APP-LAYER-AND-SIGNATURES.md:19,23` and
   `docs/10-SECURITY-POSTURE.md:66` state the LSEC RSA-2048 private key is absent;
   `docs/22-COM-SYU-MS-KEY-INVESTIGATION.md:73` records a device-observed rejection of a
   modified OTA (`sqlup: Signature verification failed`, `sqlup: error: 21`). Rebuilding or
   replacing `com.syu.eq` or `com.syu.ms` (both `android.uid.system`) is blocked; only
   non-invasive property/config routes (e.g. `sys.lsec.eqconfig`, `MyEqData` custom curves)
   are available without the platform key, and those still need live-device verification.

### What AIP-002, AIP-041 and AIP-043 become with this evidence

- **AIP-002 (vendor discovery gate): partially advanced, still OPEN for hardware.**
  Step 2A confirms the Android 13 `ums9620`/`uis7870sc_2h10` host loads
  `audio.primary.whale.so`, has a Unisoc audio DSP in devicetree, and exposes a 36-band EQ
  plus module-ID constants (`FinalSound.java`, `Ipc786_FinalSound.java`, `FinalAmp.java`).
  It does **not** close the gate: the amplifier/effect chip actually soldered on the board,
  the HAL binary, `audio_policy_configuration.xml`, `dumpsys media.audio_flinger`, I2C/I2S
  bus capture, and the analog GPIO wiring are still missing. AIP-002 stays
  **BLOCKED on physical board/device discovery**; this document narrows what to look for
  (module IDs BD3702 / C32107 / C7602 / SPHE8288 / SPHE8700 / AD83586B, `audio_module=AUTO`,
  `whale` HAL) rather than authorizing any register map.
- **AIP-041 (EQ/FIR/crossover/time-alignment/dynamics/bass on vendor or external DSP):
  still BLOCKED.** Static vendor app constants show the *stock Android / vendor DSP layer*
  has 36-band EQ, HPF, P2BASS, subwoofer, surround, loudness and dynamic controls, so the
  capability likely exists upstream of the MCU — consistent with "no DSP on N32G031".
  Because the HAL binary, DSP control protocol and LSEC signing are unavailable, no
  preset, coefficient or acoustic improvement may be built or claimed; M1–M11 measurements
  (`docs/audio-board-validation.md`) and a live stock baseline remain mandatory first.
- **AIP-043 (advanced DSP control panel): still BLOCKED and now constrained by signing.**
  The companion UI cannot gain verified EQ/crossover graphs or routing controls until a
  verified control surface exists (AIP-002) and a non-LSEC-signed path is proven. Its
  capability masks must hide every unverified feature and expose unknown sentinels rather
  than rendering the 36-band `FinalSound` or `MODULE_*` constants as if they were active
  on the owner's 1280×720 unit.
