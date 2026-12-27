import base64
import io
import json
from datetime import datetime, timedelta, timezone
from typing import List, Optional
import httpx
from google import genai
from google.genai import types
from pydantic import BaseModel, Field

from models import StudyEvent, set_config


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
        description="True if the message, image, or document contains lectures, exams, assignments, schedules, or academic announcements."
    )
    items: List[ExtractedStudyItem] = Field(
        default_factory=list,
        description="All extracted events/lectures/exams (can be multiple when analyzing a timetable image or PDF).",
    )


def _extract_pdf_text(file_bytes: Optional[bytes]) -> str:
    if not file_bytes:
        return ""
    try:
        from pypdf import PdfReader

        reader = PdfReader(io.BytesIO(file_bytes))
        chunks: List[str] = []
        for page in reader.pages[:15]:
            txt = page.extract_text() or ""
            if txt.strip():
                chunks.append(txt.strip())
        joined = "\n".join(chunks)
        return joined[:14000]
    except Exception:
        return ""


def _build_prompt(channel_title: str, ref_date: str, text: str, file_name: Optional[str]) -> str:
    now_yemen = datetime.now(timezone.utc) + timedelta(hours=3)
    today_yemen = now_yemen.strftime("%Y-%m-%d")
    in_5_days_yemen = (now_yemen + timedelta(days=5)).strftime("%Y-%m-%d")
    prompt = (
        f"أنت مساعد دراسي ذكي. حلل المحتوى التالي الوارد من قناة تليجرام الدراسية '{channel_title}'.\n"
        f"تاريخ اليوم الحالي (بتوقيت اليمن): {today_yemen}\n"
        f"نطاق الأولوية العاجلة القريب (3 إلى 5 أيام): من {today_yemen} إلى {in_5_days_yemen}\n"
        f"تاريخ ووقت إرسال الرسالة المرجعي: {ref_date}\n"
        "قد يحتوي المحتوى على نص أو صورة (مثل صورة جدول محاضرات/اختبارات/سبورة) أو ملف PDF/مستند.\n"
        "استخرج جميع المواعيد والمهام الدراسية: محاضرات (lecture)، امتحانات/كويزات/جداول اختبارات (exam)، تكاليف/واجبات (assignment)، تأجيل/إلغاء/تغيير قاعة (cancellation)، أو مهام وإعلانات مهمة يجب أن يعلم بها الطالب (announcement).\n"
        "إذا كانت الصورة أو الملف يحتويان على جدول من عدة محاضرات أو امتحانات فأدرج كل موعد كعنصر مستقل داخل items.\n"
        "إذا ذُكر يوم نسبي مثل (غداً، اليوم، الأحد القادم، هذا الأسبوع) فاحسب التاريخ بصيغة YYYY-MM-DD بناءً على تاريخ إرسال الرسالة المرجعي.\n"
        f"اجعل is_urgent = true فقط إذا:\n"
        f"1) كان تاريخ الموعد بين {today_yemen} و {in_5_days_yemen} (خلال 3 إلى 5 أيام قادمة: جدول اختبارات، محاضرة قادمة، تكليف، تأجيل، أو مهمة يرى المساعد أن الطالب يجب أن ينتبه لها)، أو\n"
        f"2) كانت مهمة/تغيير عاجل بدون تاريخ واضح يمس الدراسة حالياً.\n"
        f"أما المواعيد القديمة التي فات تاريخها قبل {today_yemen} أو الأبعد من {in_5_days_yemen} فاجعل is_urgent = false دائماً.\n"
        "إذا كان المحتوى مجرد دردشة غير دراسية فاجعل is_study_related = false و items فارغة.\n"
        "أعد JSON فقط يطابق هذا الشكل: "
        '{"is_study_related": bool, "items": [{"event_type": "lecture|exam|assignment|cancellation|announcement", '
        '"course": "اسم المادة", "title": "عنوان مختصر", "date": "YYYY-MM-DD|null", '
        '"start_time": "HH:MM|null", "end_time": "HH:MM|null", "location_or_link": "المكان|null", '
        '"notes": "ملخص", "is_urgent": bool}]}\n'
    )
    if file_name:
        prompt += f"اسم الملف المرفق: {file_name}\n"
    if text and text.strip():
        prompt += f"\nنص الرسالة / المستند:\n{text}"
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


