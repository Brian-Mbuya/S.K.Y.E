# Skye and quantum simulation: what was done, and what it showed

*Record of the experiments, 19–20 October 2026 (rounds 2 and 3 are at the end). All other milestones were put on hold for this at Brian's word.*

## First, what "quantum simulation" means here

- **There is no quantum computer involved.** Every experiment ran on the Dell's ordinary processor (CPU), in a separate
  script (`research/quantum_spike/`). Nothing here touches the Skye app on the phone, the server, or the P4 graphics
  card, and no driver was changed.
- **What is simulated is the maths of qubits.** A real quantum chip holds a list of "amplitudes", one per possible
  answer: complex numbers that can add up or cancel out ("interference"). A simulation keeps that list in ordinary
  memory and applies each step of the circuit as a matrix multiplication. That is exactly what a quantum chip would
  compute, done the slow way.
- **The size limit is hard.** The list doubles with every qubit: 8 qubits are 256 numbers, 30 qubits are about a
  billion (16 GB). So only small problems can be simulated, and a simulation is never faster than the classical
  method it imitates.
- **It cannot train AI models.** (As said on 19 October.) More qubits only make the simulation slower, and even real
  quantum computers today cannot train a language model.

So the honest question these experiments ask is not "can quantum make Skye smarter today" but: **does the
quantum way of doing the maths help with any of Skye's actual jobs (planning a day, predicting what he does), when
compared fairly with the ordinary way?**

## Experiment 1: planning a day (19–20 Oct, `spike.py`)

**Question:** can a quantum-style search (a "QUBO" solved by simulated annealing, the shape quantum annealers use)
plan a free day better than Skye's planner?

40 synthetic days, each with 5–7 offers (revision, gym, errand, walk…) and 1–2 classes:

| Method | Best day found | Average shortfall | Time per day |
|---|---|---|---|
| Skye's planner today (greedy: best offer first) | 19 of 40 | 9.6% | under 0.01 ms |
| Exact search (tries every combination, cleverly) | 40 of 40 | 0% | 0.15 ms |
| Quantum-style search (QUBO + annealing) | 40 of 40 | 0% | 817 ms |

**Verdict:** the quantum-style search finds the best day, but about 5,000 times slower than an exact search, which at
this size is instant. No place for it in Skye. The useful by-product: Skye's own planner leaves value on the table on
more than half of days, and a small exact search would fix that (a classical change, for later).

## Experiment 2: where he goes next, from his real data (`experiments.py`)

**Question:** Skye's predictor gives one best guess for his next place. The "superposition" idea, written in ordinary
probability, is to keep a spread over every place and update it as evidence comes in. Does that predict him better?

His place log on the Dell (9,194 readings, 20 Sep – 20 Oct) collapses to **121 stays across 6 places** (home, campus,
lecture hall, library, gym, town). Each model was taught the first half, then scored on the next **60 moves**,
predicting each one before learning its answer.

| Model | Top guess right | Log loss (lower is better) | Brier (lower is better) | Calibration gap |
|---|---|---|---|---|
| Skye-style single guess (from the place alone) | 51.7% | 1.439 | 0.668 | 0.077 |
| Full probability spread (place + time of day + weekday) | 56.7% | **1.205** | **0.606** | 0.145 |

**Verdict:** the probability spread is better at saying how likely each place is (log loss and Brier both clearly
lower), and its top guess is right 3 more times in 60. That is a real but modest gain, from ordinary statistics, not
quantum. Its percentages are a little too confident (calibration gap 0.15), so it would need its confidence reined in
before Skye shows its numbers. With only 60 moves, a 3-move difference in top guesses is within chance.

## Experiment 3: a simulated quantum circuit predicting the same moves

**Question:** quantum amplitudes can interfere, and ordinary probabilities cannot. If two pieces of evidence (where he
is, and the time of day) are combined as amplitudes in a quantum circuit, so they can reinforce or cancel, does that
predict him better than combining them as ordinary probabilities?

The circuit: 3 qubits hold the 6 places, plus 1 control qubit (4 qubits, simulated). The two pieces of evidence are
prepared as quantum states, mixed through the control qubit with a tunable phase, and measured. The phase was tuned on
the first half of his moves. The fair comparison is the same two pieces of evidence averaged as plain probabilities.

| Model | Top guess right | Log loss | Brier | Calibration gap |
|---|---|---|---|---|
| Simulated circuit with interference | 58.3% | 1.301 | 0.643 | 0.213 |
| Same evidence as ordinary probabilities | 61.7% | 1.332 | 0.654 | 0.258 |

