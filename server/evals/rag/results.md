# RAG evaluation — jarvis-school-rag-papers

40 case(s), k=6.

| Metric | Score | | What a miss means |
|---|---|---|---|
| Retrieval hit@k | 93% | 26/28 | the right page was never fetched — chunking or embeddings |
| Key-point coverage | 92% | 54/59 | the page was fetched but the answer did not say it — prompting |
| Citation correctness | 64% | 18/28 | answer cited a page that is not the source — the worst failure |
| Abstention | 100% | 12/12 | answered a question the material cannot support |

Key-point coverage is judged by a model, not by string matching, so it is an estimate. The other three are mechanical.

## Cases needing attention (10)

### a001 — citation
*What are the instructions for answering questions and the point value for Question 1?*

- expected source(s): COSC 434 (1).pdf p.1, COSC 434 Exam Draft.pdf p.1
- retrieved: COSC 434 Exam Draft.pdf p.1, COSC 434 (1).pdf p.1, COSC 434 (2).pdf p.1, JARVIS_SCHOOL_ROADMAP.md p.1, COSC 434.pdf p.1, JARVIS_SCHOOL_ROADMAP.md p.2
- cited: COSC 434 Exam Draft.pdf p.1, COSC 434 (2).pdf p.1
- **unsupported citation(s):** COSC 434 (2).pdf p.1
- key points: 3/3
- answer: For the March 2021 exam papers, the general instructions state to answer Question 1 and any other two questions. For the September 2021 and December 2023 exam papers, the instructions specify to answer all questions in Section A and to answer any two questions from Section B. Question 1 is worth a total of 30 marks.

### a011 — citation
*What broad computer science topics are covered in the questions on page 2 of this exam paper?*

- expected source(s): COSC 434 (1).pdf p.2
- retrieved: COSC 434 (3).pdf p.1, COSC 434.pdf p.1, COSC 434 (1).pdf p.2, COSC 434 (2).pdf p.2, COSC 434 Exam Draft.pdf p.2, COSC 434.pdf p.2
- cited: COSC 434.pdf p.2, COSC 434 (1).pdf p.2, COSC 434 Exam Draft.pdf p.2
- **unsupported citation(s):** COSC 434.pdf p.2, COSC 434 Exam Draft.pdf p.2
- key points: 1/1
- answer: In COSC 434.pdf, page 2 covers CORBA and the CORBA Component Model (CCM), including communications between CCM components and the difference between Basic Object Adapter (BOA) and Portable Object Adapter (POA). It addresses virtual execution environments and intermediate representations, specifically comparing the Common Language Runtime (CLR) with the Java Virtual Machine (JVM), as well as Micros

### a020 — citation, coverage
*What is the total mark allocation for Question Five, and how is it distributed across its subsections?*

- expected source(s): COSC 434 (1).pdf p.3, COSC 434 Exam Draft.pdf p.2
- retrieved: COSC 434 (2).pdf p.2, COSC 434.pdf p.2, JARVIS_SCHOOL_ROADMAP.md p.13, COSC 434 Exam Draft.pdf p.2, JARVIS_SCHOOL_ROADMAP.md p.15, COSC 434.pdf p.1
- cited: COSC 434.pdf p.2, COSC 434 Exam Draft.pdf p.2
- **unsupported citation(s):** COSC 434.pdf p.2
- key points: 1/2
- answer: In COSC 434.pdf, Question Five has a total mark allocation of 20 marks. The marks in COSC 434.pdf are distributed as 6 marks for part (a), 6 marks for part (b), and 8 marks for part (c). In COSC 434 Exam Draft.pdf, Question Five also has a total allocation of 20 marks, but the distribution across subsections differs. In COSC 434 Exam Draft.pdf, the marks are divided into four subsections: 6 marks 

### a021 — retrieval, citation, coverage
*Which exam paper is this page from and what is the final question presented?*

- expected source(s): COSC 434 (1).pdf p.3
- retrieved: JARVIS_SCHOOL_ROADMAP.md p.15, COSC 434 (2).pdf p.2, JARVIS_SCHOOL_ROADMAP.md p.13, COSC 434.pdf p.2, COSC 434 (2).pdf p.1, COSC 434.pdf p.1
- cited: COSC 434 (2).pdf p.1, COSC 434.pdf p.1, COSC 434 (2).pdf p.2
- **unsupported citation(s):** COSC 434 (2).pdf p.1, COSC 434.pdf p.1, COSC 434 (2).pdf p.2
- key points: 1/2
- answer: The examination paper COSC 434 (2).pdf is for "COSC 434: Component Based Architectures" for the Bachelor of Science in Computer Science, dated Tuesday, September 21, 2021. The examination paper COSC 434.pdf is for "COSC 434: Component Based Architectures" for the Bachelor of Science in Applied Computer Science, dated Monday, December 11, 2023. On page 2 of the paper, the final question presented i

### a031 — citation, coverage
*According to COSC 434 (2).pdf, how is the mark distribution structured across the sections?*

