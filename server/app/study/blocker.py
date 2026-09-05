"""A greedy time-blocker (deliberately no solver, per V3).

Fill each free slot with as many due reviews as fit, in due-date order, until the
slots or the queue run out. Simple, explainable, good enough — an optimiser is a
non-goal.
"""

from __future__ import annotations

from datetime import datetime, timedelta

from app.study.schemas import DueReview, StudyBlock, StudyPlan


def build_study_plan(
    due: list[DueReview],
    free_slots: list[tuple[datetime, datetime]],
    *,
    minutes_per_question: int = 5,
) -> StudyPlan:
    minutes_per_question = max(1, minutes_per_question)
    queue = list(due)
    blocks: list[StudyBlock] = []
    for start, end in free_slots:
        if not queue:
            break
        capacity = int((end - start).total_seconds() // 60 // minutes_per_question)
        if capacity <= 0:
            continue
        assigned = queue[:capacity]
        queue = queue[capacity:]
        block_end = start + timedelta(minutes=minutes_per_question * len(assigned))
        blocks.append(
            StudyBlock(
                start=start,
                end=block_end,
                question_ids=[review.question_id for review in assigned],
            )
        )
    return StudyPlan(blocks=blocks, unscheduled=len(queue))
