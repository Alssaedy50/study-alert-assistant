import os
import tempfile
from datetime import timedelta

# Isolate local JSON storage before importing models
_tmp = tempfile.NamedTemporaryFile(suffix=".json", delete=False)
_tmp.close()
os.environ["STUDY_DB_PATH"] = _tmp.name

import ai_analyzer  # noqa: E402
import models  # noqa: E402
import telegram_service  # noqa: E402


def run_tests():
    # Force local JSON fallback for tests
    models._FS_UNAVAILABLE = True
    models.init_db()

    # 1. Null-like cleanup & course normalization
    assert models.clean_course("null") == "عام"
    assert models.clean_course("غير محدد") == "عام"
    assert models.clean_course("Pharmacology") == "Pharmacology"
    assert models.clean_optional_text("null") is None
    assert models.clean_optional_text("قاعة 18") == "قاعة 18"

    # 2. Noise filter
    assert models.is_likely_noise_text("تفريغ المحاضرة الثالثة - Antiarrhythmic Drugs", "", "lecture") is True
    assert models.is_likely_noise_text("دمج تفريغات علم وظائف الأعضاء", "", "announcement") is True
    assert models.is_likely_noise_text("صور سلايدات اختبار الباثولوجي العملي", "", "announcement") is True
    assert models.is_likely_noise_text("إعلان أسماء المطرودين من الاختبار", "", "announcement") is True
    assert models.is_likely_noise_text("اختبار التشريح العملي", "", "exam") is False
    assert models.is_likely_noise_text("محاضرة فسيولوجي", "", "lecture") is False

    # 3. Document pre-skip filter
    assert telegram_service._should_skip_document("تفريغ_المحاضرة_3.pdf", "") is True
    assert telegram_service._should_skip_document("slides_cardio.pdf", "صور سلايدات للمراجعة") is True
    assert telegram_service._should_skip_document("جدول_الاختبارات.pdf", "") is False
    assert telegram_service._should_skip_document("notes.pdf", "تأجيل الاختبار مهم") is False

    # 4. Date/time normalization
    assert ai_analyzer._normalize_date("2026/12/31") == "2026-12-31"
    assert ai_analyzer._normalize_date("٢٠٢٧-٠١-٠٥") == "2027-01-05"
    assert ai_analyzer._normalize_date("null") is None
    assert ai_analyzer._normalize_time("٢:٣٠ م") == "14:30"
    assert ai_analyzer._normalize_time("8:30 ص") == "08:30"

    # 5. Manual create, update, done toggle, noise filtering, stale undated expiry
    manual = models.create_manual_event(
        models.ManualEventPayload(
            event_type="exam",
            course="باثولوجي",
            title="اختبار عملي",
            date=(models.yemen_now() + timedelta(days=2)).strftime("%Y-%m-%d"),
            start_time="10:00",
            location_or_link="قاعة 18",
            is_urgent=True,
        )
    )
    assert manual.id is not None and manual.source == "manual"

    # Save legacy noise item & stale undated item
    models.save_event(
        models.StudyEvent(
            channel_id=10,
            message_id=1,
            event_type="lecture",
            course="Pharmacology",
            title="تفريغ المحاضرة الثالثة",
        )
    )
    old_msg_date = (models.yemen_now() - timedelta(days=5)).isoformat(timespec="seconds")
    models.save_event(
        models.StudyEvent(
            channel_id=10,
            message_id=2,
            event_type="exam",
            course="null",
            title="اختبار قديم بدون تاريخ",
            is_urgent=True,
            message_date=old_msg_date,
        )
    )
    fresh_msg_date = (models.yemen_now() - timedelta(hours=3)).isoformat(timespec="seconds")
    models.save_event(
        models.StudyEvent(
            channel_id=10,
            message_id=3,
            event_type="exam",
            course="أنسجة",
            title="اختبار اليوم",
            start_time="10:00",
            is_urgent=True,
            message_date=fresh_msg_date,
        )
    )

    # Legacy record without message_date or created_at must not get stuck in Urgent
    models.save_event(
        models.StudyEvent(
            channel_id=10,
            message_id=4,
            event_type="exam",
            course="أنسجة",
            title="تعليمات قديمة بدون تاريخ إرسال",
            is_urgent=True,
        )
    )
    # Simulate legacy record lacking created_at in storage
    st = models._read_local_state()
    for e in st["events"]:
        if e.get("message_id") == 4:
            e["created_at"] = None
            e["message_date"] = None
    models._write_local_state(st)

    events = models.list_events()
    titles = [e.title for e in events]
    assert "تفريغ المحاضرة الثالثة" not in titles, f"Noise leaked: {titles}"
    old_item = next(e for e in events if e.title == "اختبار قديم بدون تاريخ")
    assert old_item.is_urgent is False, "Stale undated exam must expire from Urgent"
    assert old_item.course == "عام", "Literal null course must clean to عام"
    legacy_item = next(e for e in events if e.title == "تعليمات قديمة بدون تاريخ إرسال")
    assert legacy_item.is_urgent is False, "Legacy undated item without timestamps must not stay urgent"
    fresh_item = next(e for e in events if e.title == "اختبار اليوم")
    assert fresh_item.is_urgent is True, "Fresh undated exam should remain urgent"

    # Edit & toggle done
    updated = models.update_event(manual.id, {"location_or_link": "قاعة 20", "is_done": True})
    assert updated is not None and updated.location_or_link == "قاعة 20" and updated.is_done is True

    events_after = models.list_events()
    assert events_after[-1].id == manual.id and events_after[-1].is_urgent is False

    # Cleanup noise deletes transcript from storage
    removed = models.cleanup_noise_events()
    assert removed == 1, f"Expected 1 removed, got {removed}"

    # Verify prompt resolves weekdays from message date, not today
    prompt = ai_analyzer._build_prompt(
        channel_title="قناة الطب",
        ref_date="2026-12-20T09:00:00+03:00",
        text="الاختبار غداً الساعة 10:00",
        file_name=None,
        reply_context="[2026-12-20 08:30] اختبار مادة الفسيولوجي",
        recent_context="[2026-12-19 20:00] تنبيه بموعد العملي",
    )
    assert "2026-12-20" in prompt and "2026-12-21" in prompt
    assert "الرسالة التي تم الرد عليها" in prompt
    assert "تفريغات المحاضرات" in prompt

    os.unlink(_tmp.name)
    print("ALL_BACKEND_TESTS_PASSED")


if __name__ == "__main__":
    run_tests()
