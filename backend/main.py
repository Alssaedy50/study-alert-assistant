import asyncio
import base64
import time
from contextlib import asynccontextmanager
from pathlib import Path
from fastapi import FastAPI, HTTPException
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import FileResponse, Response

from ai_analyzer import analyze_message_with_gemini
from models import (
    AnalyzeFilePayload,
    AnalyzeTextPayload,
    ChannelSelectionPayload,
    CodeVerifyPayload,
    ConfigPayload,
    DoneTogglePayload,
    ManualEventPayload,
    PhoneLoginPayload,
    UpdateEventPayload,
    cleanup_noise_events,
    create_manual_event,
    delete_event,
    get_config,
    get_monitored_channel_ids,
    init_db,
    list_events,
    save_event,
    save_monitored_channels,
    set_config,
    update_event,
    yemen_now,
)
from telegram_service import telegram_service

STATIC_DIR = Path(__file__).parent / "static"


@asynccontextmanager
async def lifespan(app: FastAPI):
    init_db()
    if await telegram_service.is_authorized():
        await telegram_service.start_realtime_listener()
    yield
    await telegram_service.reset_client()


app = FastAPI(title="StudyAlert API", version="2.2.0", lifespan=lifespan)

app.add_middleware(
    CORSMiddleware,
    allow_origins=["*"],
    allow_methods=["*"],
    allow_headers=["*"],
)


@app.get("/")
async def serve_web_app():
    index_file = STATIC_DIR / "index.html"
    if not index_file.exists():
        return {"status": "StudyAlert API is running"}
    return FileResponse(index_file)


@app.api_route("/download/app-release.apk", methods=["GET", "HEAD"])
async def download_apk():
    apk_file = STATIC_DIR / "app-release.apk"
    if not apk_file.exists():
        raise HTTPException(status_code=404, detail="ملف APK غير متوفر حالياً")
    return FileResponse(
        apk_file,
        media_type="application/vnd.android.package-archive",
        filename="StudyAlert-release.apk",
    )


def _ai_keys():
    return (
        (get_config("gemini_api_key", "") or "").strip(),
        (get_config("groq_api_key", "") or "").strip(),
        (get_config("openrouter_api_key", "") or "").strip(),
    )


@app.get("/api/health")
async def health():
    authorized = await telegram_service.is_authorized()
    g_key, gr_key, or_key = _ai_keys()
    has_ai = bool(g_key or gr_key or or_key)
    has_mtproto = bool(get_config("telegram_api_id") and get_config("telegram_api_hash"))
    monitored_count = len(get_monitored_channel_ids())
    return {
        "status": "ok",
        "version": "2.2.0",
        "has_keys": has_ai and has_mtproto,
        "has_gemini": has_ai,
        "has_mtproto": has_mtproto,
        "telegram_authorized": authorized,
        "monitored_count": monitored_count,
        "ai_status": get_config("last_ai_status", "ready"),
        "ai_provider": get_config("last_ai_provider", "Gemini" if g_key else ("Groq" if gr_key else "OpenRouter")),
        "ai_model": get_config("last_ai_model", "gemini-4-neon" if g_key else ""),
        "telegram_safety": telegram_service.get_safety_status(),
    }


@app.post("/api/config")
async def save_config(payload: ConfigPayload):
    old_id = get_config("telegram_api_id")
    old_hash = get_config("telegram_api_hash")
    new_id = str(payload.telegram_api_id)
    new_hash = payload.telegram_api_hash.strip()

    set_config("telegram_api_id", new_id)
    set_config("telegram_api_hash", new_hash)
    if payload.gemini_api_key.strip():
        set_config("gemini_api_key", payload.gemini_api_key.strip())
    if payload.groq_api_key.strip():
        set_config("groq_api_key", payload.groq_api_key.strip())
    if payload.openrouter_api_key.strip():
        set_config("openrouter_api_key", payload.openrouter_api_key.strip())

    if old_id != new_id or old_hash != new_hash:
        await telegram_service.reset_client()
    return {"status": "saved"}


@app.post("/api/auth/send-code")
async def auth_send_code(payload: PhoneLoginPayload):
    try:
        return await telegram_service.send_code(payload.phone.strip())
    except Exception as exc:
        raise HTTPException(status_code=400, detail=str(exc))


