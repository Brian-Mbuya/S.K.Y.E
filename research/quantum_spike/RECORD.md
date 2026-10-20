# Skye and quantum simulation: what was done, and what it showed

*Record of the experiments, 19–20 October 2026. All other milestones were put on hold for this at Brian's word.*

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
