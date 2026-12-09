import json
import secrets
import tempfile
import unittest
from pathlib import Path
from unittest import mock

from aiohttp import ClientSession, ClientTimeout
from aiohttp.test_utils import make_mocked_request

import gateway.resume_capability as resume


class FakeMessages:
    def __init__(self):
        self.rows = []
        self.ids = set()

    def has_platform_message_id(self, session_id, platform_message_id):
        return platform_message_id in self.ids

    def append(self, session_id, message):
        if message.platform_message_id in self.ids:
            raise AssertionError("duplicate transcript row")
        self.ids.add(message.platform_message_id)
        self.rows.append(message)


class FakeStore:
    def __init__(self):
        self.messages = FakeMessages()


class FakeAdapter:
    def __init__(self, store, body):
        self.store = store
        self.body = body

    async def _read_json_body(self, request):
        return self.body, None

    async def _get_existing_session_or_404(self, session_id):
        return None, None

    async def _ensure_store_async(self):
        return self.store

    def _store_beside(self, db):
        return self.store


def post(session_id="session-1"):
    return make_mocked_request("POST", "/internal", match_info={"session_id": session_id})


class ResumeCapabilityTest(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.state = mock.patch.object(
            resume, "_STATE_PATH", Path(self.directory.name) / "resume.json")
        self.state.start()

    def tearDown(self):
        self.state.stop()
        self.directory.cleanup()

    def context(self, checksum="checksum-1", resume_id="resume-1", messages=None):
        return {
            "contractVersion": 1,
            "resumeId": resume_id,
            "lineageId": "conversation-1",
            "idempotencyKey": "sync-" + checksum,
            "checksum": checksum,
            "cursor": 7,
            "messages": messages if messages is not None else [
                {"sequence": 1, "sourceMessageId": "message-1", "senderType": "CONTACT",
                 "role": "user", "content": "Quero falar com uma pessoa"},
                {"sequence": 2, "sourceMessageId": "message-2", "senderType": "HUMAN",
                 "role": "assistant", "content": "A arquiteta assumiu a conversa"},
            ],
        }

    async def test_sync_is_idempotent_and_decide_waits(self):
        store = FakeStore()
        response = await resume.context_sync(FakeAdapter(store, self.context()), post())
        self.assertEqual(response.status, 200)
        receipt = json.loads(response.text)
        self.assertEqual(receipt["coveredThroughSequence"], 2)
        self.assertEqual(len(store.messages.rows), 2)

        repeated = await resume.context_sync(FakeAdapter(store, self.context()), post())
        self.assertEqual(json.loads(repeated.text)["checksum"], "checksum-1")
        self.assertEqual(len(store.messages.rows), 2)

        command = {"contractVersion": 1, "resumeId": "resume-1",
                   "idempotencyKey": "decide-1", "contextReceipt": receipt}
        decision = await resume.resume_decide(FakeAdapter(store, command), post())
        self.assertEqual(decision.status, 200)
        body = json.loads(decision.text)
        self.assertEqual(body["action"], "WAIT")
        self.assertEqual(body["nextStep"], "NONE")
        self.assertIsNone(body["message"])

    async def test_message_without_source_id_is_deduplicated(self):
        store = FakeStore()
        messages = [{"sequence": 5, "senderType": "HUMAN", "role": "assistant",
                     "content": "Mensagem sem id de origem"}]
        await resume.context_sync(
            FakeAdapter(store, self.context("checksum-a", "resume-2", messages)), post())
        await resume.context_sync(
            FakeAdapter(store, self.context("checksum-b", "resume-2", messages)), post())
        self.assertEqual(len(store.messages.rows), 1)

    async def test_decide_requires_the_synchronized_context(self):
        response = await resume.resume_decide(
            FakeAdapter(FakeStore(), {"contractVersion": 1, "resumeId": "unknown",
                                      "idempotencyKey": "decide", "contextReceipt": {}}), post())
        self.assertEqual(response.status, 400)


class ResumeRoutesTest(unittest.IsolatedAsyncioTestCase):
    async def test_runtime_exposes_both_resume_routes(self):
        from gateway.config import PlatformConfig
        from gateway.platforms.api_server import APIServerAdapter

        key = secrets.token_hex(32)
        port = 18642
        home = self.enterContext(tempfile.TemporaryDirectory())
        self.enterContext(mock.patch.dict("os.environ", {"HERMES_HOME": home}))
        adapter = APIServerAdapter(PlatformConfig(extra={
            "host": "127.0.0.1", "port": port, "key": key,
        }))
        self.addAsyncCleanup(adapter.disconnect)
        self.assertTrue(await adapter.connect())
        base = f"http://127.0.0.1:{port}/api/internal/v1/sessions/probe"
        async with ClientSession(timeout=ClientTimeout(total=5)) as session:
            for route in ("context-sync", "resume-decide"):
                with self.subTest(route=route):
                    async with session.post(f"{base}/{route}", json={}) as response:
                        self.assertEqual(response.status, 401)
                    async with session.post(
                        f"{base}/{route}", json={},
                        headers={"Authorization": f"Bearer {key}"},
                    ) as response:
                        self.assertEqual(response.status, 400)
