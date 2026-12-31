import asyncio
import time
from datetime import timedelta, timezone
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

_SKIP_MEDIA_KEYWORDS = (
    "تفريغ",
    "تفريغات",
    "ملزمة",
    "مذكرة",
    "ملخص",
    "سلايد",
    "سلايدات",
    "slide",
    "slides",
    "transcript",
    "handout",
    "notes",
    "تسجيل",
    "محاضرة صوتية",
)

_KEEP_MEDIA_KEYWORDS = (
    "جدول",
    "اختبار",
    "امتحان",
    "كويز",
    "تأجيل",
    "إلغاء",
    "الغاء",
    "تعديل",
    "تغيير",
    "مواعيد",
    "موعد",
    "تكليف",
    "مشروع",
    "تسليم",
    "عاجل",
    "هام",
    "مهم",
    "exam",
    "quiz",
    "schedule",
    "timetable",
    "deadline",
)

# Track consecutive failures per (channel_id, msg_id) so one bad file never stalls syncing forever
_MSG_FAIL_COUNTS: Dict[Tuple[int, int], int] = {}
_YEMEN_TZ = timezone(timedelta(hours=3))


def _format_msg_date_yemen(msg) -> Optional[str]:
    dt = getattr(msg, "date", None)
    if not dt:
        return None
    try:
        if dt.tzinfo is None:
            dt = dt.replace(tzinfo=timezone.utc)
        return dt.astimezone(_YEMEN_TZ).isoformat(timespec="seconds")
    except Exception:
        return dt.isoformat()


def _should_skip_document(file_name: Optional[str], caption: str) -> bool:
    combined = f"{file_name or ''} {caption or ''}".lower()
    has_skip = any(kw in combined for kw in _SKIP_MEDIA_KEYWORDS)
    has_keep = any(kw in combined for kw in _KEEP_MEDIA_KEYWORDS)
    return has_skip and not has_keep


