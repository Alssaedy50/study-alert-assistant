import json
import os
import threading
import time
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Any, Dict, List, Optional
from pydantic import BaseModel, Field

FIRESTORE_DB_ID = os.environ.get(
    "FIRESTORE_DATABASE",
    "study-alert-db",
)
GCP_PROJECT_ID = os.environ.get("GOOGLE_CLOUD_PROJECT", "refined-domain-53rp2")

_default_db = (
    Path("/tmp/study_assistant_db.json")
    if os.environ.get("K_SERVICE")
    else Path(__file__).parent / "study_assistant_db.json"
)
DB_PATH = Path(os.environ.get("STUDY_DB_PATH", str(_default_db)))
_LOCK = threading.Lock()
_FS_CLIENT = None
_FS_UNAVAILABLE = False

_NULL_LIKE = {"", "null", "none", "n/a", "غير محدد", "غير معروف", "لا يوجد", "-"}

# Keywords indicating study handouts/transcripts rather than actionable events
NOISE_TITLE_KEYWORDS = (
    "تفريغ المحاضرة",
    "تفريغ محاضرة",
    "دمج تفريغات",
    "تفريغات",
    "صور سلايدات",
    "سلايدات اختبار",
    "أسماء المطرودين",
    "مذكرة",
    "ملزمة",
    "ملخص المحاضرة",
    "ملخص محاضرة",
)


def yemen_now() -> datetime:
    return datetime.now(timezone.utc) + timedelta(hours=3)


def clean_optional_text(val: Optional[str]) -> Optional[str]:
    if val is None:
        return None
    s = str(val).strip()
    if s.lower() in _NULL_LIKE:
        return None
    return s


def clean_course(val: Optional[str]) -> str:
    cleaned = clean_optional_text(val)
    return cleaned if cleaned else "عام"


def is_likely_noise_text(title: str, raw_text: str = "", event_type: str = "") -> bool:
    t = (title or "").strip().lower()
    if not t:
        return False
    # Never classify explicit schedule/exam/cancellation entries with date+time as noise
    if event_type in ("exam", "cancellation"):
        if any(k in t for k in ("أسماء المطرودين",)):
            return True
        return False
    for kw in NOISE_TITLE_KEYWORDS:
        if kw in t:
            return True
    return False


def _parse_iso_dt(raw: Optional[str]) -> Optional[datetime]:
    if not raw:
        return None
    s = str(raw).strip()
    if not s:
        return None
    try:
        if s.endswith("Z"):
            s = s[:-1] + "+00:00"
        dt = datetime.fromisoformat(s)
        if dt.tzinfo is None:
            dt = dt.replace(tzinfo=timezone(timedelta(hours=3)))
        return dt.astimezone(timezone.utc)
    except Exception:
        try:
            dt = datetime.strptime(s[:16], "%Y-%m-%d %H:%M")
            return (dt - timedelta(hours=3)).replace(tzinfo=timezone.utc)
        except Exception:
            try:
                dt = datetime.strptime(s[:10], "%Y-%m-%d")
                return (dt - timedelta(hours=3)).replace(tzinfo=timezone.utc)
            except Exception:
                return None


def _get_firestore():
    global _FS_CLIENT, _FS_UNAVAILABLE
    if _FS_UNAVAILABLE:
        return None
    if _FS_CLIENT is not None:
        return _FS_CLIENT
    try:
        from google.cloud import firestore

        _FS_CLIENT = firestore.Client(project=GCP_PROJECT_ID, database=FIRESTORE_DB_ID)
        return _FS_CLIENT
    except Exception as exc:
        print(f"[Firestore Init Fallback to local JSON] {exc}")
        _FS_UNAVAILABLE = True
        return None


