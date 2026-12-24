"""OneLine Standalone single-device issuer. Run one worker behind HTTPS."""
import asyncio
import hmac
import os
import time
from collections import deque
from contextlib import asynccontextmanager

import httpx
from fastapi import Depends, FastAPI, HTTPException, Request
from fastapi.responses import JSONResponse

MODEL = "gpt-realtime-2.1"
ENDPOINT = "https://api.openai.com/v1/realtime/client_secrets"


def credential(name: str) -> str:
    value = os.environ.get(name, "")
    if len(value) < 24 or not all(33 <= ord(c) <= 126 for c in value):
        raise RuntimeError(f"Missing or invalid {name}")
    return value


@asynccontextmanager
async def lifespan(app: FastAPI):
    key = credential("OPENAI_API_KEY")
    token = credential("ONELINE_DEVICE_TOKEN")
    if not key.startswith("sk-") or token.startswith(("sk-", "ek_")):
        raise RuntimeError("Use distinct OpenAI key and device token")
    app.state.authorization = f"Bearer {token}".encode()
    app.state.requests = deque()
    async with httpx.AsyncClient(
        headers={"Authorization": f"Bearer {key}"}, timeout=8, trust_env=False
    ) as client:
        app.state.client = client
        yield


app = FastAPI(lifespan=lifespan, docs_url=None, redoc_url=None, openapi_url=None)


async def authorize(request: Request):
    if not hmac.compare_digest(request.headers.get("authorization", "").encode(), app.state.authorization):
        raise HTTPException(401, "device_token_invalid")
    now = time.monotonic()
    requests = app.state.requests
    while requests and now - requests[0] >= 60:
        requests.popleft()
    if len(requests) >= 10:
        raise HTTPException(429, "rate_limited", headers={"Retry-After": "60"})
    requests.append(now)


@app.post("/oneline/v1/secret", dependencies=[Depends(authorize)])
async def issue():
    try:
        async with asyncio.timeout(10):
            response = await app.state.client.post(ENDPOINT, json={
                "expires_after": {"anchor": "created_at", "seconds": 600},
                "session": {"type": "realtime", "model": MODEL},
            })
        response.raise_for_status()
        data = response.json()
        secret, expires = data["value"], data["expires_at"]
        if not isinstance(secret, str) or not secret.startswith("ek_") or not secret.isprintable():
            raise ValueError
        if not isinstance(expires, int) or expires <= time.time() + 60:
            raise ValueError
    except (TimeoutError, httpx.TimeoutException):
        raise HTTPException(504, "issuer_timeout") from None
    except (httpx.HTTPError, ValueError, KeyError, TypeError):
        raise HTTPException(502, "issuer_error") from None
    return JSONResponse(
        {"code": 0, "data": {"secret_key": secret, "expires_at": expires, "model": MODEL}},
        headers={"Cache-Control": "no-store"},
    )
