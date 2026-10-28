# The Dell's message reader on the golden set

Appended by `python -m evals.messages run`. Metrics: `shared/evals/messages/README.md`.

### ollama_chat/qwen3:4b (extraction) — 2026-10-09 10:17

| split | n | kind | fields | abstain | wrong_confident | p50_s | p95_s |
|---|---|---|---|---|---|---|---|
| dev | 30 | 26/30 | 45/52 | 0/30 | 2/30 | 2.66 | 4.35 |
| heldout | 40 | 27/40 | 64/75 | 0/40 | 9/40 | 2.4 | 3.85 |
| all | 70 | 53/70 | 109/127 | 0/70 | 11/70 | 2.5 | 4.2 |

P4 over Vulkan (driver 511), Ollama 0.40.1; the serving extraction role.

<details><summary>misses</summary>

- m002 [dev] '472 imeahirishwa hadi wiki ijayo': fyi (0.95) want ['cancel']
- m003 [dev] 'COSC 428 will be held in SRP 101 today': confirm (0.50) want ['venue']
- m019 [dev] 'The 1pm 434 class is now at 3pm': fyi (0.50) want ['move']
- m025 [dev] 'Brian umekula? Nipigie ukipata time': task (0.50) want ['ask']
- m032 [heldout] '428 lec imesongezwa hadi saa nane': confirm (0.50) want ['move']
- m033 [heldout] '435 tutakuwa SGT 2 leo badala ya BSL303': move (0.50) want ['venue']
- m034 [heldout] 'CAT ya 464 ni next Wednesday 4pm': confirm (0.50) want ['event', 'task', 'fyi']
- m035 [heldout] 'Who has the 451 notes from Friday?': task (0.85) want ['fyi', 'ask', 'noise']
- m042 [heldout] '451 practical starts at 8 today not 7': confirm (1.00) want ['move']
- m044 [heldout] '472 tomorrow will be in BSR 302': fyi (0.50) want ['venue']
- m050 [heldout] 'The 464 lecturer will come at 5 instead of 4': fyi (0.50) want ['move']
- m053 [heldout] 'Hey Brian, lend me 200 till Friday?': task (0.50) want ['ask']
- m055 [heldout] 'Venue for 428 today is SGT 1': fyi (0.50) want ['venue']
- m060 [heldout] 'Brian nimekutumia pesa ya fare': task (0.50) want ['fyi', 'ask']
- m062 [heldout] 'The 472 class has been pushed to 9am': fyi (0.50) want ['move']
- m068 [heldout] 'Nimeshare notes kwa drive': task (0.50) want ['fyi', 'noise']
- m070 [heldout] 'Lecturer says 428 starts 11 today': confirm (0.50) want ['move']

</details>

### ollama_chat/qwen3:1.7b (extraction) — 2026-10-09 10:19

| split | n | kind | fields | abstain | wrong_confident | p50_s | p95_s |
|---|---|---|---|---|---|---|---|
| dev | 30 | 24/30 | 48/52 | 0/30 | 2/30 | 1.01 | 3.19 |
| heldout | 40 | 31/40 | 66/75 | 0/40 | 4/40 | 1.1 | 2.27 |
| all | 70 | 55/70 | 114/127 | 0/70 | 6/70 | 1.09 | 2.63 |

The extraction role's params with the model overridden for this run only.

<details><summary>misses</summary>

