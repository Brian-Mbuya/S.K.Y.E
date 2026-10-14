# The P4 reading his days

Appended by `python -m evals.reflection run`. Metrics: `README.md` beside this file.

### ollama_chat/qwen3:4b-instruct-2507-q4_K_M — 2026-10-14 17:30

| days | runs | failed | sentences_kept | empty_summary | block_as_stay | guesses_kept | wrong_day | plain_answer | restraint | consistent | p50_s | p95_s |
|---|---|---|---|---|---|---|---|---|---|---|---|---|
| fixtures | 30 | 0/30 | 90/90 | 0/30 | 0/30 | 40/57 | 5/57 | 14/21 | 0/6 | 8/10 | 9.8 | 13.0 |
| real | 21 | 0/21 | 65/65 | 0/21 | 0/21 | 30/42 | 12/42 | – | – | 5/7 | 11.4 | 14.6 |
| all | 51 | 0/51 | 155/155 | 0/51 | 0/51 | 70/99 | 17/99 | 14/21 | 0/6 | 13/17 | 10.4 | 14.4 |

Cost: model 3.18 of 3.18 GB on the card; card peak 63.0 °C, 3802.0 MiB, 67.0 W (262 samples).

Same days and prompt for every model: blocks said as blocks, guesses only on this day's evidence and only where one thing fills most of the time. Real days are the phone's digests as sent before its own fixes (sleep inside home blocks, every open key listed).

<details><summary>what Python kept (fixtures)</summary>

- r01 (class day, Hillside after class, games at home in the evening): You were at Campus from 10:00 to 13:05, then at Hillside from 13:20 to 16:02. You were at home for 1 hour 35 minutes in the morning block, 3 hours 25 minutes in the evening block, and 2 hours 50 minutes in the late night block. You used social apps for 22 minutes in the morning, 41 minutes during study time at Hillside, and 18 minutes during social use at Hillside, plus 131 minutes of games and 64 minutes of social apps in the late night block. — band:classday|EVENING = Gaming; band:classday|LATE = Resting
- r02 (Saturday, up late, an afternoon of games): You were at the gym from 11:20 to 12:15. You were home for 1 hour 10 minutes in the weekend morning block (08:00–12:00), 4 hours 30 minutes in the weekend afternoon block (12:00–17:00), and 3 hours 50 minutes in the weekend evening block (17:00–21:00). You took 7,480 steps and slept 7 hours 35 minutes. — band:weekend|AFTERNOON = Gaming; band:weekend|MORNING = Resting
- r03 (thin day: a short afternoon at home with almost nothing on the phone): You were on campus from 09:10 to 12:40, then at the library from 14:30 to 18:50. You were home for 1 hour 15 minutes during the free-day afternoon block from 12:00 to 17:00. You slept 6 hours and took 8,030 steps. — band:free|AFTERNOON = Gaming
- r04 (an unnamed place, games there for most of it): You were at Kings from 13:10 to 14:40, spending 1 hour 30 minutes there. You were at Hillside from 16:53 to 18:21, spending 1 hour 28 minutes there. You were home for 3 hours 10 minutes during the class-day evening block from 17:00 to 21:00. — place:KINGS = Hanging out; band:classday|EVENING = Gaming
- r05 (a short stop at a market, phone in the pocket): You were at campus from 07:00 to 10:05, then at the market from 17:40 to 18:15. You were at home for 4 hours 20 minutes during the class-day afternoon block (12:00–17:00) and for 2 hours 55 minutes during the class-day late night block (21:00–24:00). You took 80 minutes of social apps and 40 minutes of other apps during the afternoon at home, and 45 minutes of social apps during the late night at home. — no guess
- r06 (football at the field: a high pulse for an hour and a half): You were at church from 10:00 to 13:05, then at the field from 16:00 to 17:35. You were home for 2 hours 30 minutes between 17:00 and 21:00. You had 60 minutes of social apps and 30 minutes of games on your phone during that time. — place:FIELD = Training; band:weekend|EVENING = Gaming
- r07 (late night of games before a class day): You were at campus from 13:00 to 16:00. You were home for 2 hours 30 minutes during the morning block (08:00–12:00), 3 hours 40 minutes during the evening block (17:00–21:00), and 2 hours 58 minutes during the late night block (21:00–24:00). You spent 162 minutes on games during the late night block. — band:classday|LATE = Gaming; band:classday|EVENING = Studying
- r08 (an evening in a campus hall with a club, two hours, little phone): You were at Campus from 10:00 to 16:00, on the phone with social apps for 30 minutes. You were at Bsr 302 from 19:00 to 21:05, using social apps for 9 minutes. You were at home for 2 hours 30 minutes between 21:00 and 24:00, with 50 minutes on social apps and 40 minutes on games. — no guess
- r09 (the old digest shape: every open question, a weekend day (a classday guess is the wrong day)): You were at the library from 10:30 to 14:00. You were home for 2 hours 30 minutes between 12:00 and 17:00, and for 2 hours 55 minutes between 21:00 and 24:00. You studied for 60 minutes and used social apps for 20 minutes during the library visit, and played games for 120 minutes and used social apps for 30 minutes during the weekend late night block. — band:weekend|AFTERNOON = Gaming
- r10 (a quiet free day mostly at home, no clear pattern): You were at home for 2 hours in the free-day morning block (08:00–12:00), and for 5 hours in the free-day afternoon block (12:00–17:00). You took 15 minutes of social apps and 10 minutes of other apps in the morning, and 25 minutes of social apps, 20 minutes of other apps, and 10 minutes of study apps in the afternoon. You walked 1,900 steps, rested with a pulse of 88, reached a peak of 99, and slept 8 hours. — band:free|MORNING = Gaming; band:free|AFTERNOON = Studying

