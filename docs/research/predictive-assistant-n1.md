# Building a two-steps-ahead predictive personal assistant at N=1

Research brief received 2026-09-15. Filed verbatim below the preamble; the
preamble is what it means for *this* repository and is the part to read first.

## What this changes for Jarvis (preamble)

Cross-checked against the code on 2026-09-15. Almost all of the architecture
it recommends already exists from Phase 7; what it asks for is a producer and
three corrections.

**Already built and confirmed by it**

- Gates → prediction → policy, `DO_NOTHING` as a scored action, `suppressed_by`
  named — `app/learning/gates.py`, `app/learning/policy.py`.
- The rate limits it asks for (2–4/day, refractory period): `max_per_day=4`,
  90-min global cooldown, 6-h per-action cooldown, quiet hours, `stop_this`.
- River logistic regression + `StandardScaler` at low n, shadow-only, ≥50
  outcomes, Brier vs base rate — `app/learning/predictor.py`.
- Closed place vocabulary, idempotent ingest on `event_id`, revocation that
  purges derived rows — `app/context/policy.py`.
- Deterministic timetable candidates (`LEAVE_FOR_CLASS`, `START_PLANNED_BLOCK`)
  — `app/learning/candidates.py`.

**What it changed, and when**

1. **Randomised silent holdout** (§6, "causal contamination"). Propensity was
   hard-coded `1.0`; without an ε-holdout every adherence label is contaminated
   by the nudge before it, and that cannot be retrofitted. **Done: Phase 7E.1,
   2026-09-15** — `PolicyConfig.holdout_rate`, `withheld_action`, migration
   `0028_holdout`, `rules-v2`. A withheld nudge occupies the cooldown slot it
   would have taken so the silent arm mirrors the spoken one.
2. **Calibration gate too lenient** (§6). "Beats the base rate" was any
   improvement. **Done: 7E.1** — three named gates: ≥50 outcomes, Brier skill
   ≥0.10, reliability bins within ±0.10.
3. **Departure time is a discrete-time hazard, not a classification** (§2).
   Fits the existing `Predictor` with zero new dependencies: target
   `leave_within_15m`, per-slot features. Next-place is a transition-count
   table over `context_events`, not a library. **Not yet built** — Stage 1
   below, after collectors exist.
4. **Stay-point detection vs the 7D boundary** (§2, §8). The brief assumes
   server-side ST-DBSCAN over raw lat/lon; the 7D boundary has the phone label
   the place. Its own battery verdict (geofences + Activity Recognition, no
   continuous GPS) *is* on-device labelling, so these agree: raw coordinates are
   only needed to discover new stay-points. That is what ADR 0012 decides.
5. **D1 was undecided.** The brief assumes raw location and notification bodies
   are uploaded. Drafted as **ADR 0012 — Full Context Mode** (proposed); its
   third-party-messages rules (§10) are stronger than anything previously
   written down and are adopted there.

**Deliberately not adopted** (working agreement: no dependency without a stated
need, no abstraction for a milestone not reached): LDA / PrefixSpan /
eigenbehaviours / `ruptures` / `lifelines` / StudentLife pretraining until a
measured need exists; any deep sequence model; the study-adherence predictor
before Stage 3. Note the brief mentions a Tesla P4; ADR 0011 measured the Dell
as an i3-8100 CPU-only box — the local-model path exists via Ollama regardless.

**Staged order adopted into ROADMAP_V4 P3** (Stages 0–3 and the thresholds
that change the plan are in §Recommendations below and reproduced there).

---

## The brief (verbatim)

### TL;DR

- Start collecting sensor data now, but expect your four prediction targets to
  come online on very different timelines: next-place prediction and
  interruptibility are reachable within 2–5 weeks; study-adherence prediction
  is the hardest and realistically needs 6–10+ weeks plus deliberate label
  engineering; "materials before an event" is mostly a deterministic
  timetable-join problem you can ship on day one without ML. The honest
  constraint is that ~8–10 behavioural days (roughly a month-plus of wall-clock
  logging, per Qin et al. 2012) saturate individual routine characterization,
  but rare/novel events — the highest-value moments — remain unpredictable
  regardless of data volume.
- Build the deterministic timetable-prior layer first, treat the online
  predictor as a decision-support signal that stays in shadow mode until it
  beats a base-rate baseline on Brier score, and solve the causal contamination
  problem (your own nudges changing the outcomes you predict) with randomized
  intervention holdouts and propensity logging — this is not optional, it is
  the single biggest threat to your predictor's validity.
- The dominant failure mode of every historical proactive assistant (Google
  Now, Cortana, Aviate) was not bad prediction — it was notification fatigue
  and low precision. Your gates layer with DO_NOTHING as a first-class scored
  action is exactly the right architecture; keep the expected-value threshold
  high and rate-limit aggressively.

### Key Findings

#### On what's achievable at N=1