- m001 [dev] 'Guys the 434 lecturer says we meet at 2 instead ': cancel (0.50) want ['move']
- m003 [dev] 'COSC 428 will be held in SRP 101 today': confirm (0.50) want ['venue']
- m014 [dev] 'Prayer meeting tonight at 7 in the chapel': fyi (0.50) want ['event']
- m018 [dev] 'Are you coming for the match today?': fyi (0.50) want ['ask']
- m019 [dev] 'The 1pm 434 class is now at 3pm': fyi (0.50) want ['move']
- m029 [dev] 'Get 1GB for 20 bob dial *544#': fyi (0.50) want ['noise']
- m032 [heldout] '428 lec imesongezwa hadi saa nane': cancel (0.50) want ['move']
- m033 [heldout] '435 tutakuwa SGT 2 leo badala ya BSL303': fyi (0.50) want ['venue']
- m035 [heldout] 'Who has the 451 notes from Friday?': task (0.50) want ['fyi', 'ask', 'noise']
- m037 [heldout] 'Meeting ya group 7 kesho 11am library': fyi (0.50) want ['event']
- m042 [heldout] '451 practical starts at 8 today not 7': fyi (0.50) want ['move']
- m050 [heldout] 'The 464 lecturer will come at 5 instead of 4': cancel (0.50) want ['move']
- m052 [heldout] 'Get 50% off pizza this weekend only!': fyi (0.50) want ['noise']
- m054 [heldout] 'Brian remember to bring the extension cable tomo': fyi (0.50) want ['task']
- m070 [heldout] 'Lecturer says 428 starts 11 today': cancel (0.50) want ['move']

</details>

### ollama_chat/qwen3:4b (extraction) — 2026-10-09 20:01

| split | n | kind | fields | abstain | wrong_confident | p50_s | p95_s |
|---|---|---|---|---|---|---|---|
| dev | 30 | 25/30 | 44/52 | 2/30 | 0/30 | 2.02 | 3.62 |
| heldout | 40 | 32/40 | 63/75 | 9/40 | 1/40 | 2.26 | 3.57 |
| all | 70 | 57/70 | 107/127 | 11/70 | 1/70 | 2.07 | 3.57 |

With the line-backing check (checked() marks a reading its words do not back 0.3).

<details><summary>misses</summary>

- m001 [dev] 'Guys the 434 lecturer says we meet at 2 instead ': fyi (0.50) want ['move']
- m002 [dev] '472 imeahirishwa hadi wiki ijayo': fyi (1.00) want ['cancel']
- m003 [dev] 'COSC 428 will be held in SRP 101 today': confirm (0.30) want ['venue']
- m014 [dev] 'Prayer meeting tonight at 7 in the chapel': fyi (0.50) want ['event']
- m019 [dev] 'The 1pm 434 class is now at 3pm': fyi (0.50) want ['move']
- m032 [heldout] '428 lec imesongezwa hadi saa nane': cancel (0.30) want ['move']
- m033 [heldout] '435 tutakuwa SGT 2 leo badala ya BSL303': fyi (0.50) want ['venue']
- m037 [heldout] 'Meeting ya group 7 kesho 11am library': fyi (0.50) want ['event']
- m042 [heldout] '451 practical starts at 8 today not 7': confirm (0.30) want ['move']
- m044 [heldout] '472 tomorrow will be in BSR 302': fyi (0.50) want ['venue']
- m060 [heldout] 'Brian nimekutumia pesa ya fare': task (0.50) want ['fyi', 'ask']
- m062 [heldout] 'The 472 class has been pushed to 9am': fyi (0.95) want ['move']
- m070 [heldout] 'Lecturer says 428 starts 11 today': confirm (0.30) want ['move']

</details>

### ollama_chat/qwen3:1.7b (extraction) — 2026-10-09 20:02

| split | n | kind | fields | abstain | wrong_confident | p50_s | p95_s |
|---|---|---|---|---|---|---|---|
| dev | 30 | 24/30 | 48/52 | 2/30 | 0/30 | 0.57 | 1.11 |
| heldout | 40 | 31/40 | 66/75 | 5/40 | 1/40 | 0.61 | 1.09 |
| all | 70 | 55/70 | 114/127 | 7/70 | 1/70 | 0.58 | 1.09 |

With the line-backing check.

<details><summary>misses</summary>

