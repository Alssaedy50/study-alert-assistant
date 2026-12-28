import asyncio
import time
from typing import Dict, List, Optional, Tuple
from telethon import TelegramClient, events
from telethon.errors import FloodWaitError, SessionPasswordNeededError
from telethon.sessions import StringSession
from telethon.tl.types import Channel

from ai_analyzer import analyze_message_with_gemini
from models import (
    get_config,
    get_last_scanned_msg_id,
    get_monitored_channel_ids,
    save_event,
    set_config,
    set_last_scanned_msg_id,
)

MAX_MEDIA_BYTES = 20 * 1024 * 1024  # 20 MB
SUPPORTED_MIMES = {
    "application/pdf",
    "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
    "image/jpeg",
    "image/png",
    "image/webp",
    "image/bmp",
    "text/plain",
}


async def _extract_message_media(msg) -> Tuple[Optional[bytes], Optional[str], Optional[str]]:
    if getattr(msg, "photo", None):
        data = await msg.download_media(file=bytes)
        await asyncio.sleep(0.25)
        if data and len(data) <= MAX_MEDIA_BYTES:
            return data, "image/jpeg", "photo.jpg"
    doc = getattr(msg, "document", None)
    if doc:
        mime = getattr(doc, "mime_type", None) or ""
        size = getattr(doc, "size", 0) or 0
        if mime in SUPPORTED_MIMES and 0 < size <= MAX_MEDIA_BYTES:
            file_name = None
            for attr in getattr(doc, "attributes", []) or []:
                if hasattr(attr, "file_name"):
                    file_name = attr.file_name
                    break
            data = await msg.download_media(file=bytes)
            await asyncio.sleep(0.25)
            if data:
                return data, mime, file_name
    return None, None, None