- The predictability ceiling is high but the "trivial baseline" is also very
  strong. Song, Qu, Blumm & Barabási (2010, Science 327:1018–1021): "By
  measuring the entropy of each individual's trajectory, we find a 93%
  potential predictability in user mobility across the whole user base"
  (dataset of 50,000 users in a high-income country, computed via entropy +
  Fano's inequality). But this reflects next-time-bin prediction, which is
  dominated by "you are still where you were." When you predict the next
  distinct place, the ceiling collapses: Cuttone, Lehmann & González (2018,
  EPJ Data Science 7:2) found next-place max predictability "is peaked at
  0.68, significantly lower than what we observe in the next-cell
  formulation," and Ikanovic & Mollgaard (2017, EPJ Data Science, 604
  individuals in the Copenhagen Networks Study) put the next-place
  stationarity figure near 71%. Your baseline ("predict most-frequent place for
  this time slot" / "predict same as now") will therefore be hard to beat —
  which is a good thing, because it means simple methods work.
- A first-order Markov chain approaches the ceiling. Lu, Wetter, Bharti, Tatem
  & Bengtsson (2013, Scientific Reports 3:2923), analyzing 500,000 individuals
  in Côte d'Ivoire where theoretical max predictability was 88%: "MC models can
  produce a prediction accuracy of 87% for stationary trajectories and 95% for
  non-stationary trajectories." You do not need deep learning for next-place at
  N=1; you need a well-built Markov model with a timetable prior.
- Concrete cold-start numbers: Qin, Verkasalo, Mohtaschemi, Hartonen & Alava
  (2012, PLoS ONE 7(12):e51353) found ~8 days sufficient to characterize daily
  movement behaviours and ~10 days to characterize spatial mobility, but ~5
  weeks of calendar time to actually accumulate valid days (their analysis
  pruned to 66 persons "for each of which at least 30 full days of data
  suitable for analysis were found"). Sadilek & Krumm (2012, "Far Out", AAAI)
  found ~10 "eigendays" reconstruct an individual's location log with >90%
  accuracy and achieved up to 93% (cell-based) / ~84% (person-level) accuracy
  predicting up to 80 weeks ahead.
- Eigenbehaviors: Eagle & Pentland (2009, Behav Ecol Sociobiol 63:1057–1066):
  using "six primary eigenbehaviors," "When these weights are calculated
  halfway through a day, they can be used to predict the day's remaining
  behaviors with 79% accuracy for our test subjects."

#### Four targets, ranked by feasibility

1. "Materials/reminders before an event" — SOLVED, deterministic, ship first.
   This is a join between your academic module (timetable, assignments,
   past-paper extraction) and a departure-time estimate. No ML needed for v1;
   rules degrade gracefully into learned refinements.
2. Next-place & departure time — ACHIEVABLE in weeks. Next-place: order-k
   Markov + timetable prior. Departure time: this is a survival/hazard problem,
   not classification (see Details).
3. Interruptibility — ACHIEVABLE but noisy. Phone-signal features (unlocks,
   app-switching, notification-response latency) predict receptivity/boredom
   well in the population literature, but these are population models; at N=1
   expect a personalized model to need weeks and to remain probabilistic.
4. Study-block adherence — HARDEST, research-grade. The intention-action gap is
   genuinely hard to predict; within-person appraisal changes (not stable
   traits) drive it, and you cannot easily observe appraisals from sensors.
   Automatic labeling of "did the block happen" is itself a hard sub-problem.

#### On the causal contamination problem (critical)

Your instinct is correct and this is the deepest issue in the whole system. If
Jarvis nudges the user to study and he studies, the adherence label is
contaminated by the intervention. This is the off-policy / logged-bandit-
feedback problem. The fix: log the propensity (probability the assistant chose
to intervene) with every decision, randomize a holdout where the assistant
deliberately stays silent, and use inverse-propensity-scoring (IPS) or
doubly-robust estimators for honest evaluation.

### Details

#### 1. Cold start and small data

The realistic picture: with days-to-weeks of data you can learn routine well
and novelty poorly. The papers converge on ~8–10 behavioural days / ~30+ valid
days for robust analysis (Qin 2012) to saturate individual routine, and ~10
components (Sadilek & Krumm 2012; Eagle & Pentland 2009) to capture the
dominant structure. Beyond that, additional data mainly helps long-horizon
prediction and drift adaptation, not short-term accuracy.

Bootstrapping strategies, ranked by value for your system:

- Timetable priors (highest value, available day one). Your academic module
  already knows when and where lectures are. This is a strong informative
  prior for both location ("at 2pm Tuesday he is CAMPUS→lecture hall") and
  departure ("he must leave HOME by X to reach a 9am CAT"). Build the
  rule-based version first; it degrades into a learned-residual model later.
- Rule-based heuristics that degrade into learned models. Start with
  deterministic rules (home overnight, campus during timetabled hours), log
  their errors, and let the River model learn the residual once it has
  observations. This is the "hybrid timetable-prior + learned-residual"
  approach and it is the correct one at N=1.
- Population priors / transfer learning. Do & Gatica-Perez (2014, Pervasive and
  Mobile Computing) found the best cold-start approach combines a generic
  (population-trained) model with a personalized model. You can pretrain on
  StudentLife (Dartmouth, 48 students) since it is university students — the
  closest public analog to your user.
- Hierarchical/partial-pooling Bayesian models are the principled way to blend
  population prior with individual data, but are engineering-heavy; defer
  unless the simple hybrid underperforms.
- Synthetic pretraining is low-value here — synthetic mobility rarely matches
  one real person's idiosyncrasies.

Honest limits: Rare events (a one-off trip, an unplanned all-nighter) are
unpredictable by definition. McInerney et al. (2013, "Breaking the Habit:
Measuring and Predicting Departures from Routine in Individual Human
Mobility," Pervasive and Mobile Computing 9(6)) showed that "predict routine"
baselines fail exactly at departures from routine, which are the high-value
moments. Do not promise the user that Jarvis will anticipate the unusual; it
will anticipate the usual and should say nothing when uncertain.

#### 2. Next-place and departure-time prediction

Stay-point extraction (do this first, before any modelling). Raw lat/lon must
be reduced to a sequence of discretised places. Use stay-point detection:
cluster GPS points where the user dwells > a threshold (commonly 5–30 min)
within a radius (commonly 20–200 m). ST-DBSCAN (Birant & Kut 2007) — which
clusters on latitude, longitude AND time — is the best-validated method; a
study on Hiroshima ground-truth data (ScienceDirect, Transportation Research
Procedia) found ST-DBSCAN highest-accuracy and robust up to 5-minute sampling
intervals, while plain distance/duration thresholds and vanilla DBSCAN "would
produce considerably biased results." Libraries: Trackintel, MovingPandas,
scikit-mobility. Parameter ranges to start with: stay radius 50–150 m, dwell
time 10–25 min, cluster radius ~50 m.

Next-place methods, ranked for N=1:

- Order-k Mobility Markov Chains (best starting point). Gambs, Killijian & Del
  Prado Cortez (2012, "Next Place Prediction using Mobility Markov Chains,"
  MPM'12) extended Markov chains to incorporate the n previous locations
  (n-MMC) and reported "an accuracy for the prediction of the next location in
  the range of 70% to 95% as soon as n = 2." Start with order-1, try order-2.
  This is the workhorse.
- Time-inhomogeneous Markov models (transition probabilities that depend on
  time-of-day / day-of-week) are the natural upgrade and align perfectly with
  a student's timetabled life.
- Periodicity detection (Fourier / autocorrelation over time-of-day and
  day-of-week) to find the periods that matter — Sadilek & Krumm's "eigendays"
  combine Fourier + PCA/SVD.
- LSTM/GRU/Transformers: NOT justifiable at N=1 with weeks of data. These need
  large datasets; with one user and weeks of data they will overfit and lose to
  the Markov+prior baseline. Defer indefinitely, or use only via transfer from
  StudentLife.
- Hybrid timetable-prior + learned-residual: the recommended architecture.

Departure time is a survival/hazard problem, not classification. This is the
single most important modelling insight for target (1). "When will he leave?"
should be modelled as time-to-event with right-censoring (he may still be
present at the observation window's end).

- Human dwell times are NOT memoryless. They are long-tailed — power-law for
  "time-bounded" scheduled places (work/class), log-normal for "time-unbounded"
  goal-driven stops (restaurant) (Pervasive and Mobile Computing 2021, "Contact
  duration: Intricacies of human mobility"; also arXiv 1807.11386 on the
  non-Poissonian nature of dwell times). This means a constant-hazard
  exponential model is wrong; use Weibull/log-normal AFT or
  non-parametric/discrete-time hazards.
- Most practical for a binned phone system: discrete-time survival. Recast as
  a person-period dataset and let any binary classifier predict the
  per-interval hazard λ(t)=P(T=t | T≥t) (Cui et al. 2022, BMC Medical Research
  Methodology, "Survival prediction models: an introduction to discrete-time
  modeling"; Gensheimer & Narasimhan 2019, "A scalable discrete-time survival
  model for neural networks"). This bridges your "classification vs survival"
  question: discrete-time survival IS per-interval classification with proper
  censoring — and it fits your existing River logistic-regression pipeline
  naturally (predict "will he leave in the next 15 min?" per slot).
- Domain precedent: Vahedian, Zhou, Tong, Street & Li (2019, AAAI), "Predicting
  Urban Dispersal Events" (DILSA), used deep survival analysis on mobility to
  predict dispersal events with F1=0.7 and 18-minute average time error over a
  5-hour horizon. Hidden Semi-Markov Models with explicit sojourn-time
  distributions plus survival analysis give state-dependent exit hazards, and
  are the natural bridge between "dwell-time distribution" and "hazard of
  departure."
- For recurring-visit timing (vs single dwell): Hawkes / self-exciting point
  processes (Yang, Zhu et al. 2017, "Human Mobility Synchronization and Trip
  Purpose Detection with Mixture of Hawkes Processes," KDD'17; Du et al. 2016,
  "Recurrent Marked Temporal Point Processes," KDD).
- Libraries: lifelines (CoxPHFitter, WeibullAFTFitter, KaplanMeierFitter),
  scikit-survival, PyCox (for deep discrete-time later).

#### 3. Study-session adherence / intention-action gap

This is the hardest of the four and you should set expectations low.

What the research says drives follow-through: experience-sampling studies
(Frontiers in Psychology 2021, "Predicting Delay in Goal-Directed Action,"
N=75 students, 582 planned tasks / 501 completed measurements) found via
two-level logistic regression that within-person changes in task appraisals
(devaluation, aversiveness, effort, expected success) increased actual delay,
while "Students' general procrastination tendency did not predict individual
differences in their task-specific delay behavior." This is bad news for
sensor-only prediction: the strongest predictors are momentary mental states
you cannot directly sense. Temporal Motivation Theory (Steel) explains the
intention-action gap via hyperbolic temporal discounting — deadline proximity
matters a lot, and critical self-regulatory skills (attention control, energy
regulation, automaticity) accounted for 74% of the variance in one
longitudinal study.

Sensor-observable features worth using: time of day, prior adherence streak,
location (is he at LIBRARY/HOME), preceding phone usage (doom-scrolling before
a block is a bad sign), sleep proxies (last phone activity / first morning
activity, or Health Connect sleep), task difficulty (from your topic ratings),
deadline proximity (from your assignments module).

Automatic ground-truth labeling (the sub-problem you must solve). You cannot
ask the user every time. Label "block done" from a fusion of: (a) location = a
study place during the block window, (b) app usage = study/productivity apps
foreground, non-entertainment apps background, (c) screen state consistent
with focused work. This is noisy; budget for a periodic lightweight
confirmation ("Did your 2pm study block happen?") to calibrate the automatic
labeler — but keep it rare.

Honest verdict: adherence prediction is research-grade and risky. Expect a
personalized model to need 6–10+ weeks and many logged planned-block outcomes
before it beats "he does blocks he's done before at this time/place." The River
predictor's 50-observation gate is well-judged; adherence will be the last
target to clear it.

#### 4. Interruptibility and breakpoint detection

This literature is mature and directly usable.

- Breakpoint detection (desktop-origin, transferable): Iqbal & Bailey
  ("Understanding and Developing Models for Detecting and Differentiating
  Breakpoints During Interactive Tasks") showed statistical models detect and
  differentiate coarse/medium/fine task breakpoints at 69–87% accuracy (10-fold
  CV); their OASIS system (CHI'08) schedules notifications at breakpoints to
  reduce interruption cost (resumption lag, frustration, errors), with
  per-application breakpoint-detection accuracies reported up to ~97%. Coarser
  breakpoints = lower interruption cost. On mobile, app-switch and screen
  events are your breakpoint signals.
- Receptivity & boredom (mobile, directly applicable): Pielot, Dingler, San
  Pedro & Oliver (2015, "When Attention is not Scarce — Detecting Boredom from
  Mobile Phone Usage," UbiComp'15, best-paper award): from "over 40,000,000
  usage logs and 4398 boredom self-reports of 54 mobile phone users," a
  "user-independent machine-learning model of boredom … can infer boredom with
  an accuracy (AUCROC) of up to 82.9%." Pielot et al. (2017, "Beyond
  Interruptibility," IMWUT) built engagement-prediction models that improved
  over a baseline classifier by more than 66%. Signals that matter: recent
  battery drain, number of unlocks, apps launched, time since last unlock,
  notifications in the last 5 minutes. A later study (2024, "Is identifying
  boredom the answer…") reported Random Forest at 88% accuracy predicting
  receptivity, with shorter response delays on weekends and after noon.
- Features from phone signals: screen unlock events, app-switching rate,
  notification-response latency, physical-activity transitions (via Activity
  Recognition Transition API — walking→still is a strong "just arrived /
  settled" signal).
- Interruption-cost tradeoff: a notification at a bad moment costs resumption
  lag and irritation; at a breakpoint it is nearly free. This maps directly
  onto your gates layer's expected-value framing.

#### 5. Routine and habit mining

Unsupervised discovery of recurring patterns, to turn into user-confirmable
rules.

- Eigenbehaviors / eigendays (Eagle & Pentland 2009; Sadilek & Krumm 2012):
  PCA/SVD over daily activity vectors → a handful of components capturing
  routine. Good for "typical day" detection and anomaly flagging.
- Topic models over activity sequences: Farrahi & Gatica-Perez (2011) built an
  LDA topic model over (activity-label, timestamp) sequences on Reality Mining
  data — discovers latent daily "routines" as topics.
- Sequential pattern mining: PrefixSpan, SPADE, GSP over event logs to find
  frequent ordered patterns ("lecture → library → study"). Episode mining for
  time-windowed co-occurrences.
- Changepoint detection (e.g., the `ruptures` library, Bayesian online
  changepoint detection) to detect when a routine shifts (term boundary,
  schedule change) — pairs naturally with ADWIN in your River pipeline.
- Turning a pattern into a confirmable rule: the LLM's proper role here is to
  translate a mined statistical pattern ("P(place=LIBRARY | day=Tue,
  prev=lecture@2pm) = 0.82, n=6") into human-readable text ("You usually study
  in the library on Tuesdays after your 2pm lecture — want me to prep your
  materials?") and let the user confirm/deny. Deterministic Python owns the
  pattern; the LLM only phrases it.

#### 6. Online learning, drift and calibration with River

- Model choice at low n: At small sample sizes, logistic regression (with
  StandardScaler in a River Pipeline) beats Hoeffding trees. Trees need many
  observations to make good splits (the Hoeffding bound requires volume);
  linear models are more sample-efficient and give better-calibrated
  probabilities early. Switch to trees/ensembles (Adaptive Random Forest,
  SRPClassifier with ADWIN drift detectors) only once you have thousands of
  observations. This validates your existing logistic-regression choice.
- Drift detection: Use ADWIN (Bifet & Gàvalda 2007, "Learning from
  time-changing data with adaptive windowing") with δ≈0.002–0.01 (lower δ =
  fewer false alarms; the River default and common papers use δ=0.01 for a 1%
  false-alarm bound). ADWIN keeps an adaptive window and flags when recent vs
  older statistics diverge; on drift, discard stale data. For a student, expect
  real drift at term boundaries and schedule changes.
- Calibration — measure it honestly: Use Brier score (mean squared error of
  probability vs outcome; range [0,1], 0 is perfect, and always compare against
  the base-rate/no-skill Brier), log loss, and reliability diagrams
  (predicted-probability bins vs observed frequency). Caution: the Brier score
  conflates calibration and discrimination (Murphy decomposition; scikit-learn
  docs note "a lower Brier loss … does not necessarily mean a better calibrated
  model"), so decompose it or read the reliability diagram alongside. With tiny
  samples, reliability diagrams are noisy (few points per bin) — use few bins
  and wide confidence intervals.
- "Calibrated enough to act on": Define a numeric gate. A reasonable rule: the
  predictor may emit a calibrated opinion only when (a) it has ≥50 outcomes for
  that target (you already do this), (b) its Brier score beats the base-rate
  baseline's Brier by a margin (e.g., ≥10% relative improvement), and (c)
  reliability-diagram deviation is small in the probability band where you act
  (e.g., predictions near your action threshold are within ±0.1 of observed
  frequency). Below that, DO_NOTHING or ask.
- Shadow mode done right: log every (features, prediction, propensity, action,
  outcome) tuple. Never let the model act while shadow; only compare its
  predictions to reality.
- Feedback-loop / causal contamination (the big one): If the assistant
  intervenes and the outcome changes, the label is contaminated. This is
  off-policy learning from logged bandit feedback.
  - Propensity logging: record P(assistant intervened | context) for every
    decision.
  - Randomized holdout: with some probability ε (e.g., 10–20%), the assistant
    deliberately does NOT intervene even when it wants to — this gives you
    unconfounded counterfactual data and is the only clean way to learn the
    "what happens if I stay silent" arm.
  - Off-policy evaluation: use IPS or doubly-robust estimators (Dudík;
    Swaminathan & Joachims, "Counterfactual Risk Minimization," ICML'15; Li et
    al. 2011 on unbiased offline evaluation) to evaluate new intervention
    policies from logged data without deploying them.
  - ε-greedy exploration gives full support and the least-biased counterfactual
    estimates (Bietti et al., "A Contextual Bandit Bake-off").

#### 7. Proactive intervention policy

Historical failure post-mortems — the lesson is consistent:

- Google Now (the archetype) delivered genuine magic when it worked ("your
  flight is delayed") but was folded into Google Assistant / the discontinued
  Feed; the proactive-card model struggled with precision and relevance. Even
  contemporaneous reviews (PCWorld's assistant bake-off) noted the proactive
  value was real ("The first time Google Now pinged me … it blew my mind") but
  hard to sustain.
- Microsoft Cortana: shut down on Android/iOS (March 31, 2021) and Windows
  (late 2023). It never reached parity with built-in assistants; per multiple
  analyses it launched on the failed Windows Phone platform, lacked
  default-assistant distribution, and lost trust over voice-data handling, and
  was ultimately repositioned to enterprise/Microsoft 365. The lesson was
  distribution and trust, not prediction quality.
- Aviate / Samsung proactive / Apple Siri Suggestions: Apple's on-device
  app-prediction and Siri Suggestions are the quiet success — they are
  low-stakes (reorder an app row, suggest a shortcut), never demand attention,
  and fail invisibly. That is the model to emulate: proactivity that costs
  nothing when wrong.
- The unifying lesson: users forgave low recall (missing a suggestion) but
  punished low precision (annoying/irrelevant interruptions) with notification
  blindness and uninstalls. Pielot's work shows notification volume correlates
  with negative emotions, and that "notification blindness" toward proactive
  recommendations is a real risk.

Deciding whether to speak at all — expected-value framing: Intervene only when
E[value of speaking] > E[cost of speaking]. The cost of a false positive (an
unwanted interruption) is high and compounds (habituation). Your gates layer
with DO_NOTHING as a first-class scored action is the correct architecture.
Concrete policy:

- High threshold: require the predicted benefit to clearly exceed the
  interruption cost; when uncertain, stay silent.
- Rate limiting: cap proactive notifications per day (start very low, e.g.,
  2–4) and enforce a refractory period.
- Deliver at breakpoints: gate notifications on interruptibility signals (§4)
  so even correct suggestions land at low-cost moments.
- Asymmetric errors: tune for precision over recall. A missed nudge is cheap;
  an annoying one erodes trust permanently.

#### 8. Android implementation reality (Android 14/15/16, 2025–2026)

- Location: Use `FusedLocationProviderClient`. `ACCESS_BACKGROUND_LOCATION`
  must be requested separately and, on modern Android, is granted via a
  settings screen ("Allow all the time"), not a one-tap dialog — Android 14
  requires explicit user permission for background precise location "even when
  using foreground services." Since you sideload this personal app, Play policy
  review is moot, but the OS permission flow still applies. You cannot start a
  location foreground service from the background unless you hold
  `ACCESS_BACKGROUND_LOCATION`; on Android 14+ the exception is thrown at
  service-creation time.
- Geofencing vs periodic requests: For "when will he leave HOME/CAMPUS," the
  Geofencing API (enter/exit/dwell transitions) is far more battery-efficient
  than polling — register geofences around discovered stay-points. Use
  batched/periodic location only when you need trajectory detail. Combine:
  geofences for transitions + coarse periodic sampling.
- Activity Recognition Transition API: subscribe to enter/exit transitions
  (STILL, WALKING, IN_VEHICLE) — cheap and a strong signal for
  arrivals/departures and interruptibility.
- UsageStatsManager (`PACKAGE_USAGE_STATS`, a special settings-granted
  permission): gives foreground app events, session durations, and via
  `UsageEvents`/`queryEvents` screen interactive/non-interactive and device
  unlock events. Known quirks: aggregation is coarse for older intervals; there
  are open Google issue-tracker bugs where the current foreground app is not
  reported promptly after certain events; per-event granularity is best via
  `queryEvents` rather than `queryUsageStats`.
- NotificationListenerService: captures notification title/text/bodies (your
  Full Context Mode), granted via a special settings toggle. It runs as a bound
  service the system restarts, so it survives background limits better than
  most, but can be killed under memory pressure and must be rebound.
  Notification bodies contain OTHER PEOPLE's messages — a serious privacy
  surface (see §10).
- Foreground service types (Android 14+ mandatory): declare
  `android:foregroundServiceType` and the matching permission (e.g.,
  `FOREGROUND_SERVICE_LOCATION`, `FOREGROUND_SERVICE_DATA_SYNC`). Calling
  `startForeground()` without the declared type throws
  `ForegroundServiceTypeNotAllowedException`/`SecurityException` and the
  service won't start. On Android 15+, `dataSync` foreground services have a
  strict 6-hour daily cap — do not rely on a long-lived dataSync FGS for
  uploads; use WorkManager.
- Exact alarms: `SCHEDULE_EXACT_ALARM` is no longer granted by default for apps
  targeting Android 13+ (revocable by user); `USE_EXACT_ALARM` is allowed only
  for alarm/calendar-class apps. For "remind him before an event" use exact
  alarms sparingly with an inexact fallback.
- Doze / App Standby buckets: background work is deferred by bucket
  (active/working_set/frequent/rare/restricted). Continuous logging must live
  in a foreground service (persistent notification) for real-time streams;
  batch uploads via WorkManager.
- WorkManager batching & battery: the sustainable pattern is collect locally
  (Room, append-only outbox), batch, and upload on a periodic constraint
  (charging + unmetered, or every 1–4 hours). Published battery measurements
  vary widely: a University of Washington lab test cited continuous 1 Hz GPS at
  18–24%/hour on mid-range Android (screen off); a Hubstaff field study saw a
  GPS app deplete 13% (good signal) to 38% (weak signal); a mental-health
  sensing app (Socialise, arXiv 1805.09158) measured GPS+Bluetooth scans every
  5 min costing ~12% of battery life (21.3h → 18.8h), with 81% of devices still
  exceeding 16h/day at that rate. On a Tecno Spark 10 Pro (mid-range), the
  sustainable regime is: geofence transitions + Activity Recognition
  (near-free) + coarse periodic location (every few minutes, or
  event-triggered) + UsageStats/notification capture (cheap) + batched hourly
  uploads. Avoid continuous high-rate GPS; it will not survive a day.
- Health Connect: use it as the abstraction for health/fitness data (steps,
  sleep, heart rate) instead of vendor SDKs — a good sleep-proxy source for
  adherence features.

#### 9. Data model and storage

- Unified event timeline: model heterogeneous streams (location, app usage,
  notifications, calendar, tasks) as a single append-only event table with a
  common envelope: `(event_id UUID, ts timestamptz, source enum, event_type,
  payload JSONB, derived features...)` plus typed side-tables or JSONB for
  source-specific fields. This mirrors karlicoss/HPI's "unify all personal data
  behind one interface" philosophy (a mature, actively used prior-art project —
  Python, the `my` package). Your existing idempotent context-bus event ingest
  is exactly this pattern.
- Time-series vs relational in Postgres: you already have Postgres + pgvector.
  For a single user, data volume is modest (even 1 Hz GPS is ~86k rows/day;
  realistically you'll log far less). Plain Postgres with monthly partitioned
  tables (`PARTITION BY RANGE` on ts) plus a BRIN index on ts is sufficient and
  simplest. TimescaleDB (hypertables, continuous aggregates, columnar
  compression reported at ~90%+, e.g. 89 GB → 8.7 GB for 1B rows in vendor
  benchmarks) is a clean upgrade if volume grows or you want cheap rollups, and
  it's still Postgres/SQL — but at N=1 it is likely premature optimization.
  Note TimescaleDB and Citus are incompatible; you need neither yet.
- Retention & downsampling: keep raw high-resolution data for a rolling window
  (e.g., 30–90 days), then downsample older data to stay-points + hourly
  aggregates and drop raw lat/lon. This also limits privacy exposure. Your
  consent-revocation-deletes-derived-data design should extend to these
  rollups.
- "What was I doing last Tuesday afternoon?" as a cheap query: materialize a
  `stay_events` table (place, enter_ts, exit_ts, dwell) and a rollup /
  continuous aggregate of app usage per hour. Then the query is a simple
  time-range scan on partitioned/indexed tables. pgvector lets you optionally
  embed daily summaries for semantic recall.

#### 10. Privacy and security

Given the decision to upload raw lat/lon, raw notification text, and
UsageStats to a self-hosted server:

- Threat model (single-user, self-hosted, Tailscale): Tailscale (WireGuard)
  already removes public exposure — good. Primary threats become: (a)
  physical/host compromise of the OptiPlex, (b) the LLM exfiltrating raw
  content to Gemini (cloud), (c) third parties' data in notification bodies.
- Encryption at rest: enable full-disk encryption (LUKS) on the OptiPlex;
  consider Postgres column-level encryption (pgcrypto) or application-layer
  encryption for the most sensitive tiers (raw notification bodies). Keep DB
  backups encrypted.
- Notification bodies contain OTHER PEOPLE's messages. This is the sharpest
  ethical/legal issue. Mitigations: aggressive retention limits on raw bodies
  (derive features then delete raw within days), redaction of names/numbers
  before storage, and never routing raw bodies to the cloud LLM.
- Keeping the LLM (Gemini) from exfiltrating raw personal content — the crux
  of your architecture:
  - Tiered handling: classify data into sensitivity tiers. Raw location and raw
    notification text are the top tier and should be handled by deterministic
    Python and/or a local model only, never placed in a cloud prompt.
  - Redaction layer: before any content reaches Gemini, pass it through a
    redaction/PII-scrubbing step (regex + NER) that replaces raw content with
    typed placeholders.
  - Tool-scoped retrieval, not context-dumping: do not dump the timeline into
    the prompt. Give the LLM tools (`get_next_class()`,
    `get_current_place_label()`) that return minimal derived answers (place
    LABELS, minute-counts), preserving your original derived-features
    discipline for the cloud path while Full Context Mode stays server-local.
  - Local model for sensitive tiers: the Tesla P4 (8GB) can run a small
    quantized local LLM for tasks that must see raw content (e.g., summarizing
    a notification), keeping raw data off the cloud entirely. Reserve Gemini
    for reasoning over already-redacted/derived context.

#### 11. Open-source prior art and datasets

Reusable tooling:

- karlicoss/HPI ("Human Programming Interface") — Python `my` package unifying
  personal data; actively maintained (1.6k+ stars); the reference architecture
  for a personal data timeline. Reusable now as design inspiration and possibly
  directly for some ingest.
- promnesia (same author) — browser-history/personal-data unification;
  relevant if you add web/browsing streams.
- AWARE Framework — mature open-source mobile-sensing platform (Android/iOS),
  GPS/audio/usage + plugins. Caveat: Android/iOS codebases maintained
  separately with API divergence, and it historically depends on the AWARE web
  server (custom server setup is awkward). Good reference for collector design;
  reusability moderate.
- Beiwe (research-grade, Android+iOS, security-focused), Sensus
  (cross-platform crowdsensing), RADAR-base (security-focused, external
  sensors, but external-sensor integration is closed-source), mCerebrum
  (high-throughput, Android-only). All are study-oriented platforms; heavier
  than you need but excellent references for battery-sustainable collection.
  Funf and EmotionSense are effectively unmaintained.
- scikit-mobility, Trackintel, MovingPandas — actively maintained Python
  libraries for stay-point detection, trajectory processing, and mobility
  metrics. Directly reusable.

Datasets to pretrain / calibrate before your own data exists:

- StudentLife (Dartmouth, 2014; 48 students, 10-week term) — THE most relevant:
  university students, Android passive sensing (GPS, activity, conversation,
  sleep, phone usage), plus class schedules, deadlines, and EMA stress/mood.
  Publicly available (studentlife.cs.dartmouth.edu). Use it to pretrain the
  generic half of a generic+personalized hybrid and to prototype adherence
  features. The successor College Experience Study (CES, 217 students,
  2017–2022, de-identified release Oct 2024) is larger and covers full
  four-year trajectories.
- Reality Mining (MIT, 2004–2005; ~94–100 subjects) — proximity,
  cell-location, comms. Older/coarse (cell-tower) but canonical for routine
  mining and eigenbehaviors.
- GeoLife (Microsoft) — GPS trajectories; good for stay-point/next-place
  algorithm development.
- Nokia MDC (Lausanne Mobile Data Challenge; ~80–200 users) — rich smartphone
  data; requires a data-use agreement.
- ExtraSensory (UCSD; 60 users, iPhone/Android + Pebble watch, 20-sec recording
  per minute) — sensor data with self-reported context labels; good for
  activity/context recognition. Publicly available.
- PhoneLab (Buffalo) — instrumented Android testbed; largely archival.

Licence/maintenance caveats: StudentLife, GeoLife, ExtraSensory, Reality Mining
are downloadable for research; check each dataset's terms before use. Nokia
MDC requires an application. None can be redistributed inside your app; use
them offline for pretraining only.

### Recommendations

**Stage 0 — Collect first, model never (Weeks 0–2).**

- Build the Android collectors: geofences around HOME/CAMPUS/LIBRARY (seeded
  from timetable + first days of coarse GPS), Activity Recognition transitions,
  UsageStats event capture, NotificationListenerService, coarse periodic
  location. Batch to the append-only outbox, upload hourly via WorkManager on
  charging+unmetered.
- Ship the deterministic "materials before an event" feature immediately —
  it's a timetable join, no ML.
- Stand up stay-point detection (ST-DBSCAN via Trackintel/scikit-mobility)
  server-side to convert raw GPS → place sequence.
- Verify battery: target < ~10–15%/day attributable to Jarvis on the Tecno
  Spark 10 Pro. If over, cut location sampling rate and lean harder on
  geofences + Activity Recognition.
- Benchmark that changes the plan: if after 2 weeks you have < ~10 clean
  behavioural days (Qin threshold), extend collection before trusting any
  learned model.

**Stage 1 — Next-place & departure (Weeks 2–5).**

- Build order-1 then order-2 time-inhomogeneous Mobility Markov Chains over the
  place sequence, with the timetable as prior. Evaluate against the
  "most-frequent-place-for-this-slot" baseline; you must beat it on next-place
  accuracy before acting.
- Build departure-time as a discrete-time survival model ("will he leave in
  next 15 min?") feeding your River logistic pipeline; evaluate with Brier vs
  base-rate.
- Pretrain interruptibility features on StudentLife; start the personalized
  River model in shadow.

**Stage 2 — Interruptibility & routine mining (Weeks 4–8).**

- Deploy the interruptibility model (unlocks, app-switch rate, notification
  latency, activity transitions) in shadow; promote to gating notifications
  once Brier beats base rate.
- Run eigenbehavior/LDA routine mining weekly; surface top patterns to the user
  as confirmable rules via the LLM (phrasing only).

**Stage 3 — Adherence, with causal hygiene (Weeks 6–12+).**

- Only now tackle study-block adherence. First build the automatic labeler
  (location+app+screen fusion), validate it against occasional user
  confirmations.
- From the first adherence intervention, log propensities and run a 10–20%
  randomized silent holdout. Without this you will never know if Jarvis helps.
- Promote the adherence predictor out of shadow only when it clears all three
  calibration gates (≥50 outcomes, Brier beats base rate by ≥10% relative,
  reliability within ±0.1 near the action threshold).

**Thresholds that change the plan:**

- If next-place can't beat the trivial baseline after 5 weeks → your user's
  mobility is either too regular (baseline is unbeatable, so just use the
  baseline) or too irregular (accept lower ambition); either way, stop
  investing in fancier models.
- If adherence never clears the calibration gate after 12 weeks → keep it as a
  passive dashboard, not an active nudger. This is an acceptable outcome, not a
  failure.
- If notification precision complaints appear → cut the rate limit further and
  raise the expected-value threshold immediately.

### Caveats

- The "93% predictability" figure is widely misread. It is a next-time-bin
  ceiling inflated by stationarity; true next-place predictability peaks around
  0.68–0.71 (Cuttone et al. 2018; Ikanovic & Mollgaard 2017). Don't calibrate
  expectations to 93%.
- Sensor-only adherence prediction has a hard ceiling because the strongest
  predictors (momentary task appraisals) are unobservable from phone signals,
  and trait procrastination does not predict task-specific delay (Frontiers
  2021). Expect modest performance.
- The causal contamination problem is real and under-appreciated. If you skip
  propensity logging and randomized holdouts, your adherence predictor will
  learn from labels its own nudges created and will be silently, unfixably
  biased.
- Battery figures in the literature vary wildly (13–38% over a period;
  18–24%/hr at 1 Hz) because they depend on sampling rate, signal strength, and
  device. Treat published numbers as order-of-magnitude; measure on the actual
  Tecno Spark 10 Pro.
- Deep learning (LSTM/Transformer) is not appropriate at N=1 with weeks of data
  — it will lose to Markov+prior. Revisit only after months of data or via
  transfer from StudentLife/CES.
- UsageStatsManager and NotificationListenerService have documented reliability
  quirks across OEM Android skins (Tecno/HiOS included); expect gaps and build
  the pipeline to tolerate missing data.
- Third-party privacy: capturing raw notification bodies means storing other
  people's messages. Even self-hosted, minimize, redact, and expire this data
  aggressively; never send it to Gemini.
- A note on what is genuinely NOT achievable at N=1 with weeks of data:
  reliable prediction of novel/rare events; adherence prediction that beats
  simple recency baselines in the first month; any deep sequence model; and
  anything requiring the user's momentary internal state. Everything else on
  your list is achievable in the staged order above.