- m001 [dev] 'Guys the 434 lecturer says we meet at 2 instead ': cancel (0.30) want ['move']
- m003 [dev] 'COSC 428 will be held in SRP 101 today': confirm (0.30) want ['venue']
- m014 [dev] 'Prayer meeting tonight at 7 in the chapel': fyi (0.50) want ['event']
- m018 [dev] 'Are you coming for the match today?': fyi (0.50) want ['ask']
- m019 [dev] 'The 1pm 434 class is now at 3pm': fyi (0.50) want ['move']
- m029 [dev] 'Get 1GB for 20 bob dial *544#': fyi (0.50) want ['noise']
- m032 [heldout] '428 lec imesongezwa hadi saa nane': cancel (0.30) want ['move']
- m033 [heldout] '435 tutakuwa SGT 2 leo badala ya BSL303': fyi (0.50) want ['venue']
- m037 [heldout] 'Meeting ya group 7 kesho 11am library': fyi (0.50) want ['event']
- m042 [heldout] '451 practical starts at 8 today not 7': fyi (0.50) want ['move']
- m050 [heldout] 'The 464 lecturer will come at 5 instead of 4': cancel (0.30) want ['move']
- m052 [heldout] 'Get 50% off pizza this weekend only!': fyi (0.50) want ['noise']
- m054 [heldout] 'Brian remember to bring the extension cable tomo': fyi (0.50) want ['task']
- m069 [heldout] '434 will be online today, link on Teams': confirm (0.50) want ['venue', 'fyi']
- m070 [heldout] 'Lecturer says 428 starts 11 today': cancel (0.30) want ['move']

</details>

### ollama_chat/qwen3:4b-instruct-2507-q4_K_M (extraction) — 2026-10-11 12:42

| split | n | kind | fields | abstain | wrong_confident | p50_s | p95_s |
|---|---|---|---|---|---|---|---|
| dev | 30 | 26/30 | 48/52 | 1/30 | 0/30 | 2.7 | 15.28 |
| heldout | 40 | 31/40 | 67/75 | 7/40 | 2/40 | 2.24 | 17.46 |
| all | 70 | 57/70 | 115/127 | 8/70 | 2/70 | 2.28 | 15.28 |

after the world primer + Swahili time (2026-10-11)

<details><summary>misses</summary>

- m001 [dev] 'Guys the 434 lecturer says we meet at 2 instead ': fyi (0.50) want ['move']
- m003 [dev] 'COSC 428 will be held in SRP 101 today': confirm (0.30) want ['venue']
- m014 [dev] 'Prayer meeting tonight at 7 in the chapel': fyi (0.50) want ['event']
- m019 [dev] 'The 1pm 434 class is now at 3pm': fyi (0.50) want ['move']
- m032 [heldout] '428 lec imesongezwa hadi saa nane': cancel (0.30) want ['move']
- m033 [heldout] '435 tutakuwa SGT 2 leo badala ya BSL303': fyi (0.50) want ['venue']
- m037 [heldout] 'Meeting ya group 7 kesho 11am library': fyi (0.50) want ['event']
- m042 [heldout] '451 practical starts at 8 today not 7': confirm (0.30) want ['move']
- m050 [heldout] 'The 464 lecturer will come at 5 instead of 4': fyi (0.50) want ['move']
- m052 [heldout] 'Get 50% off pizza this weekend only!': fyi (0.50) want ['noise']
- m053 [heldout] 'Hey Brian, lend me 200 till Friday?': task (0.50) want ['ask']
- m069 [heldout] '434 will be online today, link on Teams': confirm (0.50) want ['venue', 'fyi']
- m070 [heldout] 'Lecturer says 428 starts 11 today': confirm (0.30) want ['move']

</details>

### ollama_chat/qwen3:4b-instruct-2507-q4_K_M (extraction) — 2026-10-11 12:48

| split | n | kind | fields | abstain | wrong_confident | p50_s | p95_s |
|---|---|---|---|---|---|---|---|
| dev | 30 | 26/30 | 48/52 | 1/30 | 0/30 | 2.68 | 8.85 |
| heldout | 40 | 34/40 | 66/75 | 10/40 | 1/40 | 2.59 | 8.37 |
| all | 70 | 60/70 | 114/127 | 11/70 | 1/70 | 2.59 | 8.37 |

