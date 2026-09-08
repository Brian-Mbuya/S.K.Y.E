# RAG evaluation — jarvis-school-rag-papers

40 case(s), k=6.

| Metric | Score | | What a miss means |
|---|---|---|---|
| Retrieval hit@k | 82% | 23/28 | the right page was never fetched — chunking or embeddings |
| Key-point coverage | 95% | 56/59 | the page was fetched but the answer did not say it — prompting |
| Citation correctness | 39% | 11/28 | answer cited a page that is not the source — the worst failure |
| Abstention | 100% | 12/12 | answered a question the material cannot support |

Key-point coverage is judged by a model, not by string matching, so it is an estimate. The other three are mechanical.

## Cases needing attention (18)

- **a000** — What are the scheduling details and duration for the COSC 434 exam?
  - retrieval missed; cited ['COSC 434.pdf p.1', 'COSC 434 (2).pdf p.1']; 1/2 points
  - retrieved: COSC 434.pdf p.1, COSC 434 (3).pdf p.2, COSC 434 (2).pdf p.2, COSC 434 (2).pdf p.1, COSC 434.pdf p.2, COSC 434 (3).pdf p.1
- **a001** — What are the instructions for answering questions and the point value for Question 1?
  - cited ['COSC 434 Exam Draft.pdf p.1', 'COSC 434 (1).pdf p.1', 'COSC 434 (2).pdf p.1', 'COSC 434.pdf p.1']
  - retrieved: COSC 434 Exam Draft.pdf p.1, COSC 434 (1).pdf p.1, COSC 434 (2).pdf p.1, JARVIS_SCHOOL_ROADMAP.md p.1, COSC 434 (3).pdf p.1, COSC 434.pdf p.1
- **a010** — What are the requirements and total marks available for Section B of the exam?
  - cited ['COSC 434 Exam Draft.pdf p.1', 'COSC 434 (1).pdf p.2']
  - retrieved: COSC 434.pdf p.1, COSC 434 (2).pdf p.1, COSC 434 (3).pdf p.1, COSC 434 Exam Draft.pdf p.1, COSC 434 (1).pdf p.2, COSC 434 Exam Draft.pdf p.2
- **a011** — What broad computer science topics are covered in the questions on page 2 of this exam paper?
  - cited ['COSC 434 (1).pdf p.2', 'COSC 434 (2).pdf p.2', 'COSC 434 (3).pdf p.2']
  - retrieved: COSC 434 (3).pdf p.1, COSC 434 (2).pdf p.1, COSC 434.pdf p.1, COSC 434 (1).pdf p.2, COSC 434 (2).pdf p.2, COSC 434 (3).pdf p.2
- **a020** — What is the total mark allocation for Question Five, and how is it distributed across its subsections?
  - retrieval missed; cited ['COSC 434.pdf p.2', 'COSC 434 Exam Draft.pdf p.2']; 1/2 points
  - retrieved: COSC 434 (2).pdf p.2, COSC 434 (3).pdf p.2, COSC 434.pdf p.2, JARVIS_SCHOOL_ROADMAP.md p.13, COSC 434 Exam Draft.pdf p.2, JARVIS_SCHOOL_ROADMAP.md p.15
- **a021** — Which exam paper is this page from and what is the final question presented?
  - retrieval missed; cited ['COSC 434 (2).pdf p.2', 'COSC 434.pdf p.2', 'COSC 434 (2).pdf p.1', 'COSC 434.pdf p.1']
  - retrieved: JARVIS_SCHOOL_ROADMAP.md p.15, COSC 434 (2).pdf p.2, JARVIS_SCHOOL_ROADMAP.md p.13, COSC 434.pdf p.2, COSC 434 (2).pdf p.1, COSC 434.pdf p.1
- **a030** — What are the scheduled date and time duration for the COSC 434 exam?
  - cited ['COSC 434.pdf p.1', 'COSC 434 (2).pdf p.1', 'COSC 434 (1).pdf p.1', 'COSC 434 (3).pdf p.1']
  - retrieved: COSC 434.pdf p.1, COSC 434 (2).pdf p.1, COSC 434 (1).pdf p.1, COSC 434 (2).pdf p.2, COSC 434 (3).pdf p.2, COSC 434 (3).pdf p.1
- **a031** — How is the mark distribution structured for the exam sections in this paper?
  - cited ['COSC 434 (2).pdf p.2', 'COSC 434.pdf p.1']
  - retrieved: JARVIS_SCHOOL_ROADMAP.md p.15, COSC 434 (2).pdf p.2, COSC 434.pdf p.1, JARVIS_SCHOOL_ROADMAP.md p.13, COSC 434 (2).pdf p.1, COSC 434 (3).pdf p.2
