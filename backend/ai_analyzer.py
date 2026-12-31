import base64
import io
import json
import re
import time
import zipfile
from datetime import datetime, timedelta, timezone
from typing import Dict, List, Optional, Tuple
from xml.etree import ElementTree as ET

import httpx
from google import genai
from google.genai import types
from pydantic import BaseModel, Field

from models import (
    StudyEvent,
    clean_course,
    clean_optional_text,
    is_likely_noise_text,
    set_config,
    yemen_now,
)

_ARABIC_WEEKDAYS = {
    0: "الإثنين",
    1: "الثلاثاء",
    2: "الأربعاء",
    3: "الخميس",
    4: "الجمعة",
    5: "السبت",
    6: "الأحد",
}

_DIGIT_TRANS = str.maketrans("٠١٢٣٤٥٦٧٨٩۰۱۲۳۴۵۶۷۸۹", "01234567890123456789")

# Cache models rejected due to API key tier (403/404/billing-required) for 1 hour
_UNSUPPORTED_MODEL_CACHE: Dict[Tuple[str, str], float] = {}


def _to_ascii_digits(val: str) -> str:
    return val.translate(_DIGIT_TRANS)


def _normalize_date(raw: Optional[str]) -> Optional[str]:
    cleaned_opt = clean_optional_text(raw)
    if not cleaned_opt:
        return None
    cleaned = _to_ascii_digits(cleaned_opt).replace("/", "-")
    m = re.search(r"(\d{4})-(\d{1,2})-(\d{1,2})", cleaned)
    if not m:
        return None
    y, mo, d = int(m.group(1)), int(m.group(2)), int(m.group(3))
    try:
        return datetime(y, mo, d).strftime("%Y-%m-%d")
    except ValueError:
        return None


def _normalize_time(raw: Optional[str]) -> Optional[str]:
    cleaned_opt = clean_optional_text(raw)
    if not cleaned_opt:
        return None
    cleaned = _to_ascii_digits(cleaned_opt).lower()
    is_pm = any(tok in cleaned for tok in ("pm", "p.m", "مساء", "م"))
    is_am = any(tok in cleaned for tok in ("am", "a.m", "صباح", "ص"))
    m = re.search(r"(\d{1,2}):(\d{2})", cleaned)
    if not m:
        m_hour = re.search(r"\b(\d{1,2})\b", cleaned)
        if not m_hour:
            return None
        hh, mm = int(m_hour.group(1)), 0
    else:
        hh, mm = int(m.group(1)), int(m.group(2))

    if is_pm and 1 <= hh < 12:
        hh += 12
    elif is_am and hh == 12:
        hh = 0

    if 0 <= hh <= 23 and 0 <= mm <= 59:
        return f"{hh:02d}:{mm:02d}"
    return None


def _parse_ref_yemen(ref_date_iso: Optional[str]) -> datetime:
    if ref_date_iso:
        s = str(ref_date_iso).strip()
        try:
            if s.endswith("Z"):
                s = s[:-1] + "+00:00"
            dt = datetime.fromisoformat(s)
            if dt.tzinfo is None:
                return dt
            return dt.astimezone(timezone(timedelta(hours=3)))
        except Exception:
            try:
                return datetime.strptime(s[:16], "%Y-%m-%d %H:%M")
            except Exception:
                pass
    return yemen_now()


class ExtractedStudyItem(BaseModel):
    event_type: str = Field(
        default="announcement",
        description="One of: lecture, exam, assignment, cancellation, announcement",
    )
    course: str = Field(default="عام", description="Course or subject name in Arabic if available")
    title: str = Field(default="", description="Short clear Arabic title of the alert/event")
    date: Optional[str] = Field(default=None, description="Date in YYYY-MM-DD format if mentioned or inferred")
    start_time: Optional[str] = Field(default=None, description="Start time in 24-hour HH:MM format")
    end_time: Optional[str] = Field(default=None, description="End time in 24-hour HH:MM format")
    location_or_link: Optional[str] = Field(default=None, description="Classroom, hall, or online meeting link")
    notes: str = Field(default="", description="Concise summary of key instructions in Arabic")
    is_urgent: bool = Field(default=False, description="True if within next 5 days or an important task/exam/reschedule")