async def _extract_message_media(msg) -> Tuple[Optional[bytes], Optional[str], Optional[str]]:
    caption = getattr(msg, "raw_text", "") or ""
    if getattr(msg, "photo", None):
        # Skip slide-revision photo dumps only if caption explicitly says slides without schedule keywords
        if _should_skip_document(None, caption):
            return None, None, None
        data = await msg.download_media(file=bytes)
        await asyncio.sleep(0.2)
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
            if _should_skip_document(file_name, caption):
                return None, None, file_name
            data = await msg.download_media(file=bytes)
            await asyncio.sleep(0.2)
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
                app_version="2.2",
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

            reply_context = None
            try:
                if event.message.is_reply:
                    rep = await event.message.get_reply_message()
                    if rep and (rep.raw_text or "").strip():
                        rep_date = _format_msg_date_yemen(rep) or ""
                        reply_context = f"[{rep_date[:16]}] {rep.raw_text.strip()[:500]}"
            except Exception:
                pass

            chat = await event.get_chat()
            title = getattr(chat, "title", "قناة دراسية")
            msg_date = _format_msg_date_yemen(event.message)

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
                    reply_context,
                    None,
                    "telegram",
                )
                for ev in parsed_events:
                    save_event(ev)
                prev_id = get_last_scanned_msg_id(event.chat_id)
                if event.message.id > prev_id:
                    set_last_scanned_msg_id(event.chat_id, event.message.id)
            except Exception as exc:
                print(f"[AI Listener Error] {exc}")

        self._listener_started = True

    async def sync_recent_messages(
        self, limit_per_channel: int = 20, force: bool = False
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

        safe_limit = min(max(int(limit_per_channel), 1), 30)
        tasks_input = []
        channel_max_seen: Dict[int, int] = {}
        channel_last_seen: Dict[int, int] = {}
        channel_fetch_ok: Dict[int, bool] = {}
        channel_msg_errors: Dict[int, int] = {}
        error_count = 0
        skipped_media = 0
        last_error: Optional[str] = None

        for idx_ch, channel_id in enumerate(monitored_ids):
            try:
                if idx_ch > 0:
                    await asyncio.sleep(0.35)
                entity = await client.get_entity(channel_id)
                title = getattr(entity, "title", "قناة دراسية")
                last_seen = 0 if force else get_last_scanned_msg_id(channel_id)
                channel_last_seen[channel_id] = last_seen
                max_seen = last_seen
                channel_msg_errors[channel_id] = 0

                # Fetch newest `safe_limit` messages, then reverse to oldest->newest for rich context building
                fetched = []
                async for msg in client.iter_messages(entity, limit=safe_limit):
                    fetched.append(msg)
                fetched.reverse()

                msg_text_by_id: Dict[int, str] = {}
                recent_buffer: List[str] = []

                for msg in fetched:
                    raw_txt = (msg.raw_text or "").strip()
                    mdate = _format_msg_date_yemen(msg)
                    if raw_txt:
                        msg_text_by_id[msg.id] = f"[{(mdate or '')[:16]}] {raw_txt[:450]}"

                    # Build context before checking skip so earlier messages still provide context
                    reply_context = None
                    reply_to_id = getattr(msg, "reply_to_msg_id", None)
                    if reply_to_id:
                        if reply_to_id in msg_text_by_id:
                            reply_context = msg_text_by_id[reply_to_id]
                        elif force or msg.id > last_seen:
                            try:
                                rep = await msg.get_reply_message()
                                if rep and (rep.raw_text or "").strip():
                                    rep_d = _format_msg_date_yemen(rep) or ""
                                    reply_context = f"[{rep_d[:16]}] {rep.raw_text.strip()[:450]}"
                                    msg_text_by_id[rep.id] = reply_context
                            except Exception:
                                pass

                    recent_ctx = "\n".join(recent_buffer[-3:]) if recent_buffer else None

                    if msg.id > max_seen:
                        max_seen = msg.id

                    if force or msg.id > last_seen:
                        media_bytes, mime_type, file_name = await _extract_message_media(msg)
                        if not media_bytes and file_name and _should_skip_document(file_name, raw_txt):
                            skipped_media += 1
                        if raw_txt or media_bytes:
                            tasks_input.append(
                                (
                                    channel_id,
                                    title,
                                    msg.id,
                                    raw_txt,
                                    mdate,
                                    media_bytes,
                                    mime_type,
                                    file_name,
                                    reply_context,
                                    recent_ctx,
                                )
                            )

                    if raw_txt:
                        recent_buffer.append(f"[{(mdate or '')[:16]}] {raw_txt[:220]}")

                channel_max_seen[channel_id] = max_seen
                channel_fetch_ok[channel_id] = True
            except FloodWaitError as fw:
                wait_s = int(getattr(fw, "seconds", 60)) + 5
                set_config("telegram_cooldown_until", str(time.time() + wait_s))
                error_count += 1
                last_error = f"تم إيقاف الفحص مؤقتاً {wait_s}ث لحماية حساب تليجرام (FloodWait)"
                print(f"[Telegram FloodWait Guard] Sleeping off for {wait_s}s")
                break
            except Exception as exc:
                channel_fetch_ok[channel_id] = False
                error_count += 1
                last_error = str(exc)
                print(f"[Sync Channel Error channel={channel_id}] {exc}")

        sem = asyncio.Semaphore(4)
        extracted_count = 0
        processed = len(tasks_input)

        async def _analyze_one(item):
            nonlocal extracted_count, error_count, last_error
            cid, title, mid, txt, mdate, mbytes, mtype, fname, reply_ctx, recent_ctx = item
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
                        reply_ctx,
                        recent_ctx,
                        "telegram",
                    )
                    for ev in parsed_events:
                        save_event(ev)
                        extracted_count += 1
                    _MSG_FAIL_COUNTS.pop((cid, mid), None)
                except Exception as msg_exc:
                    fail_key = (cid, mid)
                    attempts = _MSG_FAIL_COUNTS.get(fail_key, 0) + 1
                    _MSG_FAIL_COUNTS[fail_key] = attempts
                    error_count += 1
                    last_error = str(msg_exc)
                    # Only block channel cursor for first 2 retries on a failing message
                    if attempts < 2:
                        channel_msg_errors[cid] = channel_msg_errors.get(cid, 0) + 1
                    print(f"[AI Msg Error channel={cid} msg={mid} attempt={attempts}] {msg_exc}")

        if tasks_input:
            await asyncio.gather(*(_analyze_one(it) for it in tasks_input))

        # Advance cursor PER CHANNEL independently so one failing message/channel never blocks others
        for cid, fetch_ok in channel_fetch_ok.items():
            if not fetch_ok:
                continue
            if channel_msg_errors.get(cid, 0) == 0:
                max_id = channel_max_seen.get(cid, 0)
                if max_id > channel_last_seen.get(cid, 0):
                    set_last_scanned_msg_id(cid, max_id)

        if error_count == 0:
            if processed > 0:
                set_config("last_ai_status", "ok")
        elif last_error:
            set_config("last_ai_status", f"error: {last_error[:180]}")

        return {
            "processed": processed,
            "extracted": extracted_count,
            "skipped_noise_media": skipped_media,
            "errors": error_count,
            "last_error": last_error,
        }


telegram_service = TelegramMonitorService()
