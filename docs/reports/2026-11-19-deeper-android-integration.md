# Deeper Android integration for Skye (brainstorm, no code)

Date: 2026-11-19. Phone: **TECNO Spark 10 Pro (KI7)**, MediaTek **Helio G88 (MT6769 family)**, Android 13 / HiOS 13.
(Model and chip come from the repo's own adb notes in `jarvis-review/docs`; not re-read live over adb today.)

## TL;DR
- A custom ROM is **not worth it**, but the coordinator's earlier reason was wrong. The KI7 bootloader is **unlockable** (OEM unlocking + `fastboot flashing unlock` is reported for this model, and MT6769 is supported by mtkclient as a fallback). The real blockers are: no official ROM for KI7 (no LineageOS/crDroid/Elixir device tree), GSIs on TECNO MediaTek are buggy (camera, fingerprint, VoLTE, NFC), unlocking **wipes the phone**, and an unlocked bootloader **fails Play Integrity**, which puts M-Pesa, banking apps and Google Wallet at risk.
- The big wins are all **no-ROM, no-root**: one-time adb grants from the Dell, the assistant and call-screening roles, and optionally **Device Owner**, which gives cable-free silent updates.

## 1. Custom ROM / GSI on the KI7
| Question | Answer |
|---|---|
| Official ROM (LineageOS, crDroid, Elixir)? | **None.** TECNO doesn't keep up kernel sources, so nobody maintains a device tree. |
| GSI via Project Treble? | Possible: Android 13 launch device, arm64, A/B, dynamic partitions. Expect broken or partial camera, fingerprint, VoLTE and auto-brightness, plus no OTA. You become the maintainer. |
| Bootloader unlock? | Reported working via Developer options > OEM unlocking > `fastboot flashing unlock`. mtkclient (BROM) is the fallback on MT6769, but newer preloaders may be patched. |
| WhatsApp | Works on a ROM or with root. It doesn't check integrity. |
| M-Pesa app, banks, Google Wallet | **Unreliable.** Since 2025, Play Integrity "device" verdicts on Android 13+ are hardware-attested. After Google's Feb 2026 key revocation, leaked-keybox spoofing mostly died. Hiding root (Magisk DenyList, Shamiko, PIF) is a cat-and-mouse game that can break after any update. *USSD *334# keeps working regardless.* |
| Risks | Full data wipe on unlock (Skye DB, WhatsApp, M-Pesa re-register). Soft-brick if the wrong vbmeta or preloader is flashed (recoverable with SP Flash Tool and the stock KI7 firmware; a preloader mistake can hard-brick). TECNO warranty void. HiOS OTAs stop. |

**Verdict:** "We just plug Skye into an existing build" doesn't exist for this phone. The best case is a generic GSI with hardware bugs and money apps at risk. Skye doesn't need it.

## 2. Deeper integration WITHOUT a ROM (ranked by risk)

### A. One-time adb grants from the Dell (zero risk, survive reboots)
- `pm grant <skye> android.permission.WRITE_SECURE_SETTINGS`: Skye can re-enable its own accessibility and notification-listener services after HiOS kills them, toggle Do Not Disturb, location mode, Private DNS, animation scale and Adaptive battery. The single biggest win.
- `dumpsys deviceidle whitelist +<skye>` and `cmd appops set <skye> RUN_ANY_IN_BACKGROUND allow`: stops HiOS from killing Skye (TECNO is one of the most aggressive killers).
- `appops`: SCHEDULE_EXACT_ALARM, GET_USAGE_STATS (exact per-app screen time without asking), SYSTEM_ALERT_WINDOW.
- `pm grant ... READ_LOGS` / `DUMP` (optional): battery stats and charging history for the body/sleep picture.

### B. Roles Android gives any app (no adb)
- **Default digital assistant** (VoiceInteractionService): a long-press gesture opens a Skye overlay that receives the *current screen's structure and a screenshot*, so "Skye, what's this?" works on any app: add this WhatsApp class announcement as a task, log this payment. No voice needed.
- **Call screening role** (CallScreeningService): Skye sees every incoming call before it rings and can silence it during class or gym, reject spam, or log "missed while in class, remind me".
- **Notification listener** (already have): the direct **Reply** action lets Skye answer WhatsApp messages without opening WhatsApp ("in class, will call at 4").
- **Accessibility** (already have): read and tap other apps. HiOS kills it, which A fixes.

### C. Shizuku, or Skye's own wireless-adb client (low risk)
Gives Skye a shell-level identity (uid 2000) without the Dell: `pm install` (silent **self-updates over Wi-Fi**), `svc wifi/data`, force-stop apps, `cmd notification`, `input` events. **Catch:** it dies on every reboot and needs Wireless debugging re-armed on Wi-Fi (one tap after pairing once). Good, not bulletproof.

### D. Device Owner (strongest no-root option, medium effort)
`dpm set-device-owner <skye>/.Admin` once from the Dell. **Requires no accounts on the phone at that moment**: temporarily remove the Google, WhatsApp-backup and TECNO accounts, run the command, then add them back. No wipe needed.
Unlocks: **silent install and updates with no prompt, permanently, even after reboot** (fixes cable-free OTA for good), auto-grant Skye's own runtime permissions, block Skye from being uninstalled or killed, set global settings, lock-task focus mode (lock the phone to study apps during a session), suspend distracting apps on a schedule, keep-alive and always-on VPN (**force Tailscale on** so the Dell link never drops).
Risks: removal only from inside Skye (`clearDeviceOwnerApp`) or a factory reset. HiOS sometimes shows a "managed device" banner. Brian needs the exact steps on a calm day, with a backup first.

### E. Root on stock HiOS (Magisk/KernelSU) without a ROM
Unlocks everything (read the WhatsApp DB, true call recording, CPU and charging control, system-app privileges), but needs the unlock and wipe, and puts M-Pesa and banking at risk exactly like a ROM. **Not recommended.**

## 3. What each option makes Skye able to do (Jarvis list)
| Ability | Needs |
|---|---|
| Never killed, services self-heal | A |
| Silence phone and calls in class or gym automatically | A (DND) + B (call screening) |
| "What's on my screen? Add it." | B (assistant) |
| Auto-reply to WhatsApp with context | B (notification reply), already possible |
| Exact screen time and phone-use at bedtime | A (usage stats) |
| Cable-free silent updates | D (best) or C |
| Tailscale always on, so the Dell link holds | D (always-on VPN) |
| Lock the phone to study apps during a session | D (lock task, suspend apps) |
| Toggle Wi-Fi or data, kill apps | C |
| Read app databases, record calls | E only. **Not worth the money-app risk.** |
| Wake word / voice | Excluded (Brian: no voice) |

## 4. Ranked recommendation
1. **A + B now.** Zero risk, about one hour of adb from the Dell plus app code. Biggest felt difference: Skye stops dying, owns calls and DND, and reads the screen on demand.
2. **D, Device Owner**, once A and B are stable. It's the true "Skye owns the phone" step and fixes OTA and the Tailscale drops permanently. Plan a backup and a 20-minute account dance.
3. **C** only if D is rejected (a weaker version of the same update powers).
4. **No ROM, no root.** Revisit only if Brian buys a phone with official LineageOS support (Pixel, some Xiaomi or Motorola). Even then, banking apps on a ROM stay a gamble.

**Truly impossible on this phone without root:** reading other apps' private data, two-sided call recording, and being a real system app. Everything else Jarvis-like is reachable.

## Sources
- [DroidWin: unlock bootloader on TECNO Spark](https://droidwin.com/unlock-bootloader-tecno-spark/), [androidbiits: KI7 unlock](https://androidbiits.com/unlock-bootloader-tecno-spark-10-pro-ki7-easily/), [romprovider: Spark 10 Pro root](https://romprovider.com/unlock-bootloader-root-tecno-spark-10-pro/), [XDA: Spark 10 Pro tag](https://xdaforums.com/tags/tecno-spark-10-pro/)
- [mtkclient](https://awesome.ecosyste.ms/projects/github.com%2Fbkerler%2Fmtkclient), [Hovatek TECNO root threads](https://www.hovatek.com/forum/thread-45205.html)
- [Android Authority: Play Integrity hardware attestation](https://www.androidauthority.com/google-play-integrity-hardware-attestation-3561592/), [Feb 2026 keybox / RKP change](https://pupuweb.com/is-rooting-dead-for-banking-apps-after-the-february-2026-rkp-update)