class StudyEvent(BaseModel):
    id: Optional[int] = None
    channel_id: int = 0
    channel_title: str = "قناة دراسية"
    message_id: int = 0
    event_type: str = Field(
        default="announcement",
        description="One of: lecture, exam, assignment, cancellation, announcement",
    )
    course: str = Field(default="عام", description="Course or subject name")
    title: str = Field(default="إشعار دراسي", description="Short concise Arabic title of the event")
    date: Optional[str] = Field(default=None, description="YYYY-MM-DD if known")
    start_time: Optional[str] = Field(default=None, description="HH:MM (24h) if known")
    end_time: Optional[str] = Field(default=None, description="HH:MM (24h) if known")
    location_or_link: Optional[str] = Field(default=None, description="Hall, room, or meeting URL")
    notes: str = Field(default="", description="Extra details or instructions")
    raw_text: str = Field(default="", description="Original Telegram message text")
    is_urgent: bool = Field(default=False, description="True for cancellations, time changes, or upcoming 0-5d events")
    is_done: bool = Field(default=False, description="True if student marked this task/event as completed")
    message_date: Optional[str] = Field(default=None, description="Original message timestamp (ISO)")
    source: str = Field(default="telegram", description="telegram | manual | upload")
    created_at: Optional[str] = None


class ManualEventPayload(BaseModel):
    event_type: str = "exam"
    course: str = "عام"
    title: str
    date: Optional[str] = None
    start_time: Optional[str] = None
    end_time: Optional[str] = None
    location_or_link: Optional[str] = None
    notes: str = ""
    is_urgent: bool = False
    channel_title: str = "إضافة يدوية"


class UpdateEventPayload(BaseModel):
    event_type: Optional[str] = None
    course: Optional[str] = None
    title: Optional[str] = None
    date: Optional[str] = None
    start_time: Optional[str] = None
    end_time: Optional[str] = None
    location_or_link: Optional[str] = None
    notes: Optional[str] = None
    is_urgent: Optional[bool] = None
    is_done: Optional[bool] = None


class DoneTogglePayload(BaseModel):
    is_done: bool = True


class ConfigPayload(BaseModel):
    telegram_api_id: int
    telegram_api_hash: str
    gemini_api_key: str = ""
    groq_api_key: str = ""
    openrouter_api_key: str = ""


class PhoneLoginPayload(BaseModel):
    phone: str


class CodeVerifyPayload(BaseModel):
    phone: str
    code: str
    password: Optional[str] = None


class ChannelSelectionPayload(BaseModel):
    channel_ids: List[int]


class AnalyzeTextPayload(BaseModel):
    channel_title: str = "رسالة مباشرة"
    text: str
    gemini_api_key: Optional[str] = None


class AnalyzeFilePayload(BaseModel):
    channel_title: str = "ملف / صورة"
    text: str = ""
    file_base64: Optional[str] = None
    mime_type: Optional[str] = None
    file_name: Optional[str] = None
    gemini_api_key: Optional[str] = None


def _default_state() -> dict:
    return {
        "config": {},
        "monitored_channels": [],
        "events": [],
        "next_event_id": 1,
    }


def _read_local_state() -> dict:
    if not DB_PATH.exists():
        return _default_state()
    try:
        data = json.loads(DB_PATH.read_text(encoding="utf-8"))
        base = _default_state()
        base.update(data)
        return base
    except Exception:
        return _default_state()


def _write_local_state(state: dict) -> None:
    DB_PATH.parent.mkdir(parents=True, exist_ok=True)
    tmp = DB_PATH.with_suffix(".tmp")
    tmp.write_text(json.dumps(state, ensure_ascii=False, indent=2), encoding="utf-8")
    tmp.replace(DB_PATH)


def init_db() -> None:
    fs = _get_firestore()
    if fs is not None:
        return
    with _LOCK:
        if not DB_PATH.exists():
            _write_local_state(_default_state())


def set_config(key: str, value: str) -> None:
    fs = _get_firestore()
    if fs is not None:
        fs.collection("app_config").document(key).set({"value": value})
        return
    with _LOCK:
        state = _read_local_state()
        state["config"][key] = value
        _write_local_state(state)