class ExtractedStudyBundle(BaseModel):
    is_study_related: bool = Field(
        description="True ONLY if the message, image, or document contains actionable lectures, exams, assignments, schedules, cancellations, or urgent academic notices."
    )
    items: List[ExtractedStudyItem] = Field(
        default_factory=list,
        description="All extracted actionable events/lectures/exams (can be multiple when analyzing a timetable image or PDF).",
    )


def _extract_pdf_text(file_bytes: Optional[bytes]) -> str:
    if not file_bytes:
        return ""
    try:
        from pypdf import PdfReader

        reader = PdfReader(io.BytesIO(file_bytes))
        chunks: List[str] = []
        for idx, page in enumerate(reader.pages[:25]):
            txt = page.extract_text() or ""
            if txt.strip():
                chunks.append(f"[صفحة {idx + 1}]\n{txt.strip()}")
        joined = "\n".join(chunks)
        return joined[:22000]
    except Exception:
        return ""


def _extract_docx_text(file_bytes: Optional[bytes]) -> str:
    if not file_bytes:
        return ""
    try:
        with zipfile.ZipFile(io.BytesIO(file_bytes)) as zf:
            if "word/document.xml" not in zf.namelist():
                return ""
            xml_bytes = zf.read("word/document.xml")
        root = ET.fromstring(xml_bytes)
        lines: List[str] = []
        for para in root.iter():
            if para.tag.endswith("}p"):
                texts = [el.text for el in para.iter() if el.tag.endswith("}t") and el.text]
                if texts:
                    lines.append("".join(texts))
        return "\n".join(lines)[:22000]
    except Exception:
        return ""