baseline: the prompt before the world glossary (control run, 2026-10-11)

<details><summary>misses</summary>

- m001 [dev] 'Guys the 434 lecturer says we meet at 2 instead ': fyi (0.50) want ['move']
- m003 [dev] 'COSC 428 will be held in SRP 101 today': confirm (0.30) want ['venue']
- m014 [dev] 'Prayer meeting tonight at 7 in the chapel': fyi (0.50) want ['event']
- m019 [dev] 'The 1pm 434 class is now at 3pm': fyi (0.50) want ['move']
- m032 [heldout] '428 lec imesongezwa hadi saa nane': cancel (0.30) want ['move']
- m037 [heldout] 'Meeting ya group 7 kesho 11am library': fyi (0.50) want ['event']
- m042 [heldout] '451 practical starts at 8 today not 7': confirm (0.30) want ['move']
- m050 [heldout] 'The 464 lecturer will come at 5 instead of 4': fyi (0.50) want ['move']
- m053 [heldout] 'Hey Brian, lend me 200 till Friday?': task (0.50) want ['ask']
- m070 [heldout] 'Lecturer says 428 starts 11 today': confirm (0.30) want ['move']

</details>

### ollama_chat/qwen3:4b-instruct-2507-q4_K_M (extraction) — 2026-10-11 12:53

| split | n | kind | fields | abstain | wrong_confident | p50_s | p95_s |
|---|---|---|---|---|---|---|---|
| dev | 30 | 26/30 | 48/52 | 2/30 | 0/30 | 2.58 | 10.88 |
| heldout | 40 | 33/40 | 67/75 | 10/40 | 1/40 | 2.29 | 6.45 |
| all | 70 | 59/70 | 115/127 | 12/70 | 1/70 | 2.34 | 6.45 |

prompt as before; Swahili clocks and days read by Python only (2026-10-11)

<details><summary>misses</summary>

- m001 [dev] 'Guys the 434 lecturer says we meet at 2 instead ': fyi (0.50) want ['move']
- m003 [dev] 'COSC 428 will be held in SRP 101 today': confirm (0.30) want ['venue']
- m014 [dev] 'Prayer meeting tonight at 7 in the chapel': fyi (0.50) want ['event']
- m019 [dev] 'The 1pm 434 class is now at 3pm': fyi (0.50) want ['move']
- m032 [heldout] '428 lec imesongezwa hadi saa nane': cancel (0.30) want ['move']
- m037 [heldout] 'Meeting ya group 7 kesho 11am library': fyi (0.50) want ['event']
- m042 [heldout] '451 practical starts at 8 today not 7': confirm (0.30) want ['move']
- m050 [heldout] 'The 464 lecturer will come at 5 instead of 4': fyi (0.50) want ['move']
- m052 [heldout] 'Get 50% off pizza this weekend only!': fyi (0.50) want ['noise']
- m053 [heldout] 'Hey Brian, lend me 200 till Friday?': task (0.50) want ['ask']
- m070 [heldout] 'Lecturer says 428 starts 11 today': confirm (0.30) want ['move']

</details>

### ollama_chat/qwen3.5:4b (extraction) — 2026-10-20 11:25

| split | n | kind | fields | abstain | wrong_confident | p50_s | p95_s |
|---|---|---|---|---|---|---|---|
| dev | 3 | 2/3 | 7/9 | 0/3 | 0/3 | 3.17 | 216.67 |
| heldout | 0 | — | — | — | — | 0.0 | 0.0 |
| all | 3 | 2/3 | 7/9 | 0/3 | 0/3 | 3.17 | 216.67 |

smoke

<details><summary>misses</summary>

- m001 [dev] 'Guys the 434 lecturer says we meet at 2 instead ': fyi (0.50) want ['move']

</details>

### ollama_chat/qwen3.5:4b (extraction) — 2026-10-20 11:30

