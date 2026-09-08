# RAG evaluation — jarvis-school-rag-papers

40 case(s), k=6.

| Metric | Score | | What a miss means |
|---|---|---|---|
| Retrieval hit@k | 89% | 25/28 | the right page was never fetched — chunking or embeddings |
| Key-point coverage | 93% | 55/59 | the page was fetched but the answer did not say it — prompting |
| Citation correctness | 54% | 15/28 | answer cited a page that is not the source — the worst failure |
| Abstention | 100% | 12/12 | answered a question the material cannot support |

Key-point coverage is judged by a model, not by string matching, so it is an estimate. The other three are mechanical.

## Cases needing attention (14)

### a000 — retrieval, citation, coverage
*What are the scheduling details and duration for the COSC 434 exam?*

- expected source(s): COSC 434 (1).pdf p.1
- retrieved: COSC 434.pdf p.1, COSC 434 (3).pdf p.2, COSC 434 (2).pdf p.2, COSC 434 (2).pdf p.1, COSC 434.pdf p.2, COSC 434 (3).pdf p.1
- cited: COSC 434.pdf p.1, COSC 434 (2).pdf p.1
- **unsupported citation(s):** COSC 434.pdf p.1, COSC 434 (2).pdf p.1
- key points: 1/2
- answer: The documents show two different exam sittings, though both specify a duration of 2 hours: - According to **COSC 434.pdf**, the exam was scheduled for **Monday, 11/12/2023, from 2:30 P.M. to 4:30 P.M.** - According to **COSC 434 (2).pdf**, the exam was scheduled for **Tuesday, 21/09/2021, from 8:30 A.M. to 10:30 A.M.**

### a001 — citation
*What are the instructions for answering questions and the point value for Question 1?*

- expected source(s): COSC 434 (1).pdf p.1, COSC 434 Exam Draft.pdf p.1
- retrieved: COSC 434 Exam Draft.pdf p.1, COSC 434 (1).pdf p.1, COSC 434 (2).pdf p.1, JARVIS_SCHOOL_ROADMAP.md p.1, COSC 434 (3).pdf p.1, COSC 434.pdf p.1
- cited: COSC 434 Exam Draft.pdf p.1, COSC 434.pdf p.1
- **unsupported citation(s):** COSC 434.pdf p.1
- key points: 3/3
- answer: The point value for Question 1 is **30 Marks** across all exam papers. The instructions vary slightly depending on the sitting: * **March 2021 exams:** "Answer Question 1 and Any Other Two." * **September 2021 and December 2023 exams:** Section A instructs to "Answer all questions in this section" (with Question 1 being the only question in Section A), and Section B instructs to "Answer any TWO qu

### a010 — citation
*What are the requirements and total marks available for Section B of the exam?*

- expected source(s): COSC 434 (1).pdf p.2
- retrieved: COSC 434.pdf p.1, COSC 434 (2).pdf p.1, COSC 434 (3).pdf p.1, COSC 434 Exam Draft.pdf p.1, COSC 434 (1).pdf p.2, COSC 434 Exam Draft.pdf p.2
- cited: COSC 434 Exam Draft.pdf p.1
- **unsupported citation(s):** COSC 434 Exam Draft.pdf p.1
- key points: 2/2
- answer: For Section B, the requirement is to answer (or attempt) any two questions, for a total of 40 marks available (each question is worth 20 marks).

### a011 — citation
*What broad computer science topics are covered in the questions on page 2 of this exam paper?*

- expected source(s): COSC 434 (1).pdf p.2
- retrieved: COSC 434 (3).pdf p.1, COSC 434 (2).pdf p.1, COSC 434.pdf p.1, COSC 434 (1).pdf p.2, COSC 434 (2).pdf p.2, COSC 434 (3).pdf p.2
- cited: COSC 434 (2).pdf p.2
- **unsupported citation(s):** COSC 434 (2).pdf p.2
- key points: 1/1
- answer: Based on page 2 of the exam paper (COSC 434), the questions cover the following broad computer science topics: - **Enterprise JavaBeans (EJB):** The workings and role of the EJB container. - **CORBA and Component Models:** CCM CORBA component communications, BOA versus POA adapters, and comparisons between CORBA and Web services. - **Virtual Machines and Intermediate Representations:** Execution e

### a020 — citation
*What is the total mark allocation for Question Five, and how is it distributed across its subsections?*

