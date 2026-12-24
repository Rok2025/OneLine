import asyncio
import base64
import hmac
import logging
import os
import re
import sqlite3
import stat
import time
from collections.abc import AsyncIterator
from pathlib import Path

from fastapi import Depends, FastAPI, HTTPException, Request, Response
from pydantic import BaseModel
from python_multipart.exceptions import MultipartParseError
from starlette.datastructures import UploadFile
from starlette.formparsers import MultiPartException, MultiPartParser
from starlette.requests import ClientDisconnect

from .audio import InvalidAudio, decode_recording
from .history import save_practice
from .realtime import ConfigurationError, RealtimeError, recommend

MAX_UPLOAD_BYTES = 2 * 1024 * 1024
MAX_REQUEST_BYTES = MAX_UPLOAD_BYTES + 16 * 1024
PRACTICE_TIMEOUT_SECONDS = 30
log = logging.getLogger("uvicorn.error")
app = FastAPI(title="OneLineServer", docs_url=None, redoc_url=None, openapi_url=None)
practice_lock = asyncio.Lock()


def load_device_token() -> str | None:
    configured = os.environ.get("ONELINE_DEVICE_TOKEN_FILE")
    path = Path(configured).expanduser() if configured else Path.home() / ".config/oneline/device-token"
    try:
        info = path.lstat()
    except FileNotFoundError:
        if configured:
            raise RuntimeError("OneLine device-token file was not found") from None
        return None
    if not stat.S_ISREG(info.st_mode) or info.st_mode & 0o077:
        raise RuntimeError("OneLine device-token file must be private")
    token = path.read_text(encoding="utf-8").strip()
    if len(token) < 24 or any(not 33 <= ord(character) <= 126 for character in token):
        raise RuntimeError("Invalid OneLine device-token file")
    return token


device_token = load_device_token()


class PracticeResult(BaseModel):
    request_id: str
    original_text: str
    recommended_text: str
    audio_wav_base64: str


class UploadTooLarge(MultiPartException):
    pass


def fail(status: int, code: str) -> HTTPException:
    return HTTPException(status_code=status, detail={"code": code})


async def authorize_device(request: Request):
    if device_token is not None and not hmac.compare_digest(
        request.headers.get("authorization", "").encode(), f"Bearer {device_token}".encode()
    ):
        raise fail(401, "device_token_invalid")


async def bounded_body(request: Request) -> AsyncIterator[bytes]:
    received = 0
    try:
        async for chunk in request.stream():
            received += len(chunk)
            if received > MAX_REQUEST_BYTES:
                raise UploadTooLarge("Request exceeds limit")
            yield chunk
    except ClientDisconnect as exc:
        raise MultiPartException("Client disconnected") from exc


async def read_practice(request: Request) -> tuple[str, bytes]:
    content_type = request.headers.get("content-type", "").split(";", 1)[0].strip()
    if content_type.lower() != "multipart/form-data":
        raise fail(415, "invalid_upload")

    parser = MultiPartParser(
        request.headers, bounded_body(request), max_files=1, max_fields=1, max_part_size=1024
    )
    try:
        form = await parser.parse()
    except UploadTooLarge as exc:
        raise fail(413, "upload_too_large") from exc
    except (MultiPartException, MultipartParseError) as exc:
        raise fail(400, "invalid_upload") from exc
    try:
        request_id = form.get("request_id")
        if not isinstance(request_id, str) or not re.fullmatch(r"[A-Za-z0-9_-]{1,64}", request_id):
            raise fail(400, "invalid_request_id")
        upload = form.get("audio")
        if not isinstance(upload, UploadFile):
            raise fail(400, "missing_audio")
        recording = await upload.read(MAX_UPLOAD_BYTES + 1)
        if len(recording) > MAX_UPLOAD_BYTES:
            raise fail(413, "upload_too_large")
        if not recording:
            raise fail(422, "invalid_recording")
        return request_id, recording
    finally:
        await form.close()


def service_state() -> str:
    return "processing" if practice_lock.locked() else "idle"


@app.get("/")
async def status() -> dict[str, str]:
    return {"service": "OneLineServer", "status": "ok", "state": service_state()}


@app.get("/healthz")
async def health(response: Response) -> dict[str, str]:
    response.headers["X-OneLine-Server"] = "OneLineServer"
    response.headers["X-OneLine-State"] = service_state()
    return {"status": "ok"}


@app.get("/v1/practice/{request_id}/receipt", dependencies=[Depends(authorize_device)])
async def practice_receipt(request_id: str) -> Response:
    received = getattr(app.state, "received_request_id", None) == request_id
    return Response(status_code=204, headers={
        "Cache-Control": "no-store", "X-Recording-Received": str(received).lower(),
    })


@app.post("/v1/practice", response_model=PracticeResult, dependencies=[Depends(authorize_device)])
async def practice(request: Request) -> PracticeResult:
    if practice_lock.locked():
        raise fail(409, "server_busy")
    async with practice_lock:
        request_id = "-"
        start = time.monotonic()
        try:
            async with asyncio.timeout(PRACTICE_TIMEOUT_SECONDS):
                request_id, recording = await read_practice(request)
                pcm = await decode_recording(recording)
                app.state.received_request_id = request_id
                converted = time.monotonic()
                result = await recommend(pcm)
        except TimeoutError as exc:
            log.warning("practice request=%s error=timeout", request_id)
            raise fail(504, "processing_timeout") from exc
        except InvalidAudio as exc:
            log.info("practice request=%s error=%s", request_id, exc)
            raise fail(422, str(exc)) from exc
        except ConfigurationError as exc:
            log.warning("practice request=%s error=%s", request_id, exc)
            raise fail(503, "server_configuration") from exc
        except FileNotFoundError as exc:
            log.warning("practice request=%s error=ffmpeg_unavailable", request_id)
            raise fail(503, "server_configuration") from exc
        except RealtimeError as exc:
            log.warning("practice request=%s error=%s", request_id, exc)
            raise fail(502, str(exc)) from exc
        finally:
            app.state.received_request_id = None

        try:
            await asyncio.to_thread(save_practice, request_id, result.original_text, result.recommended_text)
        except (OSError, sqlite3.Error) as exc:
            log.error("practice request=%s history_write_failed=%s", request_id, type(exc).__name__)
        log.info(
            "practice request=%s upload_and_decode=%.3fs realtime=%.3fs",
            request_id, converted - start, time.monotonic() - converted,
        )
        return PracticeResult(
            request_id=request_id,
            original_text=result.original_text,
            recommended_text=result.recommended_text,
            audio_wav_base64=base64.b64encode(result.audio_wav).decode("ascii"),
        )