def _call_gemini(
    api_key: str,
    prompt: str,
    file_bytes: Optional[bytes],
    mime_type: Optional[str],
) -> ExtractedStudyBundle:
    client = genai.Client(api_key=api_key, http_options={"timeout": 20_000})
    contents: list = [prompt]
    if file_bytes is not None and mime_type is not None:
        contents.append(types.Part.from_bytes(data=file_bytes, mime_type=mime_type))

    last_err = None
    for model_name in ("gemini-3.5-flash-lite", "gemini-3.1-flash-lite", "gemini-helium"):
        try:
            response = client.models.generate_content(
                model=model_name,
                contents=contents,
                config=types.GenerateContentConfig(
                    response_mime_type="application/json",
                    response_schema=ExtractedStudyBundle,
                    temperature=0.1,
                ),
            )
            return ExtractedStudyBundle(**json.loads(response.text))
        except Exception as exc:
            last_err = exc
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
) -> ExtractedStudyBundle:
    is_image = bool(file_bytes and mime_type and mime_type.startswith("image/"))
    if is_image and file_bytes is not None and mime_type is not None:
        b64 = base64.b64encode(file_bytes).decode("ascii")
        user_content: object = [
            {"type": "text", "text": prompt},
            {"type": "image_url", "image_url": {"url": f"data:{mime_type};base64,{b64}"}},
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
    with httpx.Client(timeout=20.0) as http:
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
                return ExtractedStudyBundle(**_extract_json_block(content))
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
) -> List[StudyEvent]:
    has_text = bool(text and text.strip())
    has_media = bool(file_bytes and mime_type)
    if not has_text and not has_media:
        return []

    ref_date = message_date_iso or datetime.now().strftime("%Y-%m-%d %H:%M")
    prompt = _build_prompt(channel_title, ref_date, text, file_name)
    is_image = bool(mime_type and mime_type.startswith("image/"))
    is_pdf = mime_type == "application/pdf"

    bundle: Optional[ExtractedStudyBundle] = None
    provider_used: Optional[str] = None
    errors: List[str] = []

    if api_key and api_key.strip():
        try:
            bundle = _call_gemini(api_key.strip(), prompt, file_bytes, mime_type)
            provider_used = "Gemini"
        except Exception as exc:
            errors.append(str(exc))

    fallback_prompt = prompt
    fallback_has_text = has_text
    if bundle is None and not is_image and file_bytes:
        extracted_doc_text = ""
        if is_pdf:
            extracted_doc_text = _extract_pdf_text(file_bytes)
        elif mime_type and mime_type.startswith("text/"):
            extracted_doc_text = file_bytes.decode("utf-8", errors="ignore")[:14000]
        if extracted_doc_text.strip():
            fallback_prompt = _build_prompt(
                channel_title,
                ref_date,
                f"{text}\n\n[محتوى الملف المستخرج]:\n{extracted_doc_text}".strip(),
                file_name,
            )
            fallback_has_text = True

    # Fallback to Groq (supports text, extracted PDFs, and images via Llama 4 Scout)
    if bundle is None and groq_api_key and groq_api_key.strip() and (fallback_has_text or is_image):
        groq_models = (
            ("meta-llama/llama-4-scout-17b-16e-instruct",)
            if is_image
            else ("llama-3.3-70b-versatile", "llama-3.1-8b-instant")
        )
        try:
            bundle = _call_openai_compat(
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

    # Fallback to OpenRouter (free vision, text, and extracted PDF text models)
    if bundle is None and openrouter_api_key and openrouter_api_key.strip() and (fallback_has_text or is_image):
        or_models = (
            ("google/gemma-3-27b-it:free", "openrouter/free")
            if is_image
            else ("meta-llama/llama-3.3-70b-instruct:free", "openrouter/free")
        )
        try:
            bundle = _call_openai_compat(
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
        except Exception:
            pass

    if bundle is None:
        if errors:
            raise RuntimeError(" | ".join(errors))
        raise RuntimeError("لم يتم توفير أي مفتاح ذكاء اصطناعي صالح (Gemini أو Groq أو OpenRouter)")

    if not bundle.is_study_related or not bundle.items:
        return []

    raw_summary = text.strip() if has_text else f"[مرفق: {file_name or mime_type}]"
    events: List[StudyEvent] = []
    for idx, item in enumerate(bundle.items):
        unique_msg_id = message_id * 100 + idx if len(bundle.items) > 1 else message_id
        events.append(
            StudyEvent(
                channel_id=channel_id,
                channel_title=channel_title,
                message_id=unique_msg_id,
                event_type=item.event_type,
                course=item.course or "عام",
                title=item.title or "إشعار دراسي",
                date=item.date,
                start_time=item.start_time,
                end_time=item.end_time,
                location_or_link=item.location_or_link,
                notes=item.notes,
                raw_text=raw_summary,
                is_urgent=item.is_urgent,
            )
        )
    return events