- expected source(s): COSC 434 (1).pdf p.3, COSC 434 Exam Draft.pdf p.2
- retrieved: COSC 434 (2).pdf p.2, COSC 434 (3).pdf p.2, COSC 434.pdf p.2, JARVIS_SCHOOL_ROADMAP.md p.13, COSC 434 Exam Draft.pdf p.2, JARVIS_SCHOOL_ROADMAP.md p.15
- cited: COSC 434 (2).pdf p.2, COSC 434 Exam Draft.pdf p.2
- **unsupported citation(s):** COSC 434 (2).pdf p.2
- key points: 2/2
- answer: The documents provide two different versions of Question Five, though both allocate a total of 20 marks: - In **COSC 434**, the 20 marks are distributed across three subsections: - **a)** 6 marks - **b)** 6 marks - **c)** 8 marks - In **COSC 434 Exam Draft**, the 20 marks are distributed across four subsections: - **a)** 6 marks - **b)** 4 marks - **c)** 6 marks - **d)** 4 marks

### a021 — retrieval, citation, coverage
*Which exam paper is this page from and what is the final question presented?*

- expected source(s): COSC 434 (1).pdf p.3
- retrieved: JARVIS_SCHOOL_ROADMAP.md p.15, COSC 434 (2).pdf p.2, JARVIS_SCHOOL_ROADMAP.md p.13, COSC 434.pdf p.2, COSC 434 (2).pdf p.1, COSC 434.pdf p.1
- cited: COSC 434 (2).pdf p.2, COSC 434.pdf p.2, COSC 434 (2).pdf p.1, COSC 434.pdf p.1
- **unsupported citation(s):** COSC 434 (2).pdf p.2, COSC 434.pdf p.2, COSC 434 (2).pdf p.1, COSC 434.pdf p.1
- key points: 0/2
- answer: The provided material contains two different sittings of the **COSC 434: Component Based Architectures** examination from Chuka University: - **COSC 434 (2).pdf**: Examination for Bachelor of Science in Computer Science, dated **Tuesday 21/09/2021**. - **COSC 434.pdf**: Examination for Bachelor of Science in Applied Computer Science, dated **Monday 11/12/2023**. On page 2 of both papers, the final

### a030 — citation
*What are the scheduled date and time duration for the COSC 434 exam?*

- expected source(s): COSC 434 (2).pdf p.1, COSC 434 (3).pdf p.1
- retrieved: COSC 434.pdf p.1, COSC 434 (2).pdf p.1, COSC 434 (1).pdf p.1, COSC 434 (2).pdf p.2, COSC 434 (3).pdf p.2, COSC 434 (3).pdf p.1
- cited: COSC 434.pdf p.1, COSC 434 (2).pdf p.1, COSC 434 (1).pdf p.1
- **unsupported citation(s):** COSC 434.pdf p.1, COSC 434 (1).pdf p.1
- key points: 2/2
- answer: The documents list different exam sittings for COSC 434. In all papers, the duration is 2 hours, but the scheduled dates and times vary: - **COSC 434.pdf**: Monday, 11/12/2023, from 2:30 P.M. to 4:30 P.M. - **COSC 434 (2).pdf**: Tuesday, 21/09/2021, from 8:30 A.M. to 10:30 A.M. - **COSC 434 (1).pdf**: Wednesday, 24/03/2021, from 2:30 P.M. to 4:30 P.M.

### a031 — citation
*How is the mark distribution structured for the exam sections in this paper?*

- expected source(s): COSC 434 (2).pdf p.1
- retrieved: JARVIS_SCHOOL_ROADMAP.md p.15, COSC 434 (2).pdf p.2, COSC 434.pdf p.1, JARVIS_SCHOOL_ROADMAP.md p.13, COSC 434 (2).pdf p.1, COSC 434 (3).pdf p.2
- cited: COSC 434 (2).pdf p.2, COSC 434.pdf p.1
- **unsupported citation(s):** COSC 434 (2).pdf p.2, COSC 434.pdf p.1
- key points: 2/2
- answer: The exam is structured into two sections: • **Section A** is compulsory (answer all questions) and consists of Question One, worth **30 marks**. • **Section B** requires answering any two questions out of the options provided (Questions Two through Five), with each question worth **20 marks** (totaling **40 marks** for the section).

### a070 — citation
*What are the instructions and time duration for the COSC 434 exam?*

- expected source(s): COSC 434 Exam Draft.pdf p.1, COSC 434 (1).pdf p.1
- retrieved: COSC 434.pdf p.1, COSC 434 (2).pdf p.2, COSC 434 (3).pdf p.2, COSC 434 (1).pdf p.1, COSC 434 (2).pdf p.1, COSC 434.pdf p.2
- cited: COSC 434.pdf p.1, COSC 434 (1).pdf p.1
- **unsupported citation(s):** COSC 434.pdf p.1
- key points: 2/2
- answer: Based on the exam papers for COSC 434: * **Time Duration:** 2 Hours * **Instructions:** Answer all questions in Section A (Question 1) and any two questions from Section B (or any other two questions).

### a071 — retrieval, citation
*How are the marks distributed across the sections of this exam paper?*