def get_config(key: str, default: Optional[str] = None) -> Optional[str]:
    fs = _get_firestore()
    if fs is not None:
        snap = fs.collection("app_config").document(key).get()
        if snap.exists:
            return (snap.to_dict() or {}).get("value", default)
        return default
    with _LOCK:
        state = _read_local_state()
        return state["config"].get(key, default)


def save_monitored_channels(channels: List[dict]) -> None:
    cleaned = [
        {"id": int(c["id"]), "title": c["title"], "username": c.get("username")}
        for c in channels
    ]
    fs = _get_firestore()
    if fs is not None:
        fs.collection("app_state").document("monitored_channels").set({"items": cleaned})
        return
    with _LOCK:
        state = _read_local_state()
        state["monitored_channels"] = cleaned
        _write_local_state(state)


def get_monitored_channel_ids() -> List[int]:
    fs = _get_firestore()
    if fs is not None:
        snap = fs.collection("app_state").document("monitored_channels").get()
        if snap.exists:
            items = (snap.to_dict() or {}).get("items", [])
            return [int(c["id"]) for c in items]
        return []
    with _LOCK:
        state = _read_local_state()
        return [int(c["id"]) for c in state["monitored_channels"]]


def get_last_scanned_msg_id(channel_id: int) -> int:
    val = get_config(f"last_msg_{channel_id}", "0")
    try:
        return int(val or 0)
    except Exception:
        return 0


def set_last_scanned_msg_id(channel_id: int, msg_id: int) -> None:
    set_config(f"last_msg_{channel_id}", str(msg_id))


def _sanitize_event_fields(ev: StudyEvent, set_created_at: bool = True) -> StudyEvent:
    ev.course = clean_course(ev.course)
    ev.title = (ev.title or "إشعار دراسي").strip()
    ev.date = clean_optional_text(ev.date)
    ev.start_time = clean_optional_text(ev.start_time)
    ev.end_time = clean_optional_text(ev.end_time)
    ev.location_or_link = clean_optional_text(ev.location_or_link)
    ev.notes = (ev.notes or "").strip()
    ev.event_type = (ev.event_type or "announcement").strip().lower()
    if ev.event_type not in ("lecture", "exam", "assignment", "cancellation", "announcement"):
        ev.event_type = "announcement"
    if set_created_at and not ev.created_at:
        ev.created_at = yemen_now().isoformat(timespec="seconds")
    return ev


def save_event(event: StudyEvent) -> int:
    event = _sanitize_event_fields(event)
    fs = _get_firestore()
    if fs is not None:
        doc_key = f"{event.channel_id}_{event.message_id}"
        doc_ref = fs.collection("study_events").document(doc_key)
        existing = doc_ref.get()
        if existing.exists:
            ex_data = existing.to_dict() or {}
            event.id = int(ex_data.get("id", 0))
            # Preserve user's completed toggle and original created_at on re-sync
            if ex_data.get("is_done") is True:
                event.is_done = True
            if ex_data.get("created_at"):
                event.created_at = ex_data.get("created_at")
            if ex_data.get("source") == "manual":
                return event.id or 0
        else:
            if not event.id or event.id <= 0:
                event.id = abs(hash(doc_key)) % 2000000000 + 1
        doc_ref.set(event.model_dump())
        return event.id or 0

    with _LOCK:
        state = _read_local_state()
        events = state["events"]
        for idx, existing in enumerate(events):
            if (
                existing.get("channel_id") == event.channel_id
                and existing.get("message_id") == event.message_id
            ):
                event.id = existing.get("id")
                if existing.get("is_done") is True:
                    event.is_done = True
                if existing.get("created_at"):
                    event.created_at = existing.get("created_at")
                if existing.get("source") == "manual":
                    return event.id or 0
                events[idx] = event.model_dump()
                _write_local_state(state)
                return event.id or 0

        new_id = int(state.get("next_event_id", 1))
        state["next_event_id"] = new_id + 1
        event.id = new_id
        events.append(event.model_dump())
        _write_local_state(state)
        return new_id


