# Skye and quantum simulation: what was done, and what it showed

*Record of the experiments, 19–20 October 2026 (round 2 is at the end). All other milestones were put on hold for this at Brian's word.*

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