**Verdict:** no meaningful difference. The tuning picked a phase of 0, which means the circuit chose plain
reinforcement and no cancelling at all. What it does is equivalent to a re-weighted ordinary average. The small
differences either way (2 moves in 60 on top guesses, 0.03 in log loss) are within chance. Both are worse than the
plain probability spread in Experiment 2. **Interference does not help predict him.**

## Experiment 4: QAOA, the algorithm a real quantum computer would use to plan a day

**Question:** if Skye had real quantum hardware, what would it buy? QAOA is the standard quantum algorithm for
planning-type problems. It was simulated on a tiny day: 4 offers × 2 start times = 8 qubits (256 amplitudes).

| | Chance one run gives the best day | Runs needed to be 95% sure |
|---|---|---|
| Random guessing | 0.4% | about 770 |
| QAOA, depth 1 | 0.5% | 656 |
| QAOA, depth 2 | 1.4% | 219 |
| Exact search on the Dell | 100% | 1 (takes 4 microseconds) |

**Verdict:** QAOA does better than random, and deeper circuits do better still, as the theory says. But to plan this
day it would need hundreds of runs, where an ordinary computer checks all 256 possible days in microseconds. Today's
real quantum chips are also noisy, which makes it worse. For problems of Skye's size, quantum hardware would buy
nothing.

## What this means for Skye

1. **Quantum methods do not help any of Skye's jobs at this size.** Planning: slower, no better. Predicting him: no
   gain from interference. That is measured, not assumed.
2. **The quantum *idea* that does help is just good probability:** keep a spread over what he might do and update it
   with evidence (Experiment 2). That is classical and can run on the phone.
3. **Two concrete classical changes came out of this,** both waiting with the other milestones on hold:
   - an exact search for the day's offers, instead of the greedy planner (Experiment 1);
   - a probability-spread next-place predictor, with its confidence calibrated before its numbers are shown
     (Experiment 2).
4. **Worth revisiting** only if Skye ever faces a problem with thousands of interacting choices, or if quantum hardware
   gets far larger and less noisy. Neither applies today.

## How to reproduce

- `python research/quantum_spike/spike.py`: experiment 1 (synthetic days, fixed seeds).
- `python research/quantum_spike/experiments.py <places.txt>`: experiments 2–4. `places.txt` is his place log exported
  from the Dell's own database. It is kept outside the repository, and nothing left the Dell. Results:
  `experiments_results.json` (numbers only: no locations, no times beyond the first and last day).

---

# Round 2 (20 October): the same question, four new ways

*Brian: "run the experiments again in different ways coz there has to be a way to make use of quantum theory here".
Each quantum idea was given its best known chance. Each was compared with the strongest ordinary method that has the
same freedom, not a weak one. Everything still ran on the Dell's CPU (`research/quantum_spike/round2.py`), apart from
Skye and the P4.*

## In one paragraph

**One real use turned up.** A model taken from quantum physics, a "Born machine", learned his days hour by hour better
than the ordinary model. On days it had never seen, it beat the ordinary model on 26 of 29. It runs on an ordinary
processor and is small enough for the phone. The honest catch is that most of the gain comes from the model's
*shape* (a tensor network, invented by physicists for chains of particles), which a plain classical version shares.
The part that is truly quantum, amplitudes that cancel, adds a little more. That extra is not yet proven beyond
chance; another month of his data would settle it. Real quantum hardware still buys Skye nothing (experiments 5 and
8).

## Experiment 5: planning a whole week, and a whole month (A)

**Question:** quantum annealers are built for big planning problems with many interacting choices, and round 1's
single day was too small to give them a chance. Does a bigger problem change the picture?

The plan now has rules across days: the gym two days running costs (rest), and revision every single day is worth
less than spread out. Sizes ran from 1 day (83 choices) to 28 days (1,776 choices).

- **The quantum method:** simulated quantum annealing. The plan is copied 8 times and the copies are coupled the way
  a quantum annealer's qubits are, so the search can "tunnel" through a bad plan to a better one instead of climbing
  over it.
- **Its fair rival:** ordinary annealing given exactly as many changes to try.
- **The yardstick:** an integer programme, which proves its answer is the best possible week.

Each figure is the share of the best possible plan's value, averaged over 3 runs. No method broke a hard rule.

