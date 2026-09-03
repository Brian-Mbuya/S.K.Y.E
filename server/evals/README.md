# Evals

Regression checks for behaviour that unit tests can't pin down — starting with
**tool selection** (does the model reach for the right tool?).

## Status

`promptfooconfig.yaml` is a **starter scaffold** (10 cases). It has not been run
in this repo yet — it calls the real Gemini API, so it needs a key and costs a
little money, and is therefore **kept out of the push CI** to keep that green and
free.

## Run it

```bash
GEMINI_API_KEY=your-key npx --yes promptfoo@latest eval -c server/evals/promptfooconfig.yaml
npx --yes promptfoo@latest view    # open the results UI
```

Expect to tune the assertions against real output the first time — treat the
numbers as a baseline, not a pass/fail gate, until they're calibrated.

## CI

`.github/workflows/evals.yml` runs this **on demand only** (`workflow_dispatch`)
and needs a `GEMINI_API_KEY` repository secret. It never runs on push.
