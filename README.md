# ZENVORA (Phase 1)

Personal AI assistant PWA: streaming chat (Bangla / Banglish / English), voice input, spoken replies, installable on Android.

## Run locally
    pip install -r requirements.txt
    export OPENAI_API_KEY=sk-...        # Windows: set OPENAI_API_KEY=sk-...
    uvicorn backend.main:app --reload
Open http://localhost:8000

## Deploy on Render
1. Push this repo to GitHub.
2. Render -> your service -> Settings: Build `pip install -r requirements.txt`, Start `uvicorn backend.main:app --host 0.0.0.0 --port $PORT`, Health check path `/health`.
3. Environment tab: add `OPENAI_API_KEY` (and optionally `OPENAI_MODEL`, default `gpt-4o-mini`).
4. Save -> Manual Deploy -> Deploy latest commit.

## Install on Android
Open the site in Chrome -> menu -> Install app.

## Tests
    pytest

## Done in Phase 1
Chat with streaming + retry, key kept on server, rate limit, input validation, health check, PWA, voice in/out, stop button, local chat history.
## Pending
Memory, phone control (needs Kotlin wrapper), vision, weather/news/search, reminders, settings page, data export, themes.
