# Skye — Vision Board

**North star:** Skye should feel like one intelligent personal system, not a collection of separate features. The launcher is the first real product: useful, fast, dependable, private by default, and installable by other people. A custom Android OS is a later ambition, not a shortcut around making the launcher excellent.

## 1. Product order

### Now — finish the launcher as a coherent product
- Make the home screen, Today/Week, Spending, Body, messages, places, routines, reminders, briefs, and settings share one trustworthy picture of the user's life.
- Keep one canonical context and source of truth. Changes must flow through the same records, policies, reminders, summaries, and feedback loop rather than each screen calculating its own version.
- Separate **confirmed facts**, **observed history**, **learned routines**, **predictions**, and **unknown/stale data**. Skye must not turn a failed read into “nothing is happening,” claim an action succeeded before verification, or confidently act on an uncertain message.
- Let deterministic code own storage, scheduling, permissions, risk tiers, and action execution. Models may interpret and recommend through a bounded contract; they must not bypass privacy or permission policy.
- Phone-first and offline-capable. The Dell is an optional reasoning/backup resource, never a dependency for the launcher, reminders, or core personal records.
- Self-healing must be bounded, auditable, verified after an attempted recovery, and honest when the phone or Dell cannot be inspected.
- Preserve Brian's existing visual direction; prioritise behaviour, responsiveness, coherence, and reliability over redesigning UI that is already acceptable.

### Release gate — prove the current phone build
The TECNO Spark 10 Pro is the first reference device. Before treating its build as a release candidate:
1. Run CI on the exact commit and keep the failing-test count at zero.
2. Fix core data-read failures that are currently converted to empty lists in the context build; critical sources should report **unknown/degraded**, not imply that no tasks, classes, or reminders exist.
3. Run the current Android instrumentation suite on the physical phone, then complete an updated end-to-end checklist for the current launcher redesign. The September device pass is evidence for that older build, not a sign-off for today's code.
4. Verify upgrades and Room migrations preserve data; test task/reminder actions for duplicates, lost writes, wrong status, and offline/Dell-down behaviour.
5. Measure cold start, tap/gesture responsiveness and frame times, background CPU/battery use, thermal behaviour, ANRs, and reminder delivery after reboot and Doze. Keep settings changes opt-in and read back any state Skye claims to have changed.
6. Audit privacy boundaries, consent and permission explanations, handling of notification/message/financial/location data, backup/export rules, and the Play Store policy impact of sensitive Android APIs.

“Perfect” is not a realistic engineering gate. The target is **no known release-blocking defects, measured behaviour, honest degraded states, and a repeatable test result on the exact build**.

### Next — small multi-phone compatibility beta
Start on other phones after the reference-device release gate passes. Use at least two deliberately different Android devices/OEMs and API levels. Check setup and permissions, default-home selection, gestures, app drawer/package updates, notification badges, background limits, alarms, migrations, offline mode, battery optimisation, performance and recovery. Record device model, Android version, build SHA, pass/fail, logs and screenshots for each failure. Do not infer compatibility from an emulator or one successful phone.

### Then — closed testing and Play Store readiness
- Give testers a clear privacy/permission explanation and an easy way to report defects.
- Validate the full user journey with real, consented data—not only fixture tests.
- Review accessibility-service use and other sensitive permissions against current Play Store requirements before public release.
- Use staged releases, crash/ANR monitoring, a rollback plan, and migration/back-up safety.
- Keep Skye useful without an account, internet connection, or Dell whenever a feature can reasonably operate locally.

## 2. The intelligence loop

**Signals (opt-in) → validated local records → canonical context → prediction/relevance → policy and risk gate → deterministic action or clearly labelled proposal → launcher/notification → observed outcome → learning and evaluation.**

Each feature must have a defined input, source of truth, freshness/confidence, owner module, permission boundary, visible surface, side effect, audit trail, failure state, and automated/device-level acceptance test. Features are not “done” just because a screen or class exists. They are done when the end-to-end path is demonstrated and failure behaviour is safe.

Prioritise the high-value cross-feature connections: commitments with messages and reminders; location with travel and place learning; workouts with routines and body records; spending with transactions, budgets and goals; measured outcomes with future recommendations; corrections with memory and later decisions.

## 3. Longer-term vision — Skye integrated into Android