| Days (choices) | Proven best | Skye's planner (greedy) | Annealing | Annealing, same work as quantum | Simulated quantum annealing |
|---|---|---|---|---|---|
| 1 (83) | 100%, 0.01 s* | 100% | 96.2% | 97.3% | 96.8% |
| 3 (186) | 100%, 0.01 s | 97.2% | 94.2% | 94.8% | 93.7% |
| 7 (516) | 100%, 0.02 s | 98.4% | 91.0% | 92.2% | 93.4% |
| 14 (884) | 100%, 0.04 s | 97.5% | 90.5% | 91.2% | 92.6% |
| 28 (1,776) | 100%, 0.12 s | 97.6% | 89.9% | 92.1% | 92.7%, in 18 s |

\* The first run took 1 s, most of which was loading the solver.

**Verdict:** tunnelling helps a little, but the method is still no use to Skye.

- From a week upwards, quantum-style annealing beat ordinary annealing given the same work, by 0.6 to 1.4 points.
  That fits published research on quantum annealing.
- It is still the worst way to plan his week. It reaches about 93% of the best plan, and takes seconds. Skye's simple
  planner reaches about 98% in milliseconds, and the proven best takes a tenth of a second for a whole month.
- The reason: a life's plan has structure (one thing at a time, one of each kind a day), and ordinary solvers exploit
  structure perfectly. Quantum annealing is aimed at problems without it.
- This confirms round 1's by-product: Skye's greedy planner leaves 2 to 3% on the table.

## Experiment 6: a quantum phase for every situation (B)

**Question:** round 1's circuit had one phase for everything, and it chose 0 (no interference). What if every
situation (each place, at each time of day) learns its own phase, so evidence can cancel in some situations and
reinforce in others?

- **The fair rival:** an ordinary model that learns one weight per situation, so both models learn the same number of
  numbers.
- **Setup:** the same 60 moves as round 1, taught the first half first.
- **What it learned:** 24 situations got their own phase. In 9 of them the circuit chose real interference, 6 of
  those at full cancellation.

| Model | Top guess right | Log loss | Brier | Calibration gap |
|---|---|---|---|---|
| Quantum-like: a phase per situation | 58.3% | 1.342 | 0.660 | 0.253 |
| Classical: a weight per situation | 50.0% | 1.332 | 0.675 | 0.159 |

**Verdict:** no real gain.

- The circuit's top guess was right 5 more times in 60. A gap that size happens by chance 18% of the time
  (p = 0.18).
- Its probabilities were no better: its log loss was lower in only 40% of resampled tests.
- It was also less honest about its confidence, with a calibration gap of 0.25 against 0.16.
- Given the chance, the circuit does cancel, but the cancelling does not predict him better. Both models lose to
  round 1's plain probability spread (log loss 1.205).

## Experiment 7: a Born machine learning his whole days (C)

**What a Born machine is:** a model straight from quantum physics. It is a "matrix product state", the tensor network
physicists use to describe chains of particles. It gives every possible day an *amplitude*, and the chance of that day
is the amplitude squared, as in quantum mechanics. Amplitudes can be negative, so two ways of arriving at the same day
can cancel. It runs on an ordinary computer.

**Question:** does it learn his daily pattern (his place in each of the 24 hours) better than an ordinary Markov
chain, which predicts each hour from the hour before?

**Data:** his 29 complete days, each turned into 24 hourly places.

**The score:** "surprise per day", lower is better. It is in nats: the negative log of the chance the model gave the
day he actually had. 12.4 nats a day means the model gave each hour's real place about a 60% chance, on average.

It took five tries to get a fair answer, and the early ones misled:

| Try | What was done | Born machine | Ordinary chain |
|---|---|---|---|
| 1 | Trained from scratch on the first 14 days | 46 to 51 (it memorised its training days) | 14.0 |
| 2 | Started as exactly the chain, trained a little, stopped on held-back days | 12.9 | 15.3 (same 9 days) |
| 3 | As try 2, against a chain with its smoothing tuned | 13.4 | 13.3 |
| 4 | Every day scored once by models that never saw it (cross-validation), each at its best setting | 11.7 | 12.1 |
| 5 | **Strict:** as try 4, settings chosen without seeing the scored day, and a classical twin added | **11.68** | **12.40** |

Try 4 flattered the Born machine: it was tried at more settings than the chain, and the best of many tries looks good
by luck. Try 5 is the one to trust.

- **The classical twin** is the same model with the quantum part taken out: the same size (5,184 numbers), the same
  start, the same training and the same choices. Its numbers can only be positive and add, as in an ordinary hidden
  Markov model, so nothing cancels. It is the fairest rival there is, because the only difference between it and the
  Born machine is the quantum rule.