@app.post("/api/auth/verify")
async def auth_verify(payload: CodeVerifyPayload):
    try:
        return await telegram_service.verify_code(
            phone=payload.phone.strip(),
            code=payload.code.strip(),
            password=payload.password,
        )
    except Exception as exc:
        raise HTTPException(status_code=400, detail=str(exc))


@app.get("/api/channels")
async def get_channels():
    try:
        return {"channels": await telegram_service.list_subscribed_channels()}
    except Exception as exc:
        raise HTTPException(status_code=400, detail=str(exc))


@app.post("/api/channels/select")
async def select_channels(payload: ChannelSelectionPayload):
    try:
        all_channels = await telegram_service.list_subscribed_channels()
        selected_set = set(payload.channel_ids)
        chosen = [c for c in all_channels if c["id"] in selected_set]
        save_monitored_channels(chosen)
        await telegram_service.start_realtime_listener()
        return {"status": "updated", "count": len(chosen)}
    except Exception as exc:
        raise HTTPException(status_code=400, detail=str(exc))


@app.post("/api/analyze-text")
async def analyze_text_direct(payload: AnalyzeTextPayload):
    g_key, gr_key, or_key = _ai_keys()
    gemini_key = (payload.gemini_api_key or "").strip() or g_key
    if not (gemini_key or gr_key or or_key):
        raise HTTPException(status_code=400, detail="يرجى إدخال مفتاح ذكاء اصطناعي أولاً")
    try:
        now_iso = yemen_now().isoformat(timespec="seconds")
        parsed_list = await asyncio.to_thread(
            analyze_message_with_gemini,
            gemini_key,
            0,
            payload.channel_title.strip() or "تحليل مباشر",
            int(time.time() * 1000),
            payload.text,
            now_iso,
            None,
            None,
            None,
            gr_key,
            or_key,
            None,
            None,
            "upload",
        )
        if not parsed_list:
            return {"extracted": False, "count": 0, "events": []}
        saved_events = []
        for ev in parsed_list:
            ev.id = save_event(ev)
            saved_events.append(ev.model_dump())
        return {"extracted": True, "count": len(saved_events), "events": saved_events}
    except Exception as exc:
        raise HTTPException(status_code=400, detail=str(exc))


@app.post("/api/analyze-file")
async def analyze_file_direct(payload: AnalyzeFilePayload):
    g_key, gr_key, or_key = _ai_keys()
    gemini_key = (payload.gemini_api_key or "").strip() or g_key
    if not (gemini_key or gr_key or or_key):
        raise HTTPException(status_code=400, detail="يرجى إدخال مفتاح ذكاء اصطناعي أولاً")
    file_bytes = None
    if payload.file_base64:
        try:
            b64_data = payload.file_base64.split(",", 1)[-1]
            file_bytes = base64.b64decode(b64_data)
        except Exception:
            raise HTTPException(status_code=400, detail="صيغة الملف غير صالحة")
    try:
        now_iso = yemen_now().isoformat(timespec="seconds")
        parsed_list = await asyncio.to_thread(
            analyze_message_with_gemini,
            gemini_key,
            0,
            payload.channel_title.strip() or "ملف / صورة",
            int(time.time() * 1000),
            payload.text,
            now_iso,
            file_bytes,
            payload.mime_type,
            payload.file_name,
            gr_key,
            or_key,
            None,
            None,
            "upload",
        )
        if not parsed_list:
            return {"extracted": False, "count": 0, "events": []}
        saved_events = []
        for ev in parsed_list:
            ev.id = save_event(ev)
            saved_events.append(ev.model_dump())
        return {"extracted": True, "count": len(saved_events), "events": saved_events}
    except Exception as exc:
        raise HTTPException(status_code=400, detail=str(exc))


_LAST_AUTO_SYNC = 0.0
_LAST_MANUAL_SYNC = 0.0
_AUTO_SYNC_TASK: asyncio.Task | None = None


async def _run_background_auto_sync() -> None:
    try:
        g_key, gr_key, or_key = _ai_keys()
        if (g_key or gr_key or or_key) and await telegram_service.is_authorized():
            await telegram_service.sync_recent_messages(limit_per_channel=15, force=False)
    except Exception as exc:
        print(f"[Auto-Sync on Events Error] {exc}")


