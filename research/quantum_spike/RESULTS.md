# M6: quantum-inspired schedule search vs Skye's planner (2026-10-20)

Isolated research (`spike.py`, numpy only, fixed seeds). Nothing here runs on the phone or the Dell.
**All of it is classical computation on a CPU.** The QUBO is the form a quantum annealer or QAOA
would take; solving it with simulated annealing is "quantum-inspired" in that sense only. No qubits
were simulated. A statevector for one day's ~40 choices would need 2^40 amplitudes, and it would
be slower still.

## The problem
One day from 08:00 to 22:00 in half hours, with 1 to 2 fixed three-hour classes. 5 to 7 offers
(revision, gym, an errand, a walk, laundry, reading, a call home), each with its length, value and
allowed start window. Pick at most one start per offer, with no overlaps and nothing on a class, to
get the most value. 40 synthetic week-shaped days; the median day has 40 binary choices.

## Results (40 days)
| solver | best possible day found | mean shortfall from the best | days with a broken rule | median time |
|---|---|---|---|---|
| greedy (how `DayOptimizer` places offers today) | 19/40 | 9.6% | 0 | <0.01 ms |
| exact branch and bound | 40/40 | 0% | 0 | 0.15 ms |
| QUBO + simulated annealing | 40/40 | 0% | 0 | 817 ms |

## Conclusion
- The quantum-inspired formulation **finds the best day, but it is about 5,000× slower** than an
  exact search, which is trivial at this size. It earns no place in Skye, now or on the phone.
- The real finding is about the greedy planner: on more than half of these days it leaves value on
  the table (9.6% on average). A small exact search over a day's few offers would plan better at a
  cost well under a millisecond. That is a classical change, worth a later, separately tested step
  in `DayOptimizer` (hard rules still checked over the result; offers still only offers).
- Uncertainty ("what is he likely doing") is a separate question. A plain Bayesian or HMM filter is
  the right baseline there. A phase or interference term would need a concrete representation and a
  calibration win to justify it, and none is proposed.

## Reproduce
`python research/quantum_spike/spike.py` prints the summary and writes `results.json`.