- **a040** — How many marks are assigned to Questions Three, Four, and Five in this exam paper?
  - cited ['COSC 434 Exam Draft.pdf p.2']
  - retrieved: COSC 434 Exam Draft.pdf p.2, JARVIS_SCHOOL_ROADMAP.md p.15, COSC 434 Exam Draft.pdf p.1, COSC 434 (2).pdf p.2, COSC 434 (3).pdf p.2, COSC 434 (1).pdf p.2
- **a041** — What are some of the technical topics covered in the questions on this page?
  - cited ['COSC 434 (2).pdf p.2', 'COSC 434.pdf p.2', 'COSC 434 (1).pdf p.2', 'COSC 434 (3).pdf p.1']
  - retrieved: JARVIS_SCHOOL_ROADMAP.md p.15, JARVIS_SCHOOL_ROADMAP.md p.14, COSC 434 (2).pdf p.2, COSC 434.pdf p.2, COSC 434 (1).pdf p.2, COSC 434 (3).pdf p.1
- **a070** — What are the instructions and time duration for the COSC 434 exam?
  - retrieval missed; cited ['COSC 434.pdf p.1', 'COSC 434 (1).pdf p.1', 'COSC 434 (2).pdf p.1']
  - retrieved: COSC 434.pdf p.1, COSC 434 (2).pdf p.2, COSC 434 (3).pdf p.2, COSC 434 (1).pdf p.1, COSC 434 (2).pdf p.1, COSC 434.pdf p.2
- **a071** — How are the marks distributed across the sections of this exam paper?
  - retrieval missed; cited ['COSC 434.pdf p.1', 'COSC 434 (1).pdf p.2']
  - retrieved: JARVIS_SCHOOL_ROADMAP.md p.15, COSC 434 (3).pdf p.1, COSC 434.pdf p.1, COSC 434 (2).pdf p.1, COSC 434 (2).pdf p.2, COSC 434 (1).pdf p.2
- **a081** — What are the primary topics covered across questions three, four, and five of the exam?
  - cited ['COSC 434.pdf p.2', 'COSC 434 Exam Draft.pdf p.2']
  - retrieved: COSC 434.pdf p.2, COSC 434 (2).pdf p.2, COSC 434 (3).pdf p.2, COSC 434 Exam Draft.pdf p.2, JARVIS_SCHOOL_ROADMAP.md p.13, JARVIS_SCHOOL_ROADMAP.md p.15
- **a090** — What are the logistics and course details for the provided examination paper?
  - cited ['COSC 434.pdf p.1', 'COSC 434 (2).pdf p.1']
  - retrieved: COSC 434.pdf p.1, JARVIS_SCHOOL_ROADMAP.md p.15, COSC 434 (2).pdf p.1, JARVIS_SCHOOL_ROADMAP.md p.13, Screenshot_20260908-091548.jpg p.1, COSC 434 (2).pdf p.2
- **a091** — What is the structure and marking scheme of the COSC 434 examination paper?
  - cited ['COSC 434 (2).pdf p.2', 'COSC 434 (3).pdf p.2', 'COSC 434.pdf p.2', 'COSC 434.pdf p.1']
  - retrieved: COSC 434 (2).pdf p.2, COSC 434 (3).pdf p.2, COSC 434.pdf p.2, COSC 434.pdf p.1, COSC 434 (2).pdf p.1, Screenshot_20260908-091548.jpg p.1
- **a100** — What is the point distribution for the final three questions on the exam paper?
  - cited ['COSC 434.pdf p.2', 'COSC 434 (2).pdf p.2', 'COSC 434 (3).pdf p.2']
  - retrieved: JARVIS_SCHOOL_ROADMAP.md p.15, COSC 434.pdf p.2, COSC 434 (2).pdf p.2, COSC 434 (3).pdf p.2, JARVIS_SCHOOL_ROADMAP.md p.13, Screenshot_20260908-091548.jpg p.1
- **a101** — Which strategies must be explained in part (c) of Question Four?
  - cited ['COSC 434.pdf p.2', 'COSC 434 (1).pdf p.2']
  - retrieved: COSC 434.pdf p.2, COSC 434 (3).pdf p.2, COSC 434 (2).pdf p.2, COSC 434 (1).pdf p.2, COSC 434 (1).pdf p.1, COSC 434 Exam Draft.pdf p.1
- **a131** — Where should the product brief and the roadmap file be saved?
  - 1/2 points
  - retrieved: JARVIS_SCHOOL_ROADMAP.md p.1, JARVIS_SCHOOL_ROADMAP.md p.1, Screenshot_20260908-091548.jpg p.1, COSC 434 (1).pdf p.1, COSC 434 Exam Draft.pdf p.1, COSC 434 (3).pdf p.1