def _build_prompt(
    channel_title: str,
    ref_date: str,
    text: str,
    file_name: Optional[str],
    reply_context: Optional[str] = None,
    recent_context: Optional[str] = None,
) -> str:
    now_yemen = yemen_now()
    today_yemen = now_yemen.strftime("%Y-%m-%d")
    in_5_days_yemen = (now_yemen + timedelta(days=5)).strftime("%Y-%m-%d")

    # Compute the 7-day calendar relative to the MESSAGE SEND DATE (fixes old messages saying "غداً"!)
    msg_dt = _parse_ref_yemen(ref_date)
    msg_week_map = " | ".join(
        f"{_ARABIC_WEEKDAYS[(msg_dt + timedelta(days=i)).weekday()]} {(msg_dt + timedelta(days=i)).strftime('%Y-%m-%d')}"
        for i in range(7)
    )
    msg_day_str = msg_dt.strftime("%Y-%m-%d")
    msg_weekday = _ARABIC_WEEKDAYS[msg_dt.weekday()]

    prompt = (
        f"أنت مساعد أكاديمي فائق الدقة. مهمتك استخراج المواعيد والمهام **القابلة للتنفيذ فقط** من قناة تليجرام الدراسية '{channel_title}' دون تخمين أو اختلاق.\n"
        f"الوقت الحالي (بتوقيت اليمن UTC+3): {now_yemen.strftime('%Y-%m-%d %H:%M')} ({_ARABIC_WEEKDAYS[now_yemen.weekday()]})\n"
        f"تاريخ إرسال هذه الرسالة المرجعي: {msg_day_str} ({msg_weekday}) الساعة {msg_dt.strftime('%H:%M')}\n"
        f"جدول الأيام السبعة انطلاقاً من تاريخ إرسال الرسالة: {msg_week_map}\n"
        f"نطاق الأولوية العاجلة (اليوم وخلال 5 أيام قادمة): من {today_yemen} إلى {in_5_days_yemen}\n\n"
        "قواعد الاستخراج والتصفية الصارمة:\n"
        "1) تجاهل تماماً (اجعل is_study_related = false و items = []) كل ما ليس موعداً أو مهمة تنفيذية، مثل:\n"
        "   - تفريغات المحاضرات، الملخصات، دمج التفريغات، الملازم، المذكرات، الشروحات، ملفات السلايدات/الصور التعليمية للمذاكرة، التسجيلات الصوتية.\n"
        "   - القوائم الإدارية بدون موعد تسليم أو اختبار قادم (مثل قوائم الأسماء أو المطرودين أو التهاني أو الدردشة).\n"
        "2) اقرأ جميع الخلايا والصفوف والأعمدة في صور الجداول أو ملفات PDF؛ وأدرج كل اختبار أو محاضرة أو تكليف كعنصر مستقل في items.\n"
        "3) استخدم (الرسالة التي تم الرد عليها) و(الرسائل السابقة في القناة) لاستكمال **اسم المادة** و**التاريخ** و**القاعة** إذا كانت الرسالة الحالية مختصرة مثل «الاختبار الساعة 10:00 قاعة 18».\n"
        f"4) تفسير الكلمات النسبية (اليوم، غداً، بعد غد، يوم الخميس...) يجب أن يتم **بناءً على تاريخ إرسال الرسالة ({msg_day_str} - {msg_weekday})** باستخدام جدول الأيام أعلاه.\n"
        "   - إذا ذكرت الرسالة وقتاً لاختبار أو محاضرة بدون أي تاريخ لا فيها ولا في السياق، فاستنتج أنها في أقرب يوم مناسب انطلاقاً من تاريخ إرسال الرسالة (نفس اليوم إذا أُرسلت صباحاً قبل الوقت، أو اليوم التالي إذا أُرسلت مساءً).\n"
        "5) لا تكتب أبداً كلمة \"null\" أو \"غير محدد\" كنص؛ استخدم قيمة JSON الحقيقية null للحقل المجهول، واستخدم \"عام\" فقط إذا تعذّر معرفة المادة حتى من السياق.\n"
        "6) تصنيف النوع event_type: exam (امتحان/كويز/نهائي/نصفي/عملي)، cancellation (تأجيل/إلغاء/نقل موعد/تغيير قاعة/لا يوجد دوام)، assignment (تكليف/بحث/مشروع/تسليم)، lecture (محاضرة مجدولة/سكشن/لاب)، announcement (تنبيه أكاديمي عاجل يتطلب إجراء من الطالب).\n"
        f"7) الأولوية (is_urgent): true فقط إذا كان التاريخ بين {today_yemen} و {in_5_days_yemen} أو تأجيل/اختبار حديث؛ و false لأي موعد قبل {today_yemen} أو بعد {in_5_days_yemen}.\n\n"
        "أعد JSON فقط يطابق هذا الشكل:\n"
        '{"is_study_related": bool, "items": [{"event_type": "lecture|exam|assignment|cancellation|announcement", '
        '"course": "اسم المادة", "title": "عنوان مختصر واضح", "date": "YYYY-MM-DD|null", '
        '"start_time": "HH:MM|null", "end_time": "HH:MM|null", "location_or_link": "القاعة أو الرابط|null", '
        '"notes": "ملخص دقيق ومختصر للشروط", "is_urgent": bool}]}\n'
    )
    if file_name:
        prompt += f"\nاسم الملف المرفق: {file_name}\n"
    if reply_context and reply_context.strip():
        prompt += f"\n[سياق — الرسالة التي تم الرد عليها]:\n{reply_context.strip()[:1200]}\n"
    if recent_context and recent_context.strip():
        prompt += f"\n[سياق — رسائل سابقة حديثة في نفس القناة للاستعانة بها فقط ولا تستخرج منها أحداثاً مكررة]:\n{recent_context.strip()[:1500]}\n"
    if text and text.strip():
        prompt += f"\n[الرسالة الحالية المطلوب تحليلها]:\n{text.strip()}"
    return prompt


def _extract_json_block(raw: str) -> dict:
    cleaned = raw.strip()
    if cleaned.startswith("```"):
        lines = cleaned.splitlines()
        if lines and lines[0].startswith("```"):
            lines = lines[1:]
        if lines and lines[-1].startswith("```"):
            lines = lines[:-1]
        cleaned = "\n".join(lines).strip()
    start = cleaned.find("{")
    end = cleaned.rfind("}")
    if start != -1 and end != -1 and end >= start:
        cleaned = cleaned[start : end + 1]
    return json.loads(cleaned)


def _is_tier_error(exc: Exception) -> bool:
    msg = str(exc).lower()
    return any(
        tok in msg
        for tok in (
            "free tier",
            "billing",
            "not found",
            "404",
            "not supported for",
            "permission_denied",
            "403",
        )
    )


