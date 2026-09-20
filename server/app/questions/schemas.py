"""Pydantic contracts for question extraction, correction, and the F1 eval."""

from __future__ import annotations

from datetime import datetime

from pydantic import BaseModel, Field


class ExtractedQuestion(BaseModel):
    """One question as the model reads it out of a past paper. Structured output."""

    number: str = Field(default="", description="Question label as printed, e.g. '1', '1a', 'Q3'.")
    text: str = Field(description="The full question text, verbatim, without the answer.")
    marks: int | None = Field(default=None, description="Marks/points if shown, else null.")


class ExtractedQuestions(BaseModel):
    questions: list[ExtractedQuestion] = Field(default_factory=list)


class QuestionOut(BaseModel):
    id: str
    document_id: str
    number: str
    text: str
    marks: int | None = None
    page_no: int | None = None
    verified_by_user: bool
    created_at: datetime


class DeckQuestionOut(QuestionOut):
    """One card in the verification deck: the question with where it came from."""

    course_code: str | None = None
    document_name: str | None = None


class VerifyBatchIn(BaseModel):
    ids: list[str] = Field(min_length=1, max_length=500)


class VerifyBatchOut(BaseModel):
    verified: int
    remaining: int


class ExtractResponse(BaseModel):
    document_id: str
    extracted: int
    questions: list[QuestionOut]


class QuestionUpdate(BaseModel):
    """A human correction. Any field left None is unchanged; applying it verifies
    the question (the data-integrity gate for analytics)."""

    number: str | None = None
    text: str | None = None
    marks: int | None = None


class GeneratedQuestionOut(BaseModel):
    id: str
    number: str
    text: str
    marks: int | None = None
    difficulty: str | None = None


class PracticePaperResponse(BaseModel):
    course_id: str
    grounded: bool
    generated: int
    total_marks: int
    difficulty_distribution: dict[str, int]
    note: str
    questions: list[GeneratedQuestionOut]