@app.post("/api/sync")
async def sync_messages(limit: int = 20, force: bool = False):
    global _LAST_MANUAL_SYNC
    g_key, gr_key, or_key = _ai_keys()
    if not (g_key or gr_key or or_key):
        raise HTTPException(status_code=400, detail="يرجى إدخال مفتاح Gemini أو Groq أو OpenRouter أولاً")
    if not await telegram_service.is_authorized():
        raise HTTPException(status_code=400, detail="يرجى تسجيل الدخول بحساب تليجرام أولاً")

    now = time.time()
    if force and now - _LAST_MANUAL_SYNC < 25:
        force = False
    _LAST_MANUAL_SYNC = now

    res = await telegram_service.sync_recent_messages(limit_per_channel=limit, force=force)
    if res.get("extracted", 0) == 0 and res.get("errors", 0) > 0 and res.get("last_error"):
        raise HTTPException(
            status_code=400,
            detail=f"تعذر التحليل بالذكاء الاصطناعي: {res['last_error']}",
        )
    return res


@app.get("/api/events")
async def get_events(limit: int = 100, include_noise: bool = False):
    global _LAST_AUTO_SYNC, _AUTO_SYNC_TASK
    now = time.time()
    if now - _LAST_AUTO_SYNC > 300 and (_AUTO_SYNC_TASK is None or _AUTO_SYNC_TASK.done()):
        _LAST_AUTO_SYNC = now
        _AUTO_SYNC_TASK = asyncio.create_task(_run_background_auto_sync())
    return {"events": [e.model_dump() for e in list_events(limit=limit, include_noise=include_noise)]}


@app.post("/api/events")
async def add_manual_event(payload: ManualEventPayload):
    if not payload.title.strip():
        raise HTTPException(status_code=400, detail="يرجى كتابة عنوان الموعد")
    ev = create_manual_event(payload)
    return {"status": "created", "event": ev.model_dump()}


@app.put("/api/events/{event_id}")
async def edit_event(event_id: int, payload: UpdateEventPayload):
    updates = payload.model_dump(exclude_unset=True)
    updated = update_event(event_id, updates)
    if updated is None:
        raise HTTPException(status_code=404, detail="الموعد غير موجود")
    return {"status": "updated", "event": updated.model_dump()}


@app.patch("/api/events/{event_id}/done")
async def toggle_done(event_id: int, payload: DoneTogglePayload):
    updated = update_event(event_id, {"is_done": payload.is_done})
    if updated is None:
        raise HTTPException(status_code=404, detail="الموعد غير موجود")
    return {"status": "updated", "event": updated.model_dump()}


@app.post("/api/events/cleanup-noise")
async def cleanup_noise():
    removed = cleanup_noise_events()
    return {"status": "cleaned", "removed": removed}


@app.delete("/api/events/{event_id}")
async def remove_event(event_id: int):
    delete_event(event_id)
    return {"status": "deleted"}


def _ics_escape(val: str) -> str:
    return (val or "").replace("\\", "\\\\").replace("\n", "\\n").replace(",", "\\,").replace(";", "\\;")


@app.get("/api/events/export.ics")
async def export_ics():
    events = list_events(limit=200)
    lines = [
        "BEGIN:VCALENDAR",
        "VERSION:2.0",
        "PRODID:-//StudyAlertAssistant//AR",
        "CALSCALE:GREGORIAN",
    ]
    for ev in events:
        if not ev.date or ev.is_done:
            continue
        date_compact = ev.date.replace("-", "")
        start_compact = (ev.start_time or "08:00").replace(":", "") + "00"
        end_compact = (ev.end_time or "09:00").replace(":", "") + "00"
        lines.extend(
            [
                "BEGIN:VEVENT",
                f"UID:study-{ev.id}-{ev.message_id}@studyalert",
                f"DTSTART:{date_compact}T{start_compact}",
                f"DTEND:{date_compact}T{end_compact}",
                f"SUMMARY:{_ics_escape(f'{ev.title} ({ev.course})')}",
                f"LOCATION:{_ics_escape(ev.location_or_link or '')}",
                f"DESCRIPTION:{_ics_escape(ev.notes)}",
                "END:VEVENT",
            ]
        )
    lines.append("END:VCALENDAR")
    return Response(
        content="\r\n".join(lines),
        media_type="text/calendar",
        headers={"Content-Disposition": "attachment; filename=study_schedule.ics"},
    )


if __name__ == "__main__":
    import os
    import uvicorn

    uvicorn.run(app, host="0.0.0.0", port=int(os.environ.get("PORT", 8080)))
