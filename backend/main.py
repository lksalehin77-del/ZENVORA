
import os
import logging
from pathlib import Path
from typing import List, Dict

import httpx
from dotenv import load_dotenv
from fastapi import FastAPI, HTTPException
from fastapi.responses import FileResponse
from fastapi.staticfiles import StaticFiles
from pydantic import BaseModel, Field

logging.basicConfig(level=logging.INFO)
logger = logging.getLogger("ZENVORA")

BASE = Path(__file__).resolve().parent
FRONTEND = BASE.parent / "frontend"

load_dotenv(BASE / ".env")

app = FastAPI(title="ZENVORA Phone Assistant")

app.mount(
    "/assets",
    StaticFiles(directory=FRONTEND / "assets"),
    name="assets"
)


class ChatRequest(BaseModel):
    messages: List[Dict[str, str]] = Field(
        min_length=1,
        max_length=30
    )


@app.get("/api/health")
async def health():
    return {
        "status": "ok",
        "app": os.getenv("APP_NAME", "ZENVORA")
    }


@app.post("/api/chat")
async def chat(body: ChatRequest):

    base_url = os.getenv(
        "AI_BASE_URL", "https://api.openai.com/v1"
    ).rstrip("/")

    api_key = os.getenv("AI_API_KEY", "").strip()
    model = os.getenv("AI_MODEL", "gpt-4o-mini").strip()

    if not api_key or api_key == "put_your_key_here":
        raise HTTPException(
            status_code=503,
            detail="AI API key is not configured."
        )

    if not base_url or not model:
        raise HTTPException(
            status_code=503,
            detail="AI configuration is incomplete."
        )

    safe_messages = []

    for item in body.messages:
        role = item.get("role")
        content = item.get("content")

        if role not in ("user", "assistant"):
            continue

        if isinstance(content, str) and content.strip():
            safe_messages.append({
                "role": role,
                "content": content[:8000]
            })

    if not safe_messages:
        raise HTTPException(
            status_code=400,
            detail="No valid messages."
        )

    payload = {
        "model": model,
        "messages": [
            {
                "role": "system",
                "content": (
                    "You are ZENVORA, a helpful personal assistant. "
                    "Reply in Bangla, Banglish or English according "
                    "to the user's language. Be clear and practical. "
                    "Never claim to control the phone unless an "
                    "authorized tool actually performed the action."
                )
            },
            *safe_messages
        ],
        "temperature": 0.7
    }

    try:
        async with httpx.AsyncClient(timeout=60) as client:
            response = await client.post(
                f"{base_url}/chat/completions",
                headers={
                    "Authorization": f"Bearer {api_key}",
                    "Content-Type": "application/json"
                },
                json=payload
            )

        if response.status_code >= 400:
            logger.error(
                "AI provider returned HTTP %s: %s",
                response.status_code,
                response.text[:1500]
            )

            raise HTTPException(
                status_code=502,
                detail="AI provider error. Check Render Logs."
            )

        data = response.json()

        answer = data["choices"][0]["message"]["content"]

        if not isinstance(answer, str):
            raise ValueError("AI response content is not text.")

        return {"reply": answer}

    except HTTPException:
        raise

    except httpx.TimeoutException:
        logger.exception("AI provider request timed out.")
        raise HTTPException(
            status_code=504,
            detail="AI provider timed out."
        )

    except httpx.RequestError:
        logger.exception("Could not connect to AI provider.")
        raise HTTPException(
            status_code=502,
            detail="Could not connect to AI provider."
        )

    except Exception:
        logger.exception("Unexpected AI response error.")
        raise HTTPException(
            status_code=502,
            detail="Unexpected AI response error."
        )


@app.get("/{full_path:path}")
async def frontend(full_path: str):

    candidate = FRONTEND / full_path

    if full_path and candidate.is_file():
        return FileResponse(candidate)

    return FileResponse(FRONTEND / "index.html")