class TelegramMonitorService:
    def __init__(self) -> None:
        self._client: Optional[TelegramClient] = None
        self._phone_code_hashes: Dict[str, str] = {}
        self._listener_started = False

    def get_safety_status(self) -> dict:
        cooldown_until = float(get_config("telegram_cooldown_until", "0") or 0)
        remaining = max(0, int(cooldown_until - time.time()))
        return {
            "read_only": True,
            "flood_wait_seconds": remaining,
            "status": "cooldown" if remaining > 0 else "protected",
        }

    async def get_client(self) -> TelegramClient:
        api_id_str = get_config("telegram_api_id")
        api_hash = get_config("telegram_api_hash")
        if not api_id_str or not api_hash:
            raise ValueError("يرجى إدخال Telegram API ID و API Hash أولاً.")

        api_id = int(api_id_str)
        if self._client is None:
            saved_session = get_config("telegram_session_string", "") or ""
            self._client = TelegramClient(
                StringSession(saved_session),
                api_id,
                api_hash,
                device_model="StudyAlert Reader",
                system_version="Android Cloud",
                app_version="2.1",
                lang_code="ar",
                flood_sleep_threshold=30,
            )

        if not self._client.is_connected():
            await self._client.connect()
        return self._client

    def _persist_session(self) -> None:
        if self._client is not None:
            session_str = self._client.session.save()
            if session_str:
                set_config("telegram_session_string", session_str)

    async def reset_client(self) -> None:
        if self._client is not None:
            self._persist_session()
            await self._client.disconnect()
            self._client = None
            self._listener_started = False

    async def is_authorized(self) -> bool:
        try:
            api_id_str = get_config("telegram_api_id")
            api_hash = get_config("telegram_api_hash")
            if not api_id_str or not api_hash:
                return False
            client = await self.get_client()
            return await client.is_user_authorized()
        except Exception:
            return False

    async def send_code(self, phone: str) -> dict:
        client = await self.get_client()
        if await client.is_user_authorized():
            self._persist_session()
            await self.start_realtime_listener()
            return {"status": "already_authorized"}

        sent = await client.send_code_request(phone)
        self._phone_code_hashes[phone] = sent.phone_code_hash
        self._persist_session()
        return {"status": "code_sent", "phone": phone}

    async def verify_code(
        self, phone: str, code: str, password: Optional[str] = None
    ) -> dict:
        client = await self.get_client()
        phone_code_hash = self._phone_code_hashes.get(phone)

        try:
            if phone_code_hash:
                await client.sign_in(
                    phone=phone, code=code, phone_code_hash=phone_code_hash
                )
            else:
                await client.sign_in(phone=phone, code=code)
        except SessionPasswordNeededError:
            if not password:
                return {"status": "2fa_required"}
            await client.sign_in(password=password)

        self._persist_session()
        await self.start_realtime_listener()
        return {"status": "authorized"}

    async def list_subscribed_channels(self) -> List[dict]:
        client = await self.get_client()
        if not await client.is_user_authorized():
            raise PermissionError("الحساب غير مسجل الدخول في تليجرام.")

        monitored_ids = set(get_monitored_channel_ids())
        channels: List[dict] = []
        async for dialog in client.iter_dialogs():
            entity = dialog.entity
            if isinstance(entity, Channel) and (entity.broadcast or entity.megagroup):
                channels.append(
                    {
                        "id": dialog.id,
                        "title": dialog.title or "قناة بدون اسم",
                        "username": getattr(entity, "username", None),
                        "is_private": not bool(getattr(entity, "username", None)),
                        "is_monitored": dialog.id in monitored_ids,
                    }
                )
        return channels

    async def start_realtime_listener(self) -> None:
        client = await self.get_client()
        if self._listener_started:
            return

        @client.on(events.NewMessage())
        async def _on_new_message(event: events.NewMessage.Event) -> None:
            monitored = set(get_monitored_channel_ids())
            if event.chat_id not in monitored:
                return
            gemini_key = get_config("gemini_api_key", "") or ""
            groq_key = get_config("groq_api_key", "") or ""
            openrouter_key = get_config("openrouter_api_key", "") or ""
            if not (gemini_key or groq_key or openrouter_key):
                return

            text = event.raw_text or ""
            media_bytes, mime_type, file_name = await _extract_message_media(event.message)
            if not text.strip() and not media_bytes:
                return

            chat = await event.get_chat()
            title = getattr(chat, "title", "قناة دراسية")
            msg_date = event.message.date.isoformat() if event.message.date else None

            try:
                parsed_events = await asyncio.to_thread(
                    analyze_message_with_gemini,
                    gemini_key,
                    event.chat_id,
                    title,
                    event.message.id,
                    text,
                    msg_date,
                    media_bytes,
                    mime_type,
                    file_name,
                    groq_key,
                    openrouter_key,
                )
                for ev in parsed_events:
                    save_event(ev)
                set_last_scanned_msg_id(event.chat_id, event.message.id)
            except Exception as exc:
                print(f"[AI Listener Error] {exc}")

        self._listener_started = True

    async def sync_recent_messages(
        self, limit_per_channel: int = 8, force: bool = False
    ) -> dict:
        cooldown_until = float(get_config("telegram_cooldown_until", "0") or 0)
        now_ts = time.time()
        if now_ts < cooldown_until:
            wait_sec = int(cooldown_until - now_ts)
            return {
                "processed": 0,
                "extracted": 0,
                "errors": 1,
                "last_error": f"تهدئة تلقائية لحماية حساب تليجرام ({wait_sec} ثانية متبقية)",
            }

        client = await self.get_client()
        if not await client.is_user_authorized():
            raise PermissionError("الحساب غير مسجل الدخول.")

        gemini_key = get_config("gemini_api_key", "") or ""
        groq_key = get_config("groq_api_key", "") or ""
        openrouter_key = get_config("openrouter_api_key", "") or ""
        if not (gemini_key or groq_key or openrouter_key):
            raise ValueError("يرجى إدخال مفتاح Gemini أو Groq أو OpenRouter أولاً.")

        monitored_ids = get_monitored_channel_ids()
        if not monitored_ids:
            return {"processed": 0, "extracted": 0, "errors": 0, "last_error": None}

        safe_limit = min(max(int(limit_per_channel), 1), 10)
        tasks_input = []
        max_seen_map: Dict[int, int] = {}
        last_seen_map: Dict[int, int] = {}
        error_count = 0
        last_error: Optional[str] = None

        for idx_ch, channel_id in enumerate(monitored_ids):
            try:
                if idx_ch > 0:
                    await asyncio.sleep(0.35)
                entity = await client.get_entity(channel_id)
                title = getattr(entity, "title", "قناة دراسية")
                last_seen = 0 if force else get_last_scanned_msg_id(channel_id)
                last_seen_map[channel_id] = last_seen
                max_seen = last_seen

                async for msg in client.iter_messages(entity, limit=safe_limit):
                    if not force and msg.id <= last_seen:
                        continue
                    text = msg.raw_text or ""
                    media_bytes, mime_type, file_name = await _extract_message_media(msg)
                    if msg.id > max_seen:
                        max_seen = msg.id
                    if not text.strip() and not media_bytes:
                        continue
                    msg_date = msg.date.isoformat() if msg.date else None
                    tasks_input.append(
                        (
                            channel_id,
                            title,
                            msg.id,
                            text,
                            msg_date,
                            media_bytes,
                            mime_type,
                            file_name,
                        )
                    )
                max_seen_map[channel_id] = max_seen
            except FloodWaitError as fw:
                wait_s = int(getattr(fw, "seconds", 60)) + 5
                set_config("telegram_cooldown_until", str(time.time() + wait_s))
                error_count += 1
                last_error = f"تم إيقاف الفحص مؤقتاً {wait_s}ث لحماية حساب تليجرام (FloodWait)"
                print(f"[Telegram FloodWait Guard] Sleeping off for {wait_s}s")
                break
            except Exception as exc:
                error_count += 1
                last_error = str(exc)
                print(f"[Sync Channel Error channel={channel_id}] {exc}")

        sem = asyncio.Semaphore(4)
        extracted_count = 0
        processed = len(tasks_input)

        async def _analyze_one(item):
            nonlocal extracted_count, error_count, last_error
            cid, title, mid, txt, mdate, mbytes, mtype, fname = item
            async with sem:
                try:
                    parsed_events = await asyncio.to_thread(
                        analyze_message_with_gemini,
                        gemini_key,
                        cid,
                        title,
                        mid,
                        txt,
                        mdate,
                        mbytes,
                        mtype,
                        fname,
                        groq_key,
                        openrouter_key,
                    )
                    for ev in parsed_events:
                        save_event(ev)
                        extracted_count += 1
                except Exception as msg_exc:
                    error_count += 1
                    last_error = str(msg_exc)
                    print(f"[AI Msg Error channel={cid} msg={mid}] {msg_exc}")

        if tasks_input:
            await asyncio.gather(*(_analyze_one(it) for it in tasks_input))

        if error_count == 0:
            for cid, max_id in max_seen_map.items():
                if max_id > last_seen_map.get(cid, 0):
                    set_last_scanned_msg_id(cid, max_id)
            if processed > 0:
                set_config("last_ai_status", "ok")
        elif last_error:
            set_config("last_ai_status", f"error: {last_error[:180]}")

        return {
            "processed": processed,
            "extracted": extracted_count,
            "errors": error_count,
            "last_error": last_error,
        }


telegram_service = TelegramMonitorService()