- expected source(s): COSC 434 (2).pdf p.1, COSC 434 (2).pdf p.2
- retrieved: COSC 434 (2).pdf p.2, Screenshot_20260908-091548.jpg p.1, COSC 434 (3).pdf p.1, COSC 434.pdf p.2, COSC 434 (1).pdf p.2, COSC 434.pdf p.1
- cited: nothing
- key points: 0/2
- answer: The provided passages only include page 2 of COSC 434 (2).pdf, which does not contain the section breakdown or overall mark distribution across sections.

### a041 — citation
*What are some of the technical topics covered in the questions on this page?*

- expected source(s): COSC 434 (2).pdf p.2, COSC 434 (3).pdf p.2
- retrieved: JARVIS_SCHOOL_ROADMAP.md p.15, JARVIS_SCHOOL_ROADMAP.md p.14, COSC 434 (2).pdf p.2, COSC 434.pdf p.2, COSC 434 (1).pdf p.2, COSC 434 (3).pdf p.1
- cited: COSC 434 (2).pdf p.2, COSC 434 (1).pdf p.2, COSC 434 (3).pdf p.1
- **unsupported citation(s):** COSC 434 (1).pdf p.2, COSC 434 (3).pdf p.1
- key points: 1/1
- answer: The questions cover Enterprise JavaBeans (EJB), including how an EJB container operates. They address CORBA and CORBA Component Model (CCM) communication, as well as the differences between Basic Object Adapter (BOA) and Portable Object Adapter (POA). Runtime environments and intermediate code are tested through comparisons between the Common Language Runtime (CLR) and Java Virtual Machine (JVM), 

### a070 — citation
*What are the instructions and time duration for the COSC 434 exam?*

- expected source(s): COSC 434 Exam Draft.pdf p.1, COSC 434 (1).pdf p.1
- retrieved: COSC 434.pdf p.1, COSC 434 (2).pdf p.2, COSC 434 (1).pdf p.1, COSC 434 (2).pdf p.1, COSC 434 Exam Draft.pdf p.1, COSC 434.pdf p.2
- cited: COSC 434.pdf p.1, COSC 434 (1).pdf p.1
- **unsupported citation(s):** COSC 434.pdf p.1
- key points: 2/2
- answer: The time duration for the COSC 434 examination is 2 hours. The general instructions require students to answer Question 1 and any other two questions. Alternatively, the paper is structured into Section A, where all questions are compulsory, and Section B, where candidates must answer any two questions.

### a071 — retrieval, citation
*How are the marks distributed across the sections of this exam paper?*

- expected source(s): COSC 434 Exam Draft.pdf p.1
- retrieved: JARVIS_SCHOOL_ROADMAP.md p.15, COSC 434 (3).pdf p.1, COSC 434.pdf p.1, COSC 434 Exam Draft.pdf p.2, COSC 434 (2).pdf p.2, COSC 434 (1).pdf p.2
- cited: COSC 434.pdf p.1, COSC 434 (1).pdf p.2
- **unsupported citation(s):** COSC 434.pdf p.1, COSC 434 (1).pdf p.2
- key points: 2/2
- answer: Section A is compulsory and consists of Question One, which carries 30 marks. Section B carries 40 marks in total, requiring candidates to answer any two questions worth 20 marks each.

### a081 — citation
*What are the primary topics covered across questions three, four, and five of the exam?*

- expected source(s): COSC 434 Exam Draft.pdf p.2
- retrieved: COSC 434 Exam Draft.pdf p.2, COSC 434.pdf p.2, COSC 434 (2).pdf p.2, JARVIS_SCHOOL_ROADMAP.md p.13, COSC 434 Exam Draft.pdf p.1, JARVIS_SCHOOL_ROADMAP.md p.15
- cited: COSC 434 Exam Draft.pdf p.2, COSC 434.pdf p.2
- **unsupported citation(s):** COSC 434.pdf p.2
- key points: 3/3
- answer: In the exam draft (COSC 434 Exam Draft.pdf), Question Three focuses on designing an on-line auction application using entity and session beans, designing a Java CORBA calculator component, contrasting BOA and POA, and explaining CCM packaging, assembling, and deployment. Question Four in the exam draft covers client design using asynchronous delegates, OSGi component infrastructure models (compone

### a131 — citation, coverage
*Where should the product brief and the roadmap file be saved?*

- expected source(s): JARVIS_SCHOOL_ROADMAP.md p.1
- retrieved: JARVIS_SCHOOL_ROADMAP.md p.1, JARVIS_SCHOOL_ROADMAP.md p.10, Screenshot_20260908-091548.jpg p.1, COSC 434 (1).pdf p.1, COSC 434 Exam Draft.pdf p.1, COSC 434 (3).pdf p.1
- cited: nothing
- key points: 1/2
- answer: The passages state that the product brief lives in docs/JARVIS_SCHOOL_SPEC.md, but they do not mention where the roadmap file should be saved.
