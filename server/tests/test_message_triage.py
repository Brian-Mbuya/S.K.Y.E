"""Which messages matter, by rule — no model, and the same answer every time."""

from __future__ import annotations

from app.messages.triage import IMPORTANT_AT, split_sender, triage

WA = "com.whatsapp"


def test_a_class_group_announcing_a_cat_is_a_deadline_with_a_capture_line() -> None:
    result = triage(
        WA, "COSC 434 Class 2026", "Class Rep: CAT on Friday 2pm, BSL303. Carry your ID."
    )
    assert result.important
    assert result.unit == "COSC 434"
    assert result.kind == "CAT"
    assert result.when == "Friday 2pm"
    assert result.suggested_capture == "COSC 434 CAT Friday 2pm"
    assert result.sender == "Class Rep" and result.group == "COSC 434 Class 2026"
    assert "says cat" in result.reasons


def test_a_venue_change_from_a_class_group_matters() -> None:
    result = triage(WA, "Year 4 CompSci", "Kelvin: Tomorrow's lecture moved to SRP B01A, 7am")
    assert result.important
    assert "about a class or venue" in result.reasons


def test_chat_from_a_friend_does_not() -> None:
    result = triage(WA, "Jane", "see you at the thing later 😂")
    assert not result.important
    assert result.suggested_capture is None


def test_media_and_group_housekeeping_are_noise() -> None:
    assert triage(WA, "COSC 434 Class 2026", "Rep: 📷 Photo").score == 0
    assert triage(WA, "COSC 434 Class 2026", "Rep: Sticker").score == 0
    assert (
        triage(WA, "COSC 434 Class 2026", "Rep: joined using this group's invite link").score == 0
    )
    assert triage(WA, "WhatsApp", "5 new messages").score == 0


def test_other_apps_are_not_read_here() -> None:
    assert triage("com.spotify.music", "Now playing", "CAT due tomorrow").score == 0


def test_an_important_message_with_no_deadline_shape_becomes_a_follow_up() -> None:
    result = triage(WA, "Mum", "Urgent, please reply about the fees payment today")
    assert result.important
    assert result.suggested_capture is not None
    assert result.suggested_capture.startswith("Reply to Mum:")


def test_known_units_keep_a_stray_code_from_mattering() -> None:
    with_units = triage(WA, "Jane", "ABCD 123 deadline tomorrow", known_units={"COSC 434"})
    assert with_units.unit is None
    assert with_units.important  # still: a deadline with a day


def test_split_sender_reads_whatsapp_group_shape() -> None:
    assert split_sender("Group", "Bob: hello") == ("Bob", "Group", "hello")
    assert split_sender("Bob", "hello there") == ("Bob", None, "hello there")
    assert split_sender("Bob", "Bob: hello") == ("Bob", None, "hello")


def test_the_threshold_is_named() -> None:
    assert IMPORTANT_AT == 3


def test_safaricom_is_not_a_person_to_reply_to() -> None:
    sms = "com.google.android.apps.messaging"
    result = triage(
        sms,
        "MPESA",
        "UIK8970J6K Confirmed. Ksh230.00 sent to Equity Paybill Account on 20/9/26 at 2:04 PM "
        "New M-PESA balance is Ksh315.40. Transaction cost, Ksh5.00.",
    )
    assert not result.important
    bank = triage(
        sms,
        "Equity Bank",
        "Confirmed. Payment of KES 230.00 to Account 0740833156 on 20/09/26 at 2:04 PM. "
        "Available balance KES 12.50",
    )
    assert not bank.important