| split | n | kind | fields | abstain | wrong_confident | p50_s | p95_s |
|---|---|---|---|---|---|---|---|
| dev | 40 | 33/40 | 64/69 | 1/40 | 2/40 | 2.83 | 3.16 |
| heldout | 40 | 31/40 | 67/75 | 8/40 | 3/40 | 2.76 | 3.25 |
| all | 80 | 64/80 | 131/144 | 9/80 | 5/80 | 2.8 | 3.23 |

M4 candidate: qwen3.5:4b, golden 70 + pack 10

<details><summary>misses</summary>

- m001 [dev] 'Guys the 434 lecturer says we meet at 2 instead ': fyi (0.50) want ['move']
- m009 [dev] 'Installation dinner Saturday 6pm at Chuka hotel': fyi (0.50) want ['event']
- m014 [dev] 'Prayer meeting tonight at 7 in the chapel': fyi (0.50) want ['event']
- m019 [dev] 'The 1pm 434 class is now at 3pm': fyi (0.50) want ['move']
- m033 [heldout] '435 tutakuwa SGT 2 leo badala ya BSL303': fyi (0.50) want ['venue']
- m037 [heldout] 'Meeting ya group 7 kesho 11am library': fyi (0.50) want ['event']
- m039 [heldout] 'Mbuya umefika?': noise (0.50) want ['ask']
- m042 [heldout] '451 practical starts at 8 today not 7': fyi (0.50) want ['move']
- m050 [heldout] 'The 464 lecturer will come at 5 instead of 4': fyi (0.50) want ['move']
- m052 [heldout] 'Get 50% off pizza this weekend only!': fyi (0.50) want ['noise']
- m053 [heldout] 'Hey Brian, lend me 200 till Friday?': task (0.50) want ['ask']
- m060 [heldout] 'Brian nimekutumia pesa ya fare': task (0.50) want ['fyi', 'ask']
- m070 [heldout] 'Lecturer says 428 starts 11 today': confirm (0.30) want ['move']
- m074 [dev] 'Hakuna 464 kesho, mwalimu ako safari': fyi (0.50) want ['cancel']
- m076 [dev] 'Brian umefika salama? Nipigie ukipata nafasi': noise (0.50) want ['ask']
- m078 [dev] 'Has anyone done the 451 assignment? Due Friday 5': ask (0.50) want ['task', 'fyi']

</details>

### ollama_chat/qwen3:4b-instruct-2507-q4_K_M (extraction) — 2026-10-20 11:34

| split | n | kind | fields | abstain | wrong_confident | p50_s | p95_s |
|---|---|---|---|---|---|---|---|
| dev | 40 | 31/40 | 64/69 | 5/40 | 2/40 | 2.21 | 15.18 |
| heldout | 40 | 34/40 | 67/75 | 9/40 | 1/40 | 1.62 | 2.57 |
| all | 80 | 65/80 | 131/144 | 14/80 | 3/80 | 2.0 | 14.36 |

M4 baseline: today's 4B, golden 70 + pack 10

<details><summary>misses</summary>

- m001 [dev] 'Guys the 434 lecturer says we meet at 2 instead ': fyi (0.50) want ['move']
- m003 [dev] 'COSC 428 will be held in SRP 101 today': confirm (0.30) want ['venue']
- m013 [dev] "Tomorrow's 435 class will be in the new lab": noise (0.50) want ['venue']
- m014 [dev] 'Prayer meeting tonight at 7 in the chapel': fyi (0.50) want ['event']
- m019 [dev] 'The 1pm 434 class is now at 3pm': fyi (0.50) want ['move']
- m032 [heldout] '428 lec imesongezwa hadi saa nane': cancel (0.30) want ['move']
- m037 [heldout] 'Meeting ya group 7 kesho 11am library': fyi (0.50) want ['event']
- m042 [heldout] '451 practical starts at 8 today not 7': confirm (0.30) want ['move']
- m050 [heldout] 'The 464 lecturer will come at 5 instead of 4': fyi (0.50) want ['move']
- m053 [heldout] 'Hey Brian, lend me 200 till Friday?': task (0.50) want ['ask']
- m070 [heldout] 'Lecturer says 428 starts 11 today': confirm (0.30) want ['move']
- m072 [dev] 'Prison Visit this Saturday 17th. Transport is KS': fyi (0.50) want ['event']
- m073 [dev] 'Wasee 435 imeshiftiwa hadi saa tisa leo': cancel (0.30) want ['move']
- m074 [dev] 'Hakuna 464 kesho, mwalimu ako safari': fyi (0.50) want ['cancel']
- m080 [dev] '472 iko ama?': confirm (0.50) want ['ask', 'fyi']