def _call_gemini(
    api_key: str,
    prompt: str,
    file_bytes: Optional[bytes],
    mime_type: Optional[str],
) -> Tuple[ExtractedStudyBundle, str]:
    client = genai.Client(api_key=api_key, http_options={"timeout": 45_000})
    is_image = bool(file_bytes and mime_type and mime_type.startswith("image/"))
    is_pdf = bool(file_bytes and mime_type == "application/pdf")
    has_rich_media = is_image or is_pdf

    # Prefer frontier Gemini 4 models for multimodal schedules & PDFs, cascading cleanly to free-tier models
    candidate_models = (
        (
            "gemini-4-neon",
            "gemini-4-carbon",
            "gemini-helium",
            "gemini-4-hydrogen",
            "gemini-3.8-flash",
            "gemini-3.5-flash-lite",
        )
        if has_rich_media
        else (
            "gemini-helium",
            "gemini-4-neon",
            "gemini-4-hydrogen",
            "gemini-3.8-flash",
            "gemini-3.5-flash-lite",
        )
    )

    now_ts = time.time()
    last_err = None
    b64_data = base64.b64encode(file_bytes).decode("ascii") if (file_bytes and (is_image or is_pdf)) else None

    for model_name in candidate_models:
        cache_key = (api_key[-8:], model_name)
        if _UNSUPPORTED_MODEL_CACHE.get(cache_key, 0.0) > now_ts:
            continue

        # Attempt 1: Modern Interactions API with high/ultra_high media_resolution & structured schema
        try:
            inter_input: list = [{"type": "text", "text": prompt}]
            if b64_data and is_image and mime_type:
                inter_input.append(
                    {
                        "type": "image",
                        "data": b64_data,
                        "mime_type": mime_type,
                        "resolution": "ultra_high",
                    }
                )
            elif b64_data and is_pdf:
                inter_input.append(
                    {
                        "type": "document",
                        "data": b64_data,
                        "mime_type": "application/pdf",
                        "resolution": "high",
                    }
                )

            gen_cfg: dict = {"temperature": 0.1}
            if model_name.startswith(("gemini-4-", "gemini-helium", "gemini-3.8")):
                gen_cfg["thinking_level"] = "medium" if has_rich_media else "low"

            interaction = client.interactions.create(
                model=model_name,
                input=inter_input,
                generation_config=gen_cfg,
                response_format={
                    "type": "text",
                    "mime_type": "application/json",
                    "schema": ExtractedStudyBundle.model_json_schema(),
                },
                store=False,
            )
            raw_out = interaction.output_text or ""
            return ExtractedStudyBundle.model_validate_json(raw_out), model_name
        except Exception as inter_exc:
            if _is_tier_error(inter_exc):
                _UNSUPPORTED_MODEL_CACHE[cache_key] = now_ts + 3600
                last_err = inter_exc
                continue

            # Attempt 2: generate_content fallback for the same model
            try:
                contents: list = [prompt]
                if file_bytes is not None and mime_type is not None:
                    contents.append(types.Part.from_bytes(data=file_bytes, mime_type=mime_type))
                response = client.models.generate_content(
                    model=model_name,
                    contents=contents,
                    config=types.GenerateContentConfig(
                        response_mime_type="application/json",
                        response_schema=ExtractedStudyBundle,
                        temperature=0.1,
                    ),
                )
                return ExtractedStudyBundle(**_extract_json_block(response.text)), model_name
            except Exception as gen_exc:
                if _is_tier_error(gen_exc):
                    _UNSUPPORTED_MODEL_CACHE[cache_key] = now_ts + 3600
                last_err = gen_exc

    raise RuntimeError(f"Gemini: {last_err}")