- expected source(s): COSC 434 Exam Draft.pdf p.1
- retrieved: JARVIS_SCHOOL_ROADMAP.md p.15, COSC 434 (3).pdf p.1, COSC 434.pdf p.1, COSC 434 (2).pdf p.1, COSC 434 (2).pdf p.2, COSC 434 (1).pdf p.2
- cited: COSC 434.pdf p.1, COSC 434 (1).pdf p.2
- **unsupported citation(s):** COSC 434.pdf p.1, COSC 434 (1).pdf p.2
- key points: 2/2
- answer: The marks are distributed as follows: - **Section A:** 30 marks (a compulsory section consisting of Question One). - **Section B:** 40 marks (candidates must answer any two questions, each worth 20 marks). The exam is out of a total of 70 marks.

### a081 — citation
*What are the primary topics covered across questions three, four, and five of the exam?*

- expected source(s): COSC 434 Exam Draft.pdf p.2
- retrieved: COSC 434.pdf p.2, COSC 434 (2).pdf p.2, COSC 434 (3).pdf p.2, COSC 434 Exam Draft.pdf p.2, JARVIS_SCHOOL_ROADMAP.md p.13, JARVIS_SCHOOL_ROADMAP.md p.15
- cited: COSC 434.pdf p.2, COSC 434 Exam Draft.pdf p.2
- **unsupported citation(s):** COSC 434.pdf p.2
- key points: 3/3
- answer: The exam topics differ between the standard exam paper and the exam draft: ### In **COSC 434.pdf** (Passage 1): * **Question Three:** CORBA and CCM component communications, differences between BOA and POA, and comparisons of virtual machines and bytecode (CLR vs. JVM, MSIL vs. Java bytecode). * **Question Four:** The OSGi component connection model, programmer discipline in OSGi component-oriente

### a090 — citation
*What are the logistics and course details for the provided examination paper?*

- expected source(s): COSC 434.pdf p.1
- retrieved: COSC 434.pdf p.1, JARVIS_SCHOOL_ROADMAP.md p.15, COSC 434 (2).pdf p.1, JARVIS_SCHOOL_ROADMAP.md p.13, Screenshot_20260908-091548.jpg p.1, COSC 434 (2).pdf p.2
- cited: COSC 434.pdf p.1, COSC 434 (2).pdf p.1
- **unsupported citation(s):** COSC 434 (2).pdf p.1
- key points: 3/3
- answer: The provided materials contain two different sittings of the examination paper with differing logistics and course details: **COSC 434.pdf:** * **Institution:** Chuka University * **Course Code & Title:** COSC 434: Component Based Architectures * **Degree:** Bachelor of Science in Applied Computer Science * **Stream:** B.SC COMP SCI * **Date & Time:** Monday, 11/12/2023, from 2:30 P.M. – 4:30 P.M.

### a091 — citation
*What is the structure and marking scheme of the COSC 434 examination paper?*

- expected source(s): COSC 434.pdf p.1
- retrieved: COSC 434 (2).pdf p.2, COSC 434 (3).pdf p.2, COSC 434.pdf p.2, COSC 434.pdf p.1, COSC 434 (2).pdf p.1, Screenshot_20260908-091548.jpg p.1
- cited: COSC 434 (2).pdf p.2, COSC 434.pdf p.2, COSC 434.pdf p.1, COSC 434 (2).pdf p.1
- **unsupported citation(s):** COSC 434 (2).pdf p.2, COSC 434.pdf p.2, COSC 434 (2).pdf p.1
- key points: 3/3
- answer: The COSC 434 examination has a 2-hour duration and is divided into two sections totaling 70 marks to be attempted: ### **Section A: Compulsory (30 Marks)** Candidates must answer all parts of **Question One**: * **(a)** 6 Marks * **(b)** 4 Marks * **(c)** 6 Marks * **(d)** 4 Marks * **(e)** 6 Marks * **(f)** 4 Marks --- ### **Section B: Optional (Answer any TWO questions, 20 Marks each / 40 Marks 

### a131 — coverage
*Where should the product brief and the roadmap file be saved?*

- expected source(s): JARVIS_SCHOOL_ROADMAP.md p.1
- retrieved: JARVIS_SCHOOL_ROADMAP.md p.1, JARVIS_SCHOOL_ROADMAP.md p.1, Screenshot_20260908-091548.jpg p.1, COSC 434 (1).pdf p.1, COSC 434 Exam Draft.pdf p.1, COSC 434 (3).pdf p.1
- cited: JARVIS_SCHOOL_ROADMAP.md p.1
- key points: 1/2
- answer: The product brief lives in `docs/JARVIS_SCHOOL_SPEC.md`, but the provided passages do not specify where the roadmap file should be saved.