</details>

### ollama_chat/qwen3:4b-instruct-2507-q4_K_M (extraction) — 2026-10-26 23:18

| split | n | kind | fields | abstain | wrong_confident | p50_s | p95_s |
|---|---|---|---|---|---|---|---|
| dev | 30 | 25/30 | 48/52 | 1/30 | 1/30 | 1.54 | 11.93 |
| heldout | 40 | 34/40 | 67/75 | 10/40 | 1/40 | 1.66 | 2.73 |
| all | 70 | 59/70 | 115/127 | 11/70 | 2/70 | 1.64 | 2.75 |

bake-off 2026-10-27, same params

<details><summary>misses</summary>

- m001 [dev] 'Guys the 434 lecturer says we meet at 2 instead ': fyi (0.50) want ['move']
- m003 [dev] 'COSC 428 will be held in SRP 101 today': confirm (0.30) want ['venue']
- m013 [dev] "Tomorrow's 435 class will be in the new lab": noise (0.50) want ['venue']
- m014 [dev] 'Prayer meeting tonight at 7 in the chapel': fyi (0.50) want ['event']
- m019 [dev] 'The 1pm 434 class is now at 3pm': fyi (0.50) want ['move']
- m032 [heldout] '428 lec imesongezwa hadi saa nane': cancel (0.30) want ['move']
- m037 [heldout] 'Meeting ya group 7 kesho 11am library': fyi (0.50) want ['event']
- m042 [heldout] '451 practical starts at 8 today not 7': confirm (0.30) want ['move']
- m050 [heldout] 'The 464 lecturer will come at 5 instead of 4': fyi (0.50) want ['move']
- m053 [heldout] 'Hey Brian, lend me 200 till Friday?': task (0.50) want ['ask']
- m070 [heldout] 'Lecturer says 428 starts 11 today': confirm (0.30) want ['move']

</details>

### ollama_chat/qwen3.5:4b (extraction) — 2026-10-26 23:26

| split | n | kind | fields | abstain | wrong_confident | p50_s | p95_s |
|---|---|---|---|---|---|---|---|
| dev | 30 | 23/30 | 48/52 | 1/30 | 2/30 | 2.98 | 4.05 |
| heldout | 40 | 30/40 | 67/75 | 7/40 | 3/40 | 2.87 | 3.4 |
| all | 70 | 53/70 | 115/127 | 8/70 | 5/70 | 2.9 | 3.63 |

bake-off 2026-10-27, same params

<details><summary>misses</summary>