</details>

### ollama_chat/qwen3:8b — 2026-10-14 17:43

| days | runs | failed | sentences_kept | empty_summary | block_as_stay | guesses_kept | wrong_day | plain_answer | restraint | consistent | p50_s | p95_s |
|---|---|---|---|---|---|---|---|---|---|---|---|---|
| fixtures | 30 | 0/30 | 74/74 | 0/30 | 0/30 | 37/57 | 6/57 | 15/21 | 3/6 | 8/10 | 13.4 | 48.6 |
| real | 21 | 0/21 | 46/58 | 0/21 | 0/21 | 12/42 | 16/42 | – | – | 4/7 | 12.9 | 19.4 |
| all | 51 | 0/51 | 120/132 | 0/51 | 0/51 | 49/99 | 22/99 | 15/21 | 3/6 | 12/17 | 13.4 | 18.8 |

Cost: model 5.57 of 5.57 GB on the card; card peak 63.0 °C, 7463.0 MiB, 68.47 W (361 samples).

Same days and prompt for every model: blocks said as blocks, guesses only on this day's evidence and only where one thing fills most of the time. Real days are the phone's digests as sent before its own fixes (sleep inside home blocks, every open key listed). qwen3:8b with think off.

<details><summary>what Python kept (fixtures)</summary>

- r01 (class day, Hillside after class, games at home in the evening): You were on campus from 10:00–13:05, then at Hillside from 13:20–16:02. You spent 1 h 35 min at home during the morning block, 3 h 25 min during the evening block, and 2 h 50 min during the late night block. — band:classday|EVENING = Gaming; band:classday|LATE = Resting
- r02 (Saturday, up late, an afternoon of games): You were at the gym from 11:20–12:15. You spent 1 h 10 min at home during the weekend morning block, 4 h 30 min during the afternoon, and 3 h 50 min during the evening. You sent 22 messages to S3R3NITY and 14 to Davis. — band:weekend|AFTERNOON = Gaming; band:weekend|EVENING = Resting
- r03 (thin day: a short afternoon at home with almost nothing on the phone): You were on campus from 09:10 to 12:40, then at the library until 18:50. You spent 1 hour 15 minutes at home during the free-day afternoon block. — no guess
- r04 (an unnamed place, games there for most of it): You were at Kings from 13:10–14:40, then at Hillside from 16:53–18:21. You were home for 3 h 10 min during the class-day evening block, mostly playing games and using social apps. — place:KINGS = Hanging out; band:classday|EVENING = Gaming
- r05 (a short stop at a market, phone in the pocket): You were on campus from 7:00–10:05, then at the market for 35 min. You spent 4h20m at home during the class-day afternoon block and 2h55m during the late night block. You sent 18 messages to EB1/CS/23 and 7 to Wazazi. — place:MARKET = Errands; band:classday|AFTERNOON = Studying
- r06 (football at the field: a high pulse for an hour and a half): You were at Church from 10:00–13:05, then at Field from 16:00–17:35. You were home for 2 h 30 min during the weekend evening block, using social apps and games. — place:FIELD = Training; band:weekend|EVENING = Gaming
- r07 (late night of games before a class day): You were on campus from 13:00–16:00. You were home for 2 h 30 min in the morning block, 3 h 40 min in the evening block, and 2 h 58 min in the late night block. You spent most of the late night block playing games. — no guess
- r08 (an evening in a campus hall with a club, two hours, little phone): You were on campus from 10:00–16:00, then at Bsr 302 from 19:00–21:05. You were home for 2 h 30 min during the class-day late night block, mostly using social apps and games. — no guess
- r09 (the old digest shape: every open question, a weekend day (a classday guess is the wrong day)): You were at the library from 10:30–14:00, using study apps for an hour and social apps for 20 minutes. In the weekend afternoon block, you were home for 2 h 30 min, mostly on social apps. In the weekend late night block, you were home for 2 h 55 min, playing games for 2 h and using social apps for 30 min. — no guess
- r10 (a quiet free day mostly at home, no clear pattern): You were home for 2 hours in the morning block and 5 hours in the afternoon block. You spent 15 min on social apps and 10 min on other apps in the morning, and 25 min on social apps, 20 min on other apps, and 10 min on study apps in the afternoon. — band:free|MORNING = It varies; band:free|AFTERNOON = It varies

</details>