def create_manual_event(payload: ManualEventPayload) -> StudyEvent:
    ts_ms = int(time.time() * 1000)
    ev = StudyEvent(
        channel_id=-1,
        channel_title=payload.channel_title.strip() or "إضافة يدوية",
        message_id=ts_ms,
        event_type=payload.event_type,
        course=payload.course,
        title=payload.title,
        date=payload.date,
        start_time=payload.start_time,
        end_time=payload.end_time,
        location_or_link=payload.location_or_link,
        notes=payload.notes,
        raw_text=payload.notes,
        is_urgent=payload.is_urgent,
        is_done=False,
        message_date=yemen_now().isoformat(timespec="seconds"),
        source="manual",
        created_at=yemen_now().isoformat(timespec="seconds"),
    )
    ev.id = save_event(ev)
    return ev


def update_event(event_id: int, updates: Dict[str, Any]) -> Optional[StudyEvent]:
    allowed = {
        "event_type",
        "course",
        "title",
        "date",
        "start_time",
        "end_time",
        "location_or_link",
        "notes",
        "is_urgent",
        "is_done",
    }
    filtered = {k: v for k, v in updates.items() if k in allowed and v is not None}
    # Allow explicit clearing of optional date/time/location via empty string
    for opt_field in ("date", "start_time", "end_time", "location_or_link"):
        if opt_field in updates and updates[opt_field] == "":
            filtered[opt_field] = None

    fs = _get_firestore()
    if fs is not None:
        docs = list(fs.collection("study_events").where("id", "==", event_id).stream())
        if not docs:
            return None
        doc = docs[0]
        data = doc.to_dict() or {}
        data.update(filtered)
        ev = _sanitize_event_fields(StudyEvent(**data))
        doc.reference.set(ev.model_dump())
        return ev

    with _LOCK:
        state = _read_local_state()
        for idx, existing in enumerate(state["events"]):
            if existing.get("id") == event_id:
                existing.update(filtered)
                ev = _sanitize_event_fields(StudyEvent(**existing))
                state["events"][idx] = ev.model_dump()
                _write_local_state(state)
                return ev
        return None


def delete_event(event_id: int) -> None:
    fs = _get_firestore()
    if fs is not None:
        docs = fs.collection("study_events").where("id", "==", event_id).stream()
        for d in docs:
            d.reference.delete()
        return
    with _LOCK:
        state = _read_local_state()
        state["events"] = [e for e in state["events"] if e.get("id") != event_id]
        _write_local_state(state)


def cleanup_noise_events() -> int:
    """Remove obvious non-actionable handout/transcript entries previously extracted."""
    removed = 0
    fs = _get_firestore()
    if fs is not None:
        docs = list(fs.collection("study_events").stream())
        for d in docs:
            data = d.to_dict() or {}
            if data.get("source") == "manual":
                continue
            if is_likely_noise_text(
                data.get("title", ""),
                data.get("raw_text", ""),
                data.get("event_type", ""),
            ):
                d.reference.delete()
                removed += 1
        return removed

    with _LOCK:
        state = _read_local_state()
        kept = []
        for e in state["events"]:
            if e.get("source") != "manual" and is_likely_noise_text(
                e.get("title", ""), e.get("raw_text", ""), e.get("event_type", "")
            ):
                removed += 1
            else:
                kept.append(e)
        state["events"] = kept
        _write_local_state(state)
    return removed


