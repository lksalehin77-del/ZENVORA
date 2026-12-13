"""ZENVORA backend - Phase 1: secure OpenAI chat (streaming), health check, static PWA."""
import asyncio
import json
import logging
import os
import time
from collections import defaultdict, deque
from pathlib import Path
from typing import Literal

import httpx
from fastapi import FastAPI, Request
from fastapi.responses import JSONResponse, StreamingResponse
from fastapi.staticfiles import StaticFiles
from pydantic import BaseModel, Field

logging.basicConfig(level=logging.INFO)
log = logging.getLogger("zenvora")

OPENAI_URL = "https://api.openai.com/v1/chat/completions"
FRONTEND_DIR = Path(__file__).resolve().parent.parent / "frontend"

SYSTEM_PROMPT = (
    "You are ZENVORA, a smart, friendly personal AI assistant. "
    "Reply in the same language the user writes in: Bangla, Banglish (Bangla in English letters) or English. "
    "Be clear and concise. Never claim to control the phone or do things you cannot do."
)

app = FastAPI(title="ZENVORA", version="0.1.0")


def get_key() -> str:
    return os.getenv("OPENAI_API_KEY", "").strip()


def get_model() -> str:
    return os.getenv("OPENAI_MODEL", "gpt-4o-mini").strip()


class Message(BaseModel):
    role: Literal["user", "assistant"]
    content: str = Field(min_length=1, max_length=4000)


class ChatRequest(BaseModel):
    messages: list[Message] = Field(min_length=1, max_length=30)


# ---- simple in-memory rate limit: 20 requests / minute / IP ----
_hits: dict[str, deque] = defaultdict(deque)
LIMIT, WINDOW = 20, 60


def rate_limited(ip: str) -> bool:
    now = time.time()
    q = _hits[ip]
    while q and now - q[0] > WINDOW:
        q.popleft()
    if len(q) >= LIMIT:
        return True
    q.append(now)
    return False


def client_ip(request: Request) -> str:
    fwd = request.headers.get("x-forwarded-for")
    if fwd:
        return fwd.split(",")[0].strip()
    return request.client.host if request.client else "unknown"


def sse(obj: dict) -> str:
    return f"data: {json.dumps(obj, ensure_ascii=False)}\n\n"


def friendly_error(status: int) -> str:
    if status == 401:
        return "AI key is invalid or missing on the server. Check OPENAI_API_KEY."
    if status == 429:
        return "AI quota or rate limit reached. Check your OpenAI billing, or try again soon."
    if status == 404:
        return "The selected AI model was not found. Check OPENAI_MODEL."
    return "The AI service had a problem. Please try again."


@app.get("/health")
async def health():
    return {"status": "ok", "time": int(time.time())}


@app.get("/api/status")
async def status():
    return {"ok": True, "key_configured": bool(get_key()), "model": get_model()}


@app.post("/api/chat")
async def chat(req: ChatRequest, request: Request):
    if rate_limited(client_ip(request)):
        return JSONResponse({"error": "Too many requests. Wait a minute and try again."}, status_code=429)
    if not get_key():
        return JSONResponse({"error": "Server has no OPENAI_API_KEY set."}, status_code=503)

    payload = {
        "model": get_model(),
        "stream": True,
        "messages": [{"role": "system", "content": SYSTEM_PROMPT}] + [m.model_dump() for m in req.messages],
    }
    headers = {"Authorization": f"Bearer {get_key()}", "Content-Type": "application/json"}

    async def gen():
        try:
            async with httpx.AsyncClient(timeout=httpx.Timeout(60.0, connect=15.0)) as client:
                for attempt in range(3):
                    try:
                        async with client.stream("POST", OPENAI_URL, headers=headers, json=payload) as r:
                            if r.status_code in (429, 500, 502, 503) and attempt < 2:
                                await asyncio.sleep(1.5 * (attempt + 1))
                                continue
                            if r.status_code != 200:
                                body = (await r.aread()).decode("utf-8", "ignore")[:300]
                                log.warning("OpenAI error %s: %s", r.status_code, body)
                                yield sse({"error": friendly_error(r.status_code)})
                                return
                            async for line in r.aiter_lines():
                                if not line.startswith("data: "):
                                    continue
                                data = line[6:]
                                if data == "[DONE]":
                                    break
                                try:
                                    delta = json.loads(data)["choices"][0]["delta"].get("content")
                                except (KeyError, IndexError, json.JSONDecodeError):
                                    continue
                                if delta:
                                    yield sse({"t": delta})
                            yield sse({"done": True})
                            return
                    except (httpx.ConnectError, httpx.ReadTimeout, httpx.ConnectTimeout):
                        if attempt == 2:
                            raise
                        await asyncio.sleep(1.5 * (attempt + 1))
        except Exception:  # never leak internals
            log.exception("chat failed")
            yield sse({"error": "Could not reach the AI service. Please try again."})

    return StreamingResponse(gen(), media_type="text/event-stream", headers={"Cache-Control": "no-cache", "X-Accel-Buffering": "no"})


# Static PWA must be mounted last so API routes win.
if FRONTEND_DIR.exists():
    app.mount("/", StaticFiles(directory=str(FRONTEND_DIR), html=True), name="frontend")
