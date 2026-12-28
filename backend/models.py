import json
import os
import threading
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Optional, List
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
        description="One of: lecture, exam, assignment, cancellation, announcement"
    )
    course: str = Field(default="عام", description="Course or subject name")
    title: str = Field(description="Short concise Arabic title of the event")
    date: Optional[str] = Field(default=None, description="YYYY-MM-DD if known")
    start_time: Optional[str] = Field(default=None, description="HH:MM (24h) if known")
    end_time: Optional[str] = Field(default=None, description="HH:MM (24h) if known")
    location_or_link: Optional[str] = Field(default=None, description="Hall, room, or meeting URL")
    notes: str = Field(default="", description="Extra details or instructions")
    raw_text: str = Field(default="", description="Original Telegram message text")
    is_urgent: bool = Field(default=False, description="True for cancellations, time changes, or today's exams")
    created_at: Optional[str] = None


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


def save_event(event: StudyEvent) -> int:
    fs = _get_firestore()
    if fs is not None:
        doc_key = f"{event.channel_id}_{event.message_id}"
        doc_ref = fs.collection("study_events").document(doc_key)
        existing = doc_ref.get()
        if existing.exists:
            existing_id = int((existing.to_dict() or {}).get("id", 0))
            event.id = existing_id
        else:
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
                events[idx] = event.model_dump()
                _write_local_state(state)
                return event.id or 0

        new_id = int(state.get("next_event_id", 1))
        state["next_event_id"] = new_id + 1
        event.id = new_id
        events.append(event.model_dump())
        _write_local_state(state)
        return new_id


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


def list_events(limit: int = 100) -> List[StudyEvent]:
    fs = _get_firestore()
    if fs is not None:
        raw_events = [doc.to_dict() for doc in fs.collection("study_events").stream()]
    else:
        with _LOCK:
            state = _read_local_state()
            raw_events = state["events"]

    now_yemen = datetime.now(timezone.utc) + timedelta(hours=3)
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
        ev = StudyEvent(**raw)
        finished_earlier_today = False
        if ev.date:
            if ev.date < today_str:
                # Past events are never urgent
                ev.is_urgent = False
            elif ev.date == today_str:
                cutoff = ev.end_time or ev.start_time
                if cutoff and cutoff < now_time_str:
                    finished_earlier_today = True
                    ev.is_urgent = False
                elif ev.event_type in ("exam", "cancellation", "lecture", "assignment"):
                    ev.is_urgent = True
                else:
                    combined = f"{ev.title} {ev.notes}".strip()
                    if ev.is_urgent or any(kw in combined for kw in urgent_keywords):
                        ev.is_urgent = True
            elif ev.date <= in_5_days_str:
                # Within next 3-5 days: upcoming exams, lectures, assignments, cancellations, and actionable announcements
                if ev.event_type in ("exam", "cancellation", "lecture", "assignment"):
                    ev.is_urgent = True
                else:
                    combined = f"{ev.title} {ev.notes}".strip()
                    if ev.is_urgent or any(kw in combined for kw in urgent_keywords):
                        ev.is_urgent = True
            else:
                # Further than 5 days ahead: stays in regular schedule, not Urgent section
                ev.is_urgent = False
        else:
            if ev.event_type not in ("exam", "cancellation") and not ev.is_urgent:
                ev.is_urgent = False
        parsed.append(ev)

    def _sort_key(e: StudyEvent):
        rank = type_rank.get(e.event_type, 5)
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
        # Bucket 0 tail for undated urgent items, Bucket 2 for undated normal items
        if e.is_urgent:
            return (0, "9999-99-98", rank, e.start_time or "99:99", -(e.id or 0))
        return (2, "9999-99-99", rank, e.start_time or "99:99", -(e.id or 0))

    parsed.sort(key=_sort_key)
    return parsed[:limit]