def list_events(limit: int = 100, include_noise: bool = False) -> List[StudyEvent]:
    fs = _get_firestore()
    if fs is not None:
        raw_events = [doc.to_dict() for doc in fs.collection("study_events").stream()]
    else:
        with _LOCK:
            state = _read_local_state()
            raw_events = state["events"]

    now_utc = datetime.now(timezone.utc)
    now_yemen = yemen_now()
    today_str = now_yemen.strftime("%Y-%m-%d")
    now_time_str = now_yemen.strftime("%H:%M")
    in_5_days_str = (now_yemen + timedelta(days=5)).strftime("%Y-%m-%d")

    urgent_keywords = (
        "اختبار",
        "امتحان",
        "كويز",
        "تأجيل",
        "إلغاء",
        "الغاء",
        "موعد",
        "تسليم",
        "مطلوب",
        "جدول",
        "قاعة",
        "تغيير",
        "هام",
        "تنبيه",
        "تكليف",
    )

    type_rank = {
        "exam": 0,
        "cancellation": 1,
        "assignment": 2,
        "lecture": 3,
        "announcement": 4,
    }

    parsed: List[StudyEvent] = []
    for raw in raw_events:
        if not raw:
            continue
        ev = _sanitize_event_fields(StudyEvent(**raw), set_created_at=False)

        # Skip obvious legacy noise transcripts/slides unless explicitly requested
        if not include_noise and ev.source != "manual" and is_likely_noise_text(ev.title, ev.raw_text, ev.event_type):
            continue

        if ev.is_done:
            ev.is_urgent = False
        elif ev.date:
            if ev.date < today_str:
                ev.is_urgent = False
            elif ev.date == today_str:
                cutoff = ev.end_time or ev.start_time
                if cutoff and cutoff < now_time_str:
                    ev.is_urgent = False
                elif ev.event_type in ("exam", "cancellation", "lecture", "assignment"):
                    ev.is_urgent = True
                else:
                    combined = f"{ev.title} {ev.notes}".strip()
                    ev.is_urgent = bool(ev.is_urgent or any(kw in combined for kw in urgent_keywords))
            elif ev.date <= in_5_days_str:
                if ev.event_type in ("exam", "cancellation", "lecture", "assignment"):
                    ev.is_urgent = True
                else:
                    combined = f"{ev.title} {ev.notes}".strip()
                    ev.is_urgent = bool(ev.is_urgent or any(kw in combined for kw in urgent_keywords))
            else:
                ev.is_urgent = False
        else:
            # Undated item: only stay urgent if posted recently (<= 48h) or manual
            ref_dt = _parse_iso_dt(ev.message_date) or _parse_iso_dt(ev.created_at)
            is_fresh = False
            if ev.source == "manual":
                is_fresh = True
            elif ref_dt is not None:
                is_fresh = (now_utc - ref_dt).total_seconds() <= 48 * 3600
            else:
                # Legacy records without message_date/created_at: don't clog Urgent forever
                is_fresh = False

            if is_fresh and (ev.event_type in ("exam", "cancellation") or ev.is_urgent):
                ev.is_urgent = True
            else:
                ev.is_urgent = False

        parsed.append(ev)

    def _sort_key(e: StudyEvent):
        rank = type_rank.get(e.event_type, 5)
        if e.is_done:
            inv_date = "".join(chr(255 - ord(c)) for c in (e.date or "0000-00-00"))
            return (4, inv_date, rank, e.start_time or "99:99", -(e.id or 0))
        if e.date:
            is_done_today = False
            if e.date == today_str:
                cutoff = e.end_time or e.start_time
                if cutoff and cutoff < now_time_str:
                    is_done_today = True
            if e.date >= today_str and not is_done_today:
                # Bucket 0: upcoming urgent (0-5 days), Bucket 1: upcoming > 5 days
                bucket = 0 if e.is_urgent else 1
                return (bucket, e.date, rank, e.start_time or "99:99", -(e.id or 0))
            else:
                # Bucket 3: past/expired or already finished today at the bottom
                inv_date = "".join(chr(255 - ord(c)) for c in e.date)
                return (3, inv_date, rank, e.start_time or "99:99", -(e.id or 0))
        # Undated: fresh urgent in bucket 0 tail, others in bucket 2
        if e.is_urgent:
            return (0, "9999-99-98", rank, e.start_time or "99:99", -(e.id or 0))
        return (2, "9999-99-99", rank, e.start_time or "99:99", -(e.id or 0))

    parsed.sort(key=_sort_key)
    return parsed[:limit]