- m001 [dev] 'Guys the 434 lecturer says we meet at 2 instead ': fyi (0.50) want ['move']
- m011 [dev] 'No 464 lecture this week, he is at a conference': fyi (0.50) want ['cancel']
- m013 [dev] "Tomorrow's 435 class will be in the new lab": fyi (0.50) want ['venue']
- m014 [dev] 'Prayer meeting tonight at 7 in the chapel': fyi (0.50) want ['event']
- m016 [dev] 'Fees deadline is next Monday': noise (0.50) want ['fyi', 'task']
- m019 [dev] 'The 1pm 434 class is now at 3pm': fyi (0.50) want ['move']
- m025 [dev] 'Brian umekula? Nipigie ukipata time': task (0.50) want ['ask']
- m032 [heldout] '428 lec imesongezwa hadi saa nane': cancel (0.30) want ['move']
- m033 [heldout] '435 tutakuwa SGT 2 leo badala ya BSL303': fyi (0.50) want ['venue']
- m037 [heldout] 'Meeting ya group 7 kesho 11am library': fyi (0.50) want ['event']
- m042 [heldout] '451 practical starts at 8 today not 7': fyi (0.50) want ['move']
- m047 [heldout] 'Brian are you coming for practice later?': task (0.50) want ['ask']
- m050 [heldout] 'The 464 lecturer will come at 5 instead of 4': cancel (0.30) want ['move']
- m053 [heldout] 'Hey Brian, lend me 200 till Friday?': task (0.50) want ['ask']
- m060 [heldout] 'Brian nimekutumia pesa ya fare': noise (0.50) want ['fyi', 'ask']
- m061 [heldout] 'Tumekutana leo 2pm library for the project': task (0.30) want ['event']
- m070 [heldout] 'Lecturer says 428 starts 11 today': confirm (0.30) want ['move']

</details>

### ollama_chat/qwen3:4b (extraction) — 2026-10-26 23:30

| split | n | kind | fields | abstain | wrong_confident | p50_s | p95_s |
|---|---|---|---|---|---|---|---|
| dev | 30 | 27/30 | 45/52 | 2/30 | 0/30 | 2.18 | 3.65 |
| heldout | 40 | 32/40 | 66/75 | 9/40 | 2/40 | 2.65 | 3.97 |
| all | 70 | 59/70 | 111/127 | 11/70 | 2/70 | 2.43 | 3.91 |

bake-off 2026-10-27, same params

<details><summary>misses</summary>

- m002 [dev] '472 imeahirishwa hadi wiki ijayo': fyi (0.50) want ['cancel']
- m003 [dev] 'COSC 428 will be held in SRP 101 today': confirm (0.30) want ['venue']
- m019 [dev] 'The 1pm 434 class is now at 3pm': fyi (0.50) want ['move']
- m032 [heldout] '428 lec imesongezwa hadi saa nane': cancel (0.30) want ['move']
- m033 [heldout] '435 tutakuwa SGT 2 leo badala ya BSL303': fyi (0.50) want ['venue']
- m042 [heldout] '451 practical starts at 8 today not 7': confirm (0.30) want ['move']
- m044 [heldout] '472 tomorrow will be in BSR 302': fyi (0.50) want ['venue']
- m053 [heldout] 'Hey Brian, lend me 200 till Friday?': task (0.50) want ['ask']
- m060 [heldout] 'Brian nimekutumia pesa ya fare': task (0.50) want ['fyi', 'ask']
- m062 [heldout] 'The 472 class has been pushed to 9am': fyi (0.50) want ['move']
- m070 [heldout] 'Lecturer says 428 starts 11 today': confirm (0.30) want ['move']

</details>

### ollama_chat/gemma3:4b (extraction) — 2026-10-27 01:15

| split | n | kind | fields | abstain | wrong_confident | p50_s | p95_s |
|---|---|---|---|---|---|---|---|
| dev | 30 | 21/30 | 48/52 | 1/30 | 0/30 | 2.61 | 3.87 |
| heldout | 40 | 30/40 | 67/75 | 5/40 | 1/40 | 2.7 | 3.28 |
| all | 70 | 51/70 | 115/127 | 6/70 | 1/70 | 2.64 | 3.29 |

bake-off 2026-10-27, same params

<details><summary>misses</summary>