| Model (strict test, 29 days) | Surprise per day | Chance given to each hour's real place | Beats the chain |
|---|---|---|---|
| Markov chain, smoothing tuned | 12.40 | 59.7% | |
| Classical twin (numbers only add) | 11.83 | 61.1% | 99.8% of resampled tests |
| Born machine (amplitudes can cancel) | **11.68** | **61.5%** | **100%, and on 26 of 29 days** |

- **The Born machine against the chain:** a clear win. It gave the days he actually had about twice the chance the
  chain did.
- **The Born machine against its classical twin:** the twin takes most of that gain (0.57 of the 0.72 nats). The
  Born machine was better in 86.5% of resampled tests, but the usual bar for "beyond chance" is 95%.
- When the trained Born machine's signs were stripped (try 4), it got much worse (14.0). Its cancelling amplitudes
  are doing real work inside the model, even though they only add a little over the twin.

**Verdict:** the first quantum idea in these experiments that helps one of Skye's jobs.

- Modelling his day as a tensor network, the maths of quantum chains, predicts where he will be hour by hour better
  than the ordinary chain, on days it has never seen.
- Most of the gain is the network's shape, which the classical twin shares.
- The quantum rule adds a little more, not yet proven. One more month of days would show whether the extra holds.

## Experiment 8: Grover search for his free slots (D)

**Question:** Grover's algorithm is the one proven quantum speed-up for searching. Could it find his free time faster?

It was simulated over a week of 256 half-hour slots (8 qubits), with 3 slots free for a two-hour library session.

| | Checks needed | Chance it finds a free slot |
|---|---|---|
| Ordinary search, checking slots in random order | about 64 | certain |
| Grover's algorithm | 7 | 99.7% |
| At a million slots: ordinary search | about 250,000 | certain |
| At a million slots: Grover's algorithm | 453 | about the same |

**Verdict:** the speed-up is real in the maths and useless for his calendar.

- Grover's algorithm needs a large, error-corrected quantum computer, which does not exist yet.
- It only helps when every check is costly and the items have no order. His calendar is a sorted list of a few dozen
  events, so finding free slots is one pass over them, done in microseconds.
- Simulating Grover took 10 times longer than simply scanning the week.

## What round 2 means for Skye

1. **The useful quantum idea is its maths, not its hardware.** A tensor-network model of his day, born in quantum
   physics, predicts his hours better than the ordinary chain. It runs on a normal processor and would fit on the
   phone.
2. **The cancelling part may or may not matter.** The classical twin got most of the gain. A second test once he has
   about 60 days logged would say whether the quantum rule earns its place. Until then, the twin is the safe choice:
   nearly as good, simpler, and every one of its numbers is a plain chance.
3. **Where it could help:**
   - a forecast of where he will be each hour of a day, better than today's;
   - noticing an unusual day, because a day the model finds very surprising is one where something changed.
   This is a proposal only. All milestones stay on hold at his word, and nothing was built into Skye.
4. **Real quantum computers would still buy Skye nothing.** Planning: a month is solved exactly in a tenth of a
   second. Searching: his calendar is too small and too ordered. Predicting: the gain comes from the maths, which runs
   fine without qubits.
5. **Quantum-style annealing does tunnel better than ordinary annealing,** by about a point. It still loses to Skye's
   simple planner.

## How to reproduce round 2

- `python research/quantum_spike/round2.py <places.txt> [a b c c2 c3 c4 c5 d]` runs the named experiments (all by
  default) and merges them into `round2_results.json`. That file holds numbers only: no places, no times.
- The test that counts for experiment 7 is `c5`. It takes about 80 seconds.
- Seeds are fixed, so a rerun gives the same numbers.

---

# Round 3 (20 October): every idea on the list, in every way that made sense

*Brian sent a list of ideas from quantum theory and beyond, and said: "find all possible ways and a failure means you
just haven't found the best method". So each idea got several variants. Each was compared with the strongest
ordinary rival that had the same freedom, and scored only on days or moments it had never seen. Data: his place log
(29 full days and today so far), plus his nudge, battery and screen logs, which he allowed exported to a file outside
the repository. Everything ran on the Dell's CPU (`round3.py`, `round3_nudges.py`), apart from Skye and the P4.*

## In one paragraph

**The quantum ideas did not survive a fair fight; four ordinary ideas from his list clearly did.**

- **Quantum ideas:**
  - Round 2's one quantum win, the Born machine, was overturned. Once its classical twin was trained the standard
    way, the twin matched or beat it in every setting.
  - Interference with context, quantum walks and quantum cognition gave no gain either.
