"""PEE-103 internal resume capability for the Hermes runtime.

The Urbana Connect backend keeps the canonical transcript. When the architect
returns a conversation, it sends the human period of that transcript here so
the active Hermes session can answer the next customer message with the same
context. The context write never calls the model and never produces customer
output.

Two internal endpoints are exposed by ``gateway/platforms/api_server.py``:

* ``POST /api/internal/v1/sessions/{id}/context-sync`` appends the messages that
  are not in the session yet and returns a receipt.
* ``POST /api/internal/v1/sessions/{id}/resume-decide`` returns the resume
  decision. This conservative version always answers ``WAIT``: the conversation
  returns to the Urba, and the next message is answered with the synchronized
  context instead of a proactive message.

The endpoints use the same bearer API key and route middleware as the rest of
the internal API.
"""

from __future__ import annotations

import asyncio
import hashlib
import json
import os
import tempfile
import threading
import time
from pathlib import Path
from typing import Any, Mapping

from aiohttp import web

from persistence.conversation.messages import NewMessage

CONTRACT_VERSION = 1
_ALLOWED_ROLES = frozenset({"user", "assistant", "system"})
_MAX_MESSAGES = 5000
_STATE_PATH = Path(os.environ.get("HERMES_RESUME_STATE_PATH", "/opt/data/resume_sync.json"))
_LOCK = threading.Lock()


def _text(payload: Mapping[str, Any], field: str) -> str | None:
    value = payload.get(field)
    if not isinstance(value, str) or not value.strip():
        return None
    return value.strip()


def _bad(message: str) -> web.Response:
    return web.json_response({"error": message}, status=400)


def _load_state() -> dict[str, Any]:
    try:
        data = json.loads(_STATE_PATH.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return {}
    return data if isinstance(data, dict) else {}


def _write_state(state: Mapping[str, Any]) -> None:
    _STATE_PATH.parent.mkdir(parents=True, exist_ok=True)
    handle = tempfile.NamedTemporaryFile(
        "w", encoding="utf-8", dir=str(_STATE_PATH.parent), delete=False)
    try:
        json.dump(state, handle, ensure_ascii=False)
        handle.flush()
        os.fsync(handle.fileno())
        handle.close()
        os.replace(handle.name, _STATE_PATH)
    finally:
        if not handle.closed:
            handle.close()


def _role(message: Mapping[str, Any]) -> str:
    role = message.get("role")
    if isinstance(role, str) and role in _ALLOWED_ROLES:
        return role
    sender = message.get("senderType")
    if sender == "CONTACT":
        return "user"
    if sender == "SYSTEM":
        return "system"
    return "assistant"


def _message_id(message: Mapping[str, Any], resume_id: str) -> str:
    source_id = _text(message, "sourceMessageId")
    if source_id:
        return source_id
    sequence = message.get("sequence")
    if isinstance(sequence, int):
        return "resume:" + resume_id + ":" + str(sequence)
    content = message.get("content")
    digest = hashlib.sha256(
        (content if isinstance(content, str) else "").encode("utf-8")).hexdigest()[:16]
    return "resume:" + resume_id + ":sha256:" + digest


def _messages(payload: Mapping[str, Any]) -> list[Mapping[str, Any]] | None:
    raw = payload.get("messages")
    if not isinstance(raw, list) or len(raw) > _MAX_MESSAGES:
        return None
    return [item for item in raw if isinstance(item, dict)]


async def context_sync(adapter: Any, request: web.Request) -> web.Response:
    body, error = await adapter._read_json_body(request)
    if error:
        return error
    if body.get("contractVersion") != CONTRACT_VERSION:
        return _bad("unsupported resume contract version")
    resume_id = _text(body, "resumeId")
    lineage_id = _text(body, "lineageId")
    idempotency_key = _text(body, "idempotencyKey")
    checksum = _text(body, "checksum")
    messages = _messages(body)
    if not all((resume_id, lineage_id, idempotency_key, checksum)) or messages is None:
        return _bad("resume context is incomplete")
    session_id = request.match_info["session_id"]
    _, missing = await adapter._get_existing_session_or_404(session_id)
    if missing:
        return missing
    store = adapter._store_beside(await adapter._ensure_store_async())
    if store is None:
        return web.json_response({"error": "session store unavailable"}, status=503)

    key = session_id + "|" + resume_id
    with _LOCK:
        previous = _load_state().get(key)
    if previous and previous.get("checksum") == checksum:
        return web.json_response(previous)

    appended = 0
    for message in messages:
        content = message.get("content")
        if not isinstance(content, str) or not content.strip():
            continue
        message_id = _message_id(message, resume_id)
        if await asyncio.to_thread(
                store.messages.has_platform_message_id, session_id, message_id):
            continue
        row = NewMessage(role=_role(message), content=content, timestamp=time.time(),
                         platform_message_id=message_id)
        await asyncio.to_thread(store.messages.append, session_id, row)
        appended += 1

    receipt = {
        "resumeId": resume_id,
        "lineageId": lineage_id,
        "effectiveSessionId": session_id,
        "checksum": checksum,
        "cursor": int(body.get("cursor") or 0),
        "coveredThroughSequence": len(messages),
        "appendedMessages": appended,
    }
    with _LOCK:
        state = _load_state()
        state[key] = receipt
        _write_state(state)
    return web.json_response(receipt)


async def resume_decide(adapter: Any, request: web.Request) -> web.Response:
    body, error = await adapter._read_json_body(request)
    if error:
        return error
    if body.get("contractVersion") != CONTRACT_VERSION:
        return _bad("unsupported resume contract version")
    resume_id = _text(body, "resumeId")
    idempotency_key = _text(body, "idempotencyKey")
    receipt = body.get("contextReceipt")
    if not resume_id or not idempotency_key or not isinstance(receipt, dict):
        return _bad("resume command is incomplete")
    session_id = request.match_info["session_id"]
    _, missing = await adapter._get_existing_session_or_404(session_id)
    if missing:
        return missing
    with _LOCK:
        synchronized = _load_state().get(session_id + "|" + resume_id)
    if synchronized is None:
        return _bad("resume context was not synchronized")
    if receipt.get("checksum") != synchronized.get("checksum"):
        return _bad("resume context receipt does not match")
    return web.json_response({
        "resumeId": resume_id,
        "effectiveSessionId": session_id,
        "action": "WAIT",
        "nextStep": "NONE",
        "message": None,
        "evidenceMessageIds": [],
        "reasonCode": "NO_PENDING_STEP",
        "confidence": 0.0,
    })