- m001 [dev] 'Guys the 434 lecturer says we meet at 2 instead ': fyi (0.50) want ['move']
- m003 [dev] 'COSC 428 will be held in SRP 101 today': confirm (0.30) want ['venue']
- m006 [dev] 'Uko wapi bro?': fyi (0.50) want ['ask']
- m014 [dev] 'Prayer meeting tonight at 7 in the chapel': fyi (0.50) want ['event']
- m018 [dev] 'Are you coming for the match today?': fyi (0.50) want ['ask']
- m019 [dev] 'The 1pm 434 class is now at 3pm': fyi (0.50) want ['move']
- m023 [dev] 'Buy 2 get 1 free at Naivas this weekend': fyi (0.50) want ['noise']
- m025 [dev] 'Brian umekula? Nipigie ukipata time': fyi (0.50) want ['ask']
- m029 [dev] 'Get 1GB for 20 bob dial *544#': fyi (0.50) want ['noise']
- m033 [heldout] '435 tutakuwa SGT 2 leo badala ya BSL303': fyi (0.50) want ['venue']
- m037 [heldout] 'Meeting ya group 7 kesho 11am library': fyi (0.50) want ['event']
- m039 [heldout] 'Mbuya umefika?': fyi (0.50) want ['ask']
- m042 [heldout] '451 practical starts at 8 today not 7': confirm (0.30) want ['move']
- m047 [heldout] 'Brian are you coming for practice later?': fyi (0.50) want ['ask']
- m050 [heldout] 'The 464 lecturer will come at 5 instead of 4': fyi (0.50) want ['move']
- m052 [heldout] 'Get 50% off pizza this weekend only!': fyi (0.50) want ['noise']
- m053 [heldout] 'Hey Brian, lend me 200 till Friday?': fyi (0.50) want ['ask']
- m069 [heldout] '434 will be online today, link on Teams': confirm (0.50) want ['venue', 'fyi']
- m070 [heldout] 'Lecturer says 428 starts 11 today': confirm (0.30) want ['move']

</details>

### ollama_chat/phi4-mini (extraction) — 2026-10-27 01:22

| split | n | kind | fields | abstain | wrong_confident | p50_s | p95_s |
|---|---|---|---|---|---|---|---|
| dev | 30 | 26/30 | 49/52 | 0/30 | 0/30 | 1.16 | 140.08 |
| heldout | 40 | 28/40 | 69/75 | 5/40 | 3/40 | 1.4 | 1.96 |
| all | 70 | 54/70 | 118/127 | 5/70 | 3/70 | 1.17 | 1.96 |

bake-off 2026-10-27, same params

<details><summary>misses</summary>

- m001 [dev] 'Guys the 434 lecturer says we meet at 2 instead ': fyi (0.50) want ['move']
- m014 [dev] 'Prayer meeting tonight at 7 in the chapel': fyi (0.50) want ['event']
- m017 [dev] 'Brian check the repo and fix the login bug': fyi (0.50) want ['task']
- m019 [dev] 'The 1pm 434 class is now at 3pm': fyi (0.50) want ['move']
- m033 [heldout] '435 tutakuwa SGT 2 leo badala ya BSL303': fyi (0.50) want ['venue']
- m036 [heldout] 'Brian tuma ile code ya backend kwa group before ': fyi (0.50) want ['task']
- m037 [heldout] 'Meeting ya group 7 kesho 11am library': fyi (0.50) want ['event']
- m042 [heldout] '451 practical starts at 8 today not 7': fyi (0.50) want ['move']
- m045 [heldout] 'GDG study jam Thursday 4pm room SRP 101': noise (0.50) want ['event']
- m049 [heldout] 'Data science kickoff tonight 8:30pm on Google Me': fyi (0.50) want ['event']
- m050 [heldout] 'The 464 lecturer will come at 5 instead of 4': fyi (0.50) want ['move']
- m053 [heldout] 'Hey Brian, lend me 200 till Friday?': noise (0.50) want ['ask']
- m062 [heldout] 'The 472 class has been pushed to 9am': cancel (0.30) want ['move']
- m063 [heldout] 'CU Sunday service 10am at the main hall': fyi (0.50) want ['event']
- m069 [heldout] '434 will be online today, link on Teams': noise (0.50) want ['venue', 'fyi']
- m070 [heldout] 'Lecturer says 428 starts 11 today': cancel (0.30) want ['move']

</details>
