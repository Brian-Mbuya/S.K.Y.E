# RAG evaluation — jarvis-school-rag-papers

40 case(s), k=6.

| Metric | Score | | What a miss means |
|---|---|---|---|
| Retrieval hit@k | 100% | 28/28 | the right page was never fetched — chunking or embeddings |
| Key-point coverage | 98% | 58/59 | the page was fetched but the answer did not say it — prompting |
| Citation correctness | 89% | 25/28 | answer cited a page that is not the source — the worst failure |
| Abstention | 100% | 12/12 | answered a question the material cannot support |

Key-point coverage is judged by a model, not by string matching, so it is an estimate. The other three are mechanical.

## Cases needing attention (3)

### a010 — citation
*What are the requirements and total marks available for Section B of the exam?*

- expected source(s): COSC 434 (1).pdf p.2
- retrieved: COSC 434.pdf p.1, COSC 434 Exam Draft.pdf p.1, COSC 434 (2).pdf p.1, COSC 434 Exam Draft.pdf p.2, COSC 434 (1).pdf p.2, COSC 434 (1).pdf p.1
- cited: COSC 434 (1).pdf p.2, COSC 434.pdf p.1
- **unsupported citation(s):** COSC 434.pdf p.1
- key points: 2/2
- answer: The instructions for Section B require candidates to answer any two questions. Section B accounts for a total of 40 marks, with each question carrying 20 marks. In other sittings, such as the December 2023 exam, Section B similarly instructs candidates to answer any two questions, with Question Two worth 20 marks.

### a011 — citation
*According to COSC 434 (1).pdf, what broad computer science topics are covered by the questions on page 2?*

- expected source(s): COSC 434 (1).pdf p.2
- retrieved: COSC 434 (2).pdf p.2, COSC 434 (2).pdf p.1, COSC 434.pdf p.1, COSC 434.pdf p.2, COSC 434 (1).pdf p.2, COSC 434 (1).pdf p.1
- cited: COSC 434 (1).pdf p.2, COSC 434.pdf p.2
- **unsupported citation(s):** COSC 434.pdf p.2
- key points: 1/1
- answer: On page 2 of COSC 434 (1).pdf, Question Two covers component charts for component-based software systems, differences between Enterprise JavaBeans (EJB) and JavaBeans, local versus remote EJB object interfaces, and the design of a stateful session bean. Question Three on page 2 of COSC 434 (1).pdf covers applications using entity beans and session beans, Java CORBA components, the difference betwe

### a131 — citation, coverage
*Where should the product brief and the roadmap file be saved?*

- expected source(s): JARVIS_SCHOOL_ROADMAP.md p.1
- retrieved: JARVIS_SCHOOL_ROADMAP.md p.1, JARVIS_SCHOOL_ROADMAP.md p.10, JARVIS_SCHOOL_ROADMAP.md p.1, JARVIS_SCHOOL_ROADMAP.md p.13, JARVIS_SCHOOL_ROADMAP.md p.15, JARVIS_SCHOOL_ROADMAP.md p.6
- cited: nothing
- key points: 1/2
- answer: The passages state that the product brief is located at docs/JARVIS_SCHOOL_SPEC.md, but they do not specify where the roadmap file should be saved.