def _call_openai_compat(
    endpoint: str,
    api_key: str,
    models: tuple[str, ...],
    prompt: str,
    file_bytes: Optional[bytes],
    mime_type: Optional[str],
    extra_headers: Optional[dict] = None,
    provider_label: str = "AI",
) -> Tuple[ExtractedStudyBundle, str]:
    is_image = bool(file_bytes and mime_type and mime_type.startswith("image/"))
    if is_image and file_bytes is not None and mime_type is not None:
        b64 = base64.b64encode(file_bytes).decode("ascii")
        user_content: object = [
            {"type": "text", "text": prompt},
            {"type": "image_url", "image_url": {"url": f"data:{mime_type};base64,{b64}", "detail": "high"}},
        ]
    else:
        user_content = prompt

    headers = {
        "Authorization": f"Bearer {api_key.strip()}",
        "Content-Type": "application/json",
    }
    if extra_headers:
        headers.update(extra_headers)

    last_err = None
    with httpx.Client(timeout=40.0) as http:
        for model in models:
            try:
                payload = {
                    "model": model,
                    "messages": [{"role": "user", "content": user_content}],
                    "temperature": 0.1,
                    "response_format": {"type": "json_object"},
                }
                resp = http.post(endpoint, headers=headers, json=payload)
                if resp.status_code == 400 and "response_format" in resp.text:
                    payload.pop("response_format", None)
                    resp = http.post(endpoint, headers=headers, json=payload)
                if resp.status_code >= 400:
                    raise RuntimeError(f"HTTP {resp.status_code}: {resp.text[:250]}")
                data = resp.json()
                content = data["choices"][0]["message"]["content"]
                return ExtractedStudyBundle(**_extract_json_block(content)), model
            except Exception as exc:
                last_err = exc
    raise RuntimeError(f"{provider_label}: {last_err}")