Explore an existing Android base rather than building an OS from scratch:
- Compare AOSP-derived builds, a compatible Generic System Image (GSI), and a device-specific ROM/device tree.
- Investigate the TECNO Spark 10 Pro (KI7) bootloader, Treble/partition compatibility, maintainable source and device support, verified recovery and a safe rollback path before attempting a flash.
- Design a layered integration: keep the launcher and user-facing product separate from optional privileged/system components. System-image inclusion alone does not grant unrestricted Android privileges.
- Prototype and validate each integration behind the app's existing permission, policy, and audit boundaries.


### AI performance — treat it as a system resource, not a process-priority trick

An AI-focused Android system should make inference faster and more predictable, but assigning more CPU time to Skye cannot create compute, RAM, memory bandwidth, an NPU, or a better hardware driver. Sustained high priority can starve the UI and ordinary apps, drain the battery, and trigger thermal throttling.

Build this in stages:

1. **Measure the current phone first.** Benchmark each existing model and task on the TECNO using the fastest runtime and hardware delegate that the device actually supports. Do not infer GPU/NPU support from a library or manifest declaration alone. Record warm/cold latency, time to first token, throughput, peak RAM, energy per request, temperature/throttling and UI frame pacing.
2. **Build a phone-side AI workload governor.** Route simple work to deterministic rules; choose models by task and device capability; share/cap model and context caches; coalesce duplicate requests; give interactive work a deadline; defer noncritical work when the phone is hot or low on battery; let reminders, user writes and core UI retain their reliability. The Dell remains optional for deeper background reasoning.
3. **Only then investigate OS-level integration.** Compare the app-level governor with supported system scheduling, hardware acceleration, vendor drivers and (where actually available) NPU services on a compatible Android base. An app bundled into a system image does not automatically gain every system privilege or hardware capability.
4. **Keep the OS decision evidence-led.** Compare the same task set before and after changes: p50/p95 latency, answer quality, RAM peak, energy per request and idle, repeated-run thermal stability, UI jank and ANRs. Require sustained benefits over long runs, not one fast benchmark. No ROM/driver work should risk the daily phone before the launcher passes its release and multi-device gates.

The goal is not “give Skye all the CPU.” It is **give the right work the right hardware at the right time, without making the rest of the phone worse**.

**This is research-only until the launcher passes its release gate and multi-device compatibility tests.** No ROM flash, device wipe, or OS build should interrupt the app's progress or risk Brian's daily phone. Whether KI7 is a viable target remains unproven; a device tree or community GSI report is not proof of a stable, fully working ROM.


## AI performance strategy — prepare for an AI-focused Android system

The system-level ambition is to make inference fast and predictable, not simply to assign Skye all CPU time. Priority can reduce contention but cannot create compute, RAM, memory bandwidth, an NPU, or a usable driver; sustained high priority can starve Android, reminders, UI rendering and ordinary apps, drain battery, and increase thermal throttling.

1. **Measure on the existing phone first:** benchmark cold/warm model latency, time to first token, throughput, peak RAM, energy per request, temperature/throttling, UI frame pacing and answer quality. Select only runtimes and GPU/NPU delegates actually supported on that exact device.
2. **Build an app-level AI workload governor:** route simple cases through deterministic rules, select models by task and device capabilities, cap and reuse model/context caches, deduplicate requests, prioritize deadline-bound interactive tasks, and defer nonessential work on low battery or high thermal load. Reminders, durable user writes and core UI must remain reliable.
3. **Investigate system services only after evidence:** compare app-level scheduling/acceleration with the compatible Android base and supported device drivers. System-image inclusion does not by itself provide privileged access or hardware capabilities.
4. **Require measured gains before OS work:** compare the same scenarios before/after using p50/p95 latency, output quality, peak RAM, energy/request and idle, repeated-run thermal stability, UI jank and ANRs. No custom-ROM changes before launcher release and multi-device gates pass.

The goal: give the right work the right hardware at the right time, without making the rest of the phone worse.

Scenario audit and final-week acceptance criteria: [docs/SKYE_FINAL_TOUCH_AUDIT_2026-10-29.md](docs/SKYE_FINAL_TOUCH_AUDIT_2026-10-29.md).

## 5. Decision rule

When choosing the next task, prefer work that improves trust, cross-feature consistency, latency, offline reliability, safety, or test coverage. Do not add more visible features while an existing feature can silently lose data, misread a commitment, fire the wrong reminder, or report a failed action as successful.