- **What works, all from the "other theories" half of the list:**
  - **Bayesian calibration:** Skye's percentages become honest.
  - **Durations:** knowing how long he has been somewhere is the best "where next" for the next few hours.
  - **Replanning every hour (control theory):** nearly doubles the value of planning once in the morning.
  - **Surprise scores:** they find unusual hours and days.
- **Nudges:** the sleep nudges change nothing he does, and a learning rule beats Skye's current nudging at every
  cost tried.

## Experiment 9: tensor networks, five settings, three classical twins (T)

**Question:** in round 2 the Born machine beat its classical twin in 86.5% of resampled tests, short of proof. Does
the edge hold up when the test is repeated, and when the model gets more room?

- **The settings:**
  - his hourly days, with three different ways of splitting days into test groups;
  - a bigger bond (12), which gives room for memory, and covers a complex-valued Born machine of bond 6;
  - weekday or weekend known all day;
  - half-hour slots.
- **The classical twins, three of them:**
  - the plain twin from round 2;
  - a "floored" twin, whose weights can never reach zero;
  - a log-space twin. Each weight is e to a learned number, the standard way to train positive weights.

The plain twin broke whenever it got more room. With the bigger bond, with weekdays/weekends and at half-hour slots,
it set some paths to "impossible" and then met them on a test day, scoring 35 to 63. The floored twin fixed the
breakage but learned worse. The log-space twin is the fair rival, and the table uses it:

| Setting (strict test) | Markov chain | Classical twin, log space | Born machine | Born better in |
|---|---|---|---|---|
| Hourly, 3 splits averaged per day | 12.48 | **11.80** | 11.93 | 17.5% |
| Bigger bond (12) | 12.40 | 11.69 | 11.68 | 52.8% (a tie) |
| Weekday or weekend known | 12.59* | **11.76** | 12.40 | 0.8% |
| Half-hour slots | 17.99 | 17.46 | 17.54 | 43.8% (a tie) |

Scores are surprise per day, lower is better. \* The two-chains model (one for weekdays, one for weekends). A single
chain told the kind of day only at midnight scored 12.48.

Round 2's apparent edge came from the split and a weakly trained twin. Averaged over three splits, the Born machine
and round 2's twin tie (11.93 each). The log-space twin beat the Born machine on all three splits: 11.67, 12.18 and
11.56, against 11.76, 12.39 and 11.64.

**Verdict:** the quantum rule is settled, and it does not help at his data size.

- **What survives is the tensor network's shape.** Both twins and the Born machine beat the Markov chain by about 5%
  a day, and by more when forecasting the rest of a day (experiment 12).
- **Amplitudes that cancel add nothing** once the classical version is trained properly. That held in 5 settings.
- Re-running it when he has 60 or more days is one command, but there is no sign that more data would flip it.

## Experiment 10: interference with context (Q)

**Question:** can amplitudes that reinforce or cancel join two pieces of evidence better than ordinary chances do? His
example was that 8 PM before an exam is not 8 PM on an ordinary weekday.

- **The two pieces of evidence:** where he is, and the clock (hour, and weekday or weekend).
- **What learns its own numbers:** each situation, meaning where he is plus weekday or weekend. A second run added the
  48 hours before each of his two CATs.
- **The pairs:** six ways to join the evidence, in three pairs with the same number of free numbers.
- **The test:** 667 hours, each predicted from other days only.

| Free numbers | Classical rule | Its score | Quantum rule | Its score | Quantum better in |
|---|---|---|---|---|---|
| 1 | weighted average (mix) | **0.457** | one phase | 0.484 | 0.6% |
| 2 | multiply the chances (pool) | 0.517 | phase and weight | 0.463 | 92.6% |
| 7 | average plus a bias per place | 0.459 | a phase for every place | 0.460 | 38% |

Scores are log loss, lower is better. Top guess right: 86 to 87% for all.

With the CAT window added, the pattern was the same: mix 0.460, phase and weight 0.467, phase per place 0.464, and the
quantum rules better in 0.1%, 97.6% and 39%.

**Verdict:** no gain over the best classical rule.

- The best rule overall is the simplest: a weighted average.
- The quantum rules only beat multiplying the chances, the weakest classical rule.
- The models did learn to cancel in some situations (8 to 11 phases away from zero), but it did not predict him
  better.
- **The exam idea cannot be tested yet.** The month holds only 2 CATs (94 hours in their 48-hour windows), and adding
  that context made every model slightly worse. Retest it in his exam season (CATs in November, finals in December).