def analyze_message_with_gemini(
    api_key: str,
    channel_id: int,
    channel_title: str,
    message_id: int,
    text: str = "",
    message_date_iso: Optional[str] = None,
    file_bytes: Optional[bytes] = None,
    mime_type: Optional[str] = None,
    file_name: Optional[str] = None,
    groq_api_key: Optional[str] = None,
    openrouter_api_key: Optional[str] = None,
    reply_context: Optional[str] = None,
    recent_context: Optional[str] = None,
    source: str = "telegram",
) -> List[StudyEvent]:
    has_text = bool(text and text.strip())
    has_media = bool(file_bytes and mime_type)
    if not has_text and not has_media:
        return []

    ref_date = message_date_iso or yemen_now().isoformat(timespec="seconds")
    is_image = bool(mime_type and mime_type.startswith("image/"))
    is_pdf = mime_type == "application/pdf"
    is_docx = bool(
        mime_type
        and (
            "wordprocessingml" in mime_type
            or (file_name and file_name.lower().endswith(".docx"))
        )
    )

    doc_text = ""
    if is_docx and file_bytes:
        doc_text = _extract_docx_text(file_bytes)
    elif mime_type and mime_type.startswith("text/") and file_bytes:
        doc_text = file_bytes.decode("utf-8", errors="ignore")[:22000]

    pdf_text = _extract_pdf_text(file_bytes) if is_pdf else ""

    gemini_text = text
    if doc_text.strip():
        gemini_text = f"{text}\n\n[محتوى المستند]:\n{doc_text}".strip()
    elif pdf_text.strip():
        gemini_text = f"{text}\n\n[نص مستخرج من PDF للمساعدة]:\n{pdf_text[:8000]}".strip()

    prompt = _build_prompt(
        channel_title=channel_title,
        ref_date=ref_date,
        text=gemini_text,
        file_name=file_name,
        reply_context=reply_context,
        recent_context=recent_context,
    )
    gemini_bytes = file_bytes if (is_image or is_pdf) else None
    gemini_mime = mime_type if (is_image or is_pdf) else None

    bundle: Optional[ExtractedStudyBundle] = None
    provider_used: Optional[str] = None
    model_used: Optional[str] = None
    errors: List[str] = []

    if api_key and api_key.strip():
        try:
            bundle, model_used = _call_gemini(api_key.strip(), prompt, gemini_bytes, gemini_mime)
            provider_used = "Gemini"
        except Exception as exc:
            errors.append(str(exc))

    fallback_text = gemini_text
    if is_pdf and pdf_text.strip():
        fallback_text = f"{text}\n\n[محتوى ملف PDF المستخرج]:\n{pdf_text}".strip()
    fallback_has_text = bool(fallback_text.strip())
    fallback_prompt = _build_prompt(
        channel_title=channel_title,
        ref_date=ref_date,
        text=fallback_text,
        file_name=file_name,
        reply_context=reply_context,
        recent_context=recent_context,
    )

    # Fallback 1: Groq
    if bundle is None and groq_api_key and groq_api_key.strip() and (fallback_has_text or is_image):
        groq_models = (
            ("qwen/qwen3.8-27b", "meta-llama/llama-4-scout-17b-16e-instruct")
            if is_image
            else ("openai/gpt-oss-120b", "qwen/qwen3.8-27b", "llama-3.3-70b-versatile", "llama-3.1-8b-instant")
        )
        try:
            bundle, model_used = _call_openai_compat(
                endpoint="https://api.groq.com/openai/v1/chat/completions",
                api_key=groq_api_key,
                models=groq_models,
                prompt=fallback_prompt,
                file_bytes=file_bytes if is_image else None,
                mime_type=mime_type if is_image else None,
                provider_label="Groq",
            )
            provider_used = "Groq"
        except Exception as exc:
            errors.append(str(exc))

    # Fallback 2: OpenRouter
    if bundle is None and openrouter_api_key and openrouter_api_key.strip() and (fallback_has_text or is_image):
        or_models = (
            (
                "google/gemma-4-31b-it:free",
                "nvidia/nemotron-3.5-super-vl:free",
                "google/gemma-4-26b-a4b-it:free",
                "openrouter/free",
            )
            if is_image
            else (
                "nvidia/nemotron-3-ultra-550b-a55b:free",
                "google/gemma-4-31b-it:free",
                "openrouter/free",
            )
        )
        try:
            bundle, model_used = _call_openai_compat(
                endpoint="https://openrouter.ai/api/v1/chat/completions",
                api_key=openrouter_api_key,
                models=or_models,
                prompt=fallback_prompt,
                file_bytes=file_bytes if is_image else None,
                mime_type=mime_type if is_image else None,
                extra_headers={"HTTP-Referer": "https://study-alert-web.run.app", "X-Title": "StudyAlert"},
                provider_label="OpenRouter",
            )
            provider_used = "OpenRouter"
        except Exception as exc:
            errors.append(str(exc))

    if provider_used:
        try:
            set_config("last_ai_provider", provider_used)
            if model_used:
                set_config("last_ai_model", model_used)
        except Exception:
            pass

    if bundle is None:
        if errors:
            raise RuntimeError(" | ".join(errors))
        raise RuntimeError("لم يتم توفير أي مفتاح ذكاء اصطناعي صالح (Gemini أو Groq أو OpenRouter)")

    if not bundle.is_study_related or not bundle.items:
        return []

    raw_summary = text.strip() if has_text else f"[مرفق: {file_name or mime_type}]"
    now_iso = yemen_now().isoformat(timespec="seconds")
    events: List[StudyEvent] = []
    for idx, item in enumerate(bundle.items):
        ev_type = (item.event_type or "announcement").strip().lower()
        if ev_type not in ("lecture", "exam", "assignment", "cancellation", "announcement"):
            ev_type = "announcement"
        clean_title = (item.title or "إشعار دراسي").strip()

        # Hard post-filter to stop study transcripts/handouts from polluting schedules
        if source == "telegram" and is_likely_noise_text(clean_title, raw_summary, ev_type):
            continue

        unique_msg_id = message_id * 100 + idx if len(bundle.items) > 1 else message_id
        norm_date = _normalize_date(item.date)
        norm_start = _normalize_time(item.start_time)
        norm_end = _normalize_time(item.end_time)

        events.append(
            StudyEvent(
                channel_id=channel_id,
                channel_title=channel_title,
                message_id=unique_msg_id,
                event_type=ev_type,
                course=clean_course(item.course),
                title=clean_title,
                date=norm_date,
                start_time=norm_start,
                end_time=norm_end,
                location_or_link=clean_optional_text(item.location_or_link),
                notes=(item.notes or "").strip(),
                raw_text=raw_summary,
                is_urgent=item.is_urgent,
                is_done=False,
                message_date=ref_date,
                source=source,
                created_at=now_iso,
            )
        )
    return events
