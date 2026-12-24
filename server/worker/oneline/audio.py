import asyncio
import io
import tempfile
import wave
from pathlib import Path

SAMPLE_RATE = 24_000
SAMPLE_WIDTH = 2
MAX_RECORDING_SECONDS = 20
# MediaRecorder may add a fraction of a second of AAC encoder padding.
MAX_INPUT_PCM_BYTES = int((MAX_RECORDING_SECONDS + 0.2) * SAMPLE_RATE * SAMPLE_WIDTH)
MAX_REPLY_PCM_BYTES = MAX_RECORDING_SECONDS * SAMPLE_RATE * SAMPLE_WIDTH


class InvalidAudio(Exception):
    pass


async def decode_recording(recording: bytes) -> bytes:
    # MediaRecorder's MP4 file may have its index at the end and require seeking.
    with tempfile.TemporaryDirectory(prefix="oneline-") as directory:
        source = Path(directory) / "recording.m4a"
        source.write_bytes(recording)
        process = await asyncio.create_subprocess_exec(
            "ffmpeg",
            "-nostdin", "-v", "error", "-protocol_whitelist", "file,pipe",
            "-f", "mov", "-i", str(source),
            "-map", "0:a:0", "-t", str(MAX_RECORDING_SECONDS + 0.3),
            "-ac", "1", "-ar", str(SAMPLE_RATE), "-f", "s16le", "pipe:1",
            stdout=asyncio.subprocess.PIPE,
            stderr=asyncio.subprocess.DEVNULL,
        )
        try:
            pcm, _ = await process.communicate()
        except asyncio.CancelledError:
            if process.returncode is None:
                try:
                    process.kill()
                except ProcessLookupError:
                    pass
            await process.communicate()
            raise

    min_bytes = SAMPLE_RATE * SAMPLE_WIDTH // 10
    if process.returncode or len(pcm) < min_bytes or len(pcm) % SAMPLE_WIDTH:
        raise InvalidAudio("invalid_recording")
    if len(pcm) > MAX_INPUT_PCM_BYTES:
        raise InvalidAudio("recording_too_long")
    return pcm


def as_wav(pcm: bytes) -> bytes:
    buffer = io.BytesIO()
    with wave.open(buffer, "wb") as output:
        output.setnchannels(1)
        output.setsampwidth(SAMPLE_WIDTH)
        output.setframerate(SAMPLE_RATE)
        output.writeframes(pcm)
    return buffer.getvalue()