## Experiment 11: quantum walks on his place graph (W)

**Question:** a quantum walk moves through a graph as a wave, so paths interfere. Does that predict where he will be
1, 2 or 3 hours from now better than a classical random walk?

- The **quantum stochastic walk** mixes the two, with a dial omega: 1 is fully classical and 0 fully quantum. The
  walk learns the dial itself.
- Every walk got the same extras: a stay-put strength for each place, and a version per time of day.

| Model | 1 hour | 2 hours | 3 hours |
|---|---|---|---|
| Classical walk | 0.487 | 0.644 | 0.681 |
| Quantum walk | 0.606 | 0.857 | 0.943 |
| Quantum stochastic walk | 0.488 | 0.645 | 0.679 |
| Classical walk, by time of day | **0.459** | 0.606 | 0.662 |
| Quantum stochastic walk, by time of day | 0.461 | **0.606** | **0.661** |
| Clock-aware chain (round 2's) | 0.533 | 0.646 | 0.679 |

**Verdict:** the pure quantum walk is a dead end by its nature, and the mixed walk gains nothing.

- **The pure quantum walk was much worse at every horizon.** A wave sloshes back and forth and never settles, while
  his habits settle. That is a mismatch in the maths, not a lack of data.
- **The mixed walk chose to be mostly classical** (omega 0.74 to 0.96) and tied with the classical walk. Its edge at
  3 hours was 0.002.

## Experiment 12: Bayesian calibration (B)

**Question:** when Skye says "70%", is it right 70% of the time? Can learning from evidence make it so?

Each of 552 hours was predicted only from the days before it. Every setting a method learns was chosen by how well it
would have predicted the week before (empirical Bayes).

| Method | Log loss | Top guess right | Calibration gap | Gap for "he leaves within the hour" |
|---|---|---|---|---|
| Fixed smoothing (today's kind of count) | 0.614 | 83.0% | 0.140 | 0.173 |
| Smoothing learned from his past | 0.576 | 83.0% | 0.046 | 0.083 |
| **Hierarchy** (place+hour, backing off to place+time of day, then place) | 0.514 | 86.4% | **0.022** | **0.021** |
| Hierarchy + weekday/weekend level | 0.533 | 86.4% | 0.032 | 0.025 |
| Hierarchy + temperature scaling | 0.503 | 86.4% | 0.051 | 0.053 |
| Bayesian mixture of depths | **0.491** | **86.6%** | 0.038 | 0.049 |

**Verdict:** a clear win.

- **The hierarchy's percentages are honest:** its calibration gap is about 2 points, against 14.
- **The mixture predicts best** (log loss down 20%).
- Every method beat fixed smoothing in at least 98.5% of resampled tests.
- This is the cheapest improvement in the whole study: counting, done properly.

## Experiment 13: durations, where he will be in the next hours (D)

**Question:** routines have durations. Does knowing how long he has already been somewhere predict the next hours
better? This is a semi-Markov model.

Each of the last 15 days was forecast hour by hour from the days before it, given his day so far.

| Model | 1 hour ahead | 2 hours | 3 hours | 6 hours | "Leaves within the hour" (Brier) |
|---|---|---|---|---|---|
| He stays put | 0.588 | 0.793 | 0.870 | 0.871 | 0.112 |
| Clock-aware chain | 0.508 | 0.592 | 0.640 | 0.756 | 0.088 |
| Classical twin, log space (day so far) | 0.479 | 0.538 | 0.565 | 0.653 | 0.086 |
| Born machine (day so far) | 0.479 | 0.534 | **0.560** | **0.649** | 0.083 |
| **Semi-Markov** (how long he has been there) | **0.461** | **0.530** | 0.561 | 0.652 | **0.078** |

Each tensor network is shown at its better of two settings.

**Verdict:** a clear win for durations.

- The semi-Markov model is the best "where next" for the next 2 hours, level at 3, and the best at saying whether he
  is about to leave. It is simple, readable and tiny.
- The tensor networks reading his whole day so far come close, and are slightly ahead at 6 hours. Born and twin tie.

## Experiment 14: surprise, finding unusual days (S)

**Question:** information theory measures surprise: the model's own estimate of how unlikely what happened was. Does
it catch unusual days, and does it say anything about today?

- **Planted oddities** were added to real held-out days. The table shows how often the odd day scored more surprising
  than a normal day (0.5 = chance, 1 = always).

| Planted oddity | Chain | Classical twin | Born machine |
|---|---|---|---|
| An odd place for 3 hours | 0.87 | **0.91** | 0.86 |
| The whole day 3 hours late | 0.47 to 0.59 | 0.47 to 0.55 | 0.47 to 0.53 |
| Two days spliced at noon | 0.48 | 0.48 | 0.49 |

- **His most unusual days** were the same for all three models (rank agreement 0.99): **30 September**, 28 September
  and 23 September.
  - 30 September holds 7 evening hours logged at the gym. That is probably the gym misreading fixed on 13 October, so
    surprise catches sensor faults as well as real changes.
- **Today, up to 21:00,** was more unusual than about 70% of his days.
  - The most unusual hour was **16:00**: he was on campus, which no other day in the month had at that hour. He
    stayed until about 20:00.

**Verdict:** it works for the right kind of oddity.

- It reliably flags being somewhere unusual.
- It is blind to a normal day done late, or two normal halves glued together, because each hour looks ordinary.
  Catching those needs a model of whole-day shape, which the tensor networks were not enough for.

## Experiment 15: replanning the day as it happens (M)

**Question:** control theory says to plan, act, observe, and plan again. Does replanning a day's offers every hour,
from where he really is, beat planning once in the morning? Is an exact planner worth it, or a better forecast?

- **The offers:** each is placed where he can take it. Revision at the library, the gym at the gym, an errand in town,
  reading, laundry and a walk at home or on campus.
- **The scoring:** an offer he could take scores its value. One he could not take loses half its value, as a wasted
  interruption.
- **The test:** his last 15 real days, each forecast from the days before it.

| Plan | Value a day | Share of best possible | Offers a day | Ones he could take | Plan changes a day |
|---|---|---|---|---|---|
| No forecast (assume he is free anywhere) | -1.21 | -14% | 6.0 | 43% | 0 |
| Planned once at 08:00 (exact) | 4.20 | 50% | 3.0 | 100% | 0 |
| **Replanned every hour** (greedy) | **7.93** | **94%** | 4.1 | 98% | 0.07 |
| Replanned every hour, exact (model predictive control) | 7.93 | 94% | 4.1 | 98% | 0.07 |
| Replanned every hour, tensor network forecast | 7.93 | 94% | 4.1 | 98% | 0.27 |
| Hindsight (knew his day) | 8.43 | 100% | 4.1 | 100% | 0 |

**Verdict:** replanning is the big win; the rest doesn't matter at this size.

- **Replanning as the day unfolds nearly doubles the value of planning once.** That is control theory's core idea.
- Exact against greedy, and chain against tensor network, made no difference.
- Skye already replans on every tick. The lesson is to keep doing that, with offers placed where he is likely to be.

## Experiment 16: when to nudge, and when to stay quiet (N: active inference)

**What a nudge actually changed.** Moments were taken every 10 minutes:

- **Charge:** 991 moments with the battery at 30% or less and not charging. 296 of them were nudged.
- **Sleep:** 548 moments with the screen on between 22:00 and 04:00. 137 of them were nudged.

| | Goal within 30 minutes, nudged | Not nudged | Difference in the same situation | Nudges swiped away |
|---|---|---|---|---|
| CHARGE_NOW (he plugs in) | 47.6% | 23.5% | **+5 points** | 45% |
| SLEEP_NOW (screen off for 30 minutes) | 15.3% | 16.1% | **-1.7 points** | 68% |

The raw gap for charging is mostly the situation (nudges fire when the battery is lowest). Within the same battery
level, time and screen state, a nudge adds about 5 points. **Sleep nudges change nothing,** and after midnight he
swipes away 72 to 90% of them.

**The replay.** His real moments were replayed in order. Each rule started knowing nothing and learned from the
answers to its own choices, drawn from his response model. An interruption cost 0.1 of a goal, and a swipe another
0.2.

| Rule | Charge: value per moment | Nudges a month | Sleep: value per moment | Nudges a month |
|---|---|---|---|---|
| Never nudge | 0.304 | 0 | **0.169** | 0 |
| What Skye did | 0.257 | 296 | 0.107 | 137 |
| Best current guess (greedy Bayes) | 0.298 | 126 | 0.162 | 24 |
| Thompson sampling | 0.282 | 264 | 0.142 | 71 |
| Optimism (UCB) | 0.259 | 392 | 0.104 | 156 |
| Active inference | 0.294 | 188 | 0.159 | 35 |
| Active inference, light curiosity | 0.296 | 137 | 0.160 | 23 |
| Oracle (knew his response model) | 0.313 | 170 | 0.169 | 0 |

- **The costs change the winner, but not the lesson.**
  - With free nudges, the learning rules beat Skye clearly for charging (0.389 and 0.385 against 0.314).
  - At half the costs, active inference 0.323 ≈ best guess 0.322 > never 0.303 > Skye 0.285.
  - At double the costs, staying quiet wins.

**Verdict:**

- **Learning beats Skye's rule.** Every learning rule beat what Skye did, at every cost tried.
- **Sleep nudges should stop.** They do not work, and the best rule is silence.
- **Active inference did as well as a plain best guess, but no better.** Its curiosity term bought nothing extra
  within a month.
- **The caveat:** nudges were not handed out at random, so these effects are estimates within situations. A small
  randomised hold-back (Skye has one, at 15%, but it fired once) would make them certain.

## Experiment 17: order effects, quantum cognition (O)

**Question:** in quantum models of judgement, the order of questions changes the answers. The model also makes one
prediction with no free numbers, the "QQ equality". Do his answers to back-to-back nudges show either?

**Data:** 70 back-to-back pairs within an hour: charge then sleep 38, sleep then charge 32.

| | Charge nudge first / second | Sleep nudge first / second | Second-vs-first gap beyond chance? | QQ equality |
|---|---|---|---|---|
| Did it (the goal happened) | 71% / 69% | 13% / 14% | no (p = 0.66) | holds (gap 0.01, range ±0.3) |
| Swiped it away | 50% / 59% | 50% / 61% | no (p = 0.32) | holds (gap 0.005, range ±0.23) |

**Verdict:** there are no order effects to explain, so this is dead at this data size.

- Whichever came first, what he did was the same.
- The second nudge was swiped a little more often whichever it was. That fits a plain "a second interruption annoys
  more" as well as any quantum model.
- The QQ equality holds, but trivially, and with intervals too wide to mean much. A real test needs hundreds of pairs.

## Every idea, round 1 to 3: works, dead at this data size, or dead by nature

| Idea | Status | Why |
|---|---|---|
| Quantum computers (QAOA, Grover, quantum annealing) | Dead for Skye's sizes | His problems are small and structured; ordinary solvers are exact in milliseconds |
| Simulated quantum annealing | Works slightly, still loses | Beats ordinary annealing by about a point, loses to Skye's planner |
| Interference (one phase, a phase per situation, a phase per place, CAT context) | No gain at this data size | The simplest classical average wins; retest exam context in November |
| Born machine (quantum rule) | No gain at this data size | The classical twin, trained properly, matches or beats it in 5 settings |
| Tensor networks (the shape) | **Works** | About 5% better than the chain on whole days; good rest-of-day forecasts |
| Pure quantum walk | Dead by nature | A wave never settles into habits |
| Quantum stochastic walk | No gain | It chooses to be classical |
| Quantum cognition (order effects) | Dead at this data size | No order effect in 70 pairs; needs hundreds |
| Bayesian calibration (hierarchy) | **Works** | Calibration gap 14 points to 2; log loss down 16 to 20% |
| Durations (semi-Markov) | **Works** | Best "where next" for the next 2 hours, and best "about to leave" |
| Surprise (information theory) | **Works** for odd places | Flags unusual hours and sensor faults; blind to shifted days |
| Replanning (control theory) | **Works** | Nearly doubles planning once; exactness doesn't matter at this size |
| Active inference | Ties a plain best guess | Both beat Skye's current nudging; sleep nudges should stop |

## What round 3 means for Skye (proposals only; all milestones stay on hold)

1. **Honest percentages:** a Bayesian hierarchy over his counts, for every prediction Skye shows.
2. **"Where next" that knows durations:** the semi-Markov model for the next few hours, with the tensor network for
   the rest of the day.
3. **Keep replanning hourly,** with offers placed where he is likely to be.
4. **Nudges that learn from his answers:**
   - stop sleep nudges, or let them earn their place;
   - add a working random hold-back so their effect can be measured.
5. **An unusual-day score,** which would also catch sensor faults like the 30 September gym hours.

## How to reproduce round 3

- `python research/quantum_spike/round3.py <places.txt> [t t2 t3 th q w b d s m]` runs the named experiments and
  merges them into `round3_results.json`. The tensor network runs take about 20 minutes; the others under 6 minutes
  each.
- `python research/quantum_spike/round3_nudges.py <recs.txt> <battery.txt> <screen.txt>` writes
  `round3_nudges_results.json`.
- All exports stay outside the repository. The results files hold numbers, dates and hours only.
