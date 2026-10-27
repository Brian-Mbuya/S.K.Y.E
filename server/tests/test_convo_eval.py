"""The conversation slice of the message evals (2026-10-27): well formed, scored as documented."""

from evals.messages.convo import load, plan_right, problems, reachable, visible


def test_the_convo_set_is_well_formed() -> None:
    chats = load()
    assert chats
    assert problems(chats) == []


def test_his_own_lines_are_hidden_from_a_notification_reader() -> None:
    chats = load()
    for c in chats:
        assert all(ln["from"] != "me" for ln in visible(c, mine=False))
    # Some plans only his own words hold: that gap is what the slice measures.
    assert any(not reachable(c) for c in chats)


def test_a_plan_is_scored_on_its_day_and_clock_with_slack() -> None:
    want = {"date": "2026-10-22", "time": "13:55", "by": "them"}
    assert plan_right(want, {"date": "2026-10-22", "time": "14:00"}) == (True, True, True)
    assert plan_right(want, {"date": "2026-10-22", "time": "15:00"}) == (True, True, False)
    assert plan_right(want, None) == (False, False, False)
    assert plan_right(None, None) == (True, True, True)
    assert plan_right(None, {"date": "2026-10-22"})[0] is False
