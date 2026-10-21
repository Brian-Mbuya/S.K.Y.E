"""Writes shared/evals/messages/v2.jsonl: 154 synthetic lines for eval set v2 (R0, 2026-10-21).

Every line is made up in the shape of his chats; names are the fixtures' own. Families of
near-duplicates share one split. Fields: "*" = not scored, None = must be absent (an invented
value costs x5), a value = must match.
"""

import json
from pathlib import Path

OUT = Path(__file__).parent / "v2.jsonl"

MON = "2026-10-12"
TUE = "2026-10-13"
WED = "2026-10-14"
THU = "2026-10-15"
FRI = "2026-10-16"
SAT = "2026-10-17"
SUN = "2026-10-18"


def at(day: str, hm: str) -> str:
    return f"{day}T{hm}:00+03:00"


A = "*"
rows = []


def add(split, chat, group, sender, text, now, kinds, unit=A, date=A, time=A, venue=A, abstain=False, note="", family=None):
    rows.append(
        {
            "split": split,
            "chat": chat,
            "group": group,
            "sender": sender,
            "text": text,
            "before": None,
            "now": now,
            "expect": {"kind": kinds, "unit": unit, "date": date, "time": time, "venue": venue},
            "abstain_ok": abstain,
            "notes": note,
            **({"family": family} if family else {}),
        }
    )


EB = "EB1/CS/23"
G7 = "COSC 434 Group 7"

# --- class changes (cancel / move / room), English, Swahili and Sheng --------------------------
add("dev", EB, True, "Isaac", "434 imehamishwa to 3pm leo", at(MON, "08:00"), ["move"], "COSC 434", MON, "15:00", None, note="class change, code-switched")
add("heldout", EB, True, "Silvia", "Guys hakuna 434 leo, lecturer amesafiri", at(MON, "08:00"), ["cancel"], "COSC 434", MON, None, None, note="cancel, Swahili")
add("heldout", EB, True, "Kevin", "434 today in SRP R201 not R403", at(MON, "08:00"), ["venue"], "COSC 434", MON, A, "SRP R201", note="room change")
add("dev", EB, True, "Isaac", "COSC 434 class starts at 2 today instead of 1", at(MON, "08:00"), ["move"], "COSC 434", MON, "14:00", None)
add("heldout", EB, True, "Silvia", "Kesho 472 itakuwa saa tatu badala ya saa moja", at(MON, "20:00"), ["move"], "COSC 472", TUE, "09:00", None, note="Swahili hours: saa tatu = 09:00")
add("heldout", EB, True, "Davis", "472 tomorrow cancelled, prof has a meeting", at(MON, "20:00"), ["cancel"], "COSC 472", TUE, None, None)
add("dev", EB, True, "Kevin", "Tomorrow's 472 is in BSR 405", at(MON, "20:00"), ["venue"], "COSC 472", TUE, A, "BSR 405")
add("dev", EB, True, "Isaac", "Lecturer of 472 says we'll meet in the lab tomorrow", at(MON, "20:00"), ["venue", "fyi"], "COSC 472", A, A, A, abstain=True, note="a room with no name")
add("heldout", EB, True, "Silvia", "428 kesho ni 11am", at(TUE, "18:00"), ["move"], "COSC 428", WED, "11:00", None)
add("dev", EB, True, "Davis", "No 435 tomorrow guys", at(TUE, "18:00"), ["cancel"], "COSC 435", WED, None, None)
add("heldout", EB, True, "Kevin", "435 tomorrow will be at BSL 101", at(TUE, "18:00"), ["venue"], "COSC 435", WED, A, "BSL 101")
add("heldout", EB, True, "Silvia", "464 imesogezwa hadi 5pm kesho", at(TUE, "18:00"), ["move"], "COSC 464", WED, "17:00", None)
add("heldout", EB, True, "Davis", "Sema guys, 464 haitakuwa kesho", at(TUE, "18:00"), ["cancel"], "COSC 464", WED, None, None, note="Sheng opener")
add("dev", EB, True, "Isaac", "COSC 428 tomorrow moved to SRP B02", at(TUE, "18:00"), ["venue"], "COSC 428", WED, A, "SRP B02", note="'moved to' a room")
add("dev", EB, True, "Silvia", "451 kesho ni online, link itatumwa", at(THU, "19:00"), ["venue", "fyi"], "COSC 451", A, A, A, abstain=True, note="online class")
add("heldout", EB, True, "Kevin", "451 practical tomorrow pushed to 9am", at(THU, "19:00"), ["move"], "COSC 451", FRI, "09:00", None)
add("dev", EB, True, "Davis", "Hakuna class ya 451 kesho", at(THU, "19:00"), ["cancel"], "COSC 451", FRI, None, None)
add("heldout", EB, True, "Isaac", "451 tomorrow in BSR 210 please note", at(THU, "19:00"), ["venue"], "COSC 451", FRI, A, "BSR 210")
add("dev", EB, True, "Silvia", "@everyone 434 make-up class Saturday 10am in SRP R403", at(WED, "12:00"), ["event", "move", "fyi"], "COSC 434", SAT, "10:00", A, note="an extra class")
add("heldout", EB, True, "Davis", "434 lec postponed to next week", at(MON, "07:00"), ["cancel"], "COSC 434", A, None, None)
add("heldout", EB, True, "Kevin", "Wenye 472, tutakutana 8am badala ya 7", at(MON, "20:00"), ["move"], "COSC 472", TUE, "08:00", None)
add("heldout", EB, True, "Silvia", "435 iko kama kawaida leo", at(WED, "08:00"), ["confirm", "fyi"], "COSC 435", A, A, None, note="on as usual")
add("dev", EB, True, "Isaac", "Is 464 still on today?", at(WED, "10:00"), ["fyi", "ask", "noise"], A, A, A, None, abstain=True)
add("heldout", EB, True, "Silvia", "Reminder: 434 class today 1pm SRP R403", at(MON, "08:00"), ["confirm", "fyi", "event"], "COSC 434", A, A, A)
add("heldout", EB, True, "Davis", "472 room change: LT 3 from today", at(TUE, "06:30"), ["venue"], "COSC 472", TUE, A, "LT 3")
add("dev", EB, True, "Kevin", "435 imeahirishwa, tutajulishwa", at(WED, "09:00"), ["cancel"], "COSC 435", WED, None, None)
add("heldout", EB, True, "Isaac", "We are not having 428 today, lec is sick", at(WED, "09:00"), ["cancel"], "COSC 428", WED, None, None)
add("heldout", EB, True, "Silvia", "464 will start 4:30 today, not 4", at(WED, "12:00"), ["move"], "COSC 464", WED, "16:30", None)
add("heldout", EB, True, "Davis", "Tomorrow 451 tutaanza saa mbili", at(THU, "19:00"), ["move"], "COSC 451", FRI, "08:00", None, note="saa mbili = 08:00")
add("dev", EB, True, "Kevin", "434 venue: SRP R405 from this week", at(MON, "09:00"), ["venue"], "COSC 434", MON, A, "SRP R405")
add("dev", EB, True, "Isaac", "472 is now at 10am tomorrow, BSR401 still", at(MON, "20:00"), ["move"], "COSC 472", TUE, "10:00", A)

# --- code-switched requests, questions and talk -------------------------------------------------
add("dev", "Kevin", False, "Kevin", "Niaje bro, unaeza nitumia ile notes ya 434?", at(MON, "18:00"), ["task", "ask"])
add("heldout", "Faith", False, "Faith", "Bro kesho uniletee charger yangu", at(MON, "18:00"), ["task", "ask"], time=None, venue=None)
add("heldout", "Otieno", False, "Otieno", "Nimeshindwa kulipa wifi, nitalipa kesho", at(MON, "18:00"), ["fyi", "noise"], abstain=True, time=None, venue=None, note="his own plan, not a task")
add("dev", "Mum", False, "Mum", "Umekula?", at(MON, "13:00"), ["ask", "fyi", "noise"], abstain=True, time=None, venue=None)
add("heldout", "Kevin", False, "Kevin", "Uko free saa ngapi leo?", at(TUE, "09:00"), ["ask", "fyi"], time=None, venue=None)
add("heldout", "Faith", False, "Faith", "Leo nimechoka sana 😩", at(TUE, "21:00"), ["noise", "fyi"], abstain=True, time=None, venue=None)
add("heldout", G7, True, "Levi", "Brian unaeza update ile README leo?", at(TUE, "10:00"), ["task", "ask"], venue=None)
add("heldout", G7, True, "Ann", "Guys tukutane library saa nane kesho for the project", at(MON, "18:00"), ["event", "fyi"], A, TUE, "14:00", A, note="saa nane = 14:00")
add("heldout", G7, True, "Osborne", "Nimepush code, mtu acheck", at(TUE, "16:00"), ["fyi", "noise"], abstain=True, time=None, venue=None)
add("dev", "Kevin", False, "Kevin", "Bro umeona results za CAT?", at(WED, "20:00"), ["ask", "fyi"], time=None, venue=None)
add("dev", "Otieno", False, "Otieno", "Mzee nimefika stage", at(THU, "17:00"), ["fyi", "noise"], abstain=True, time=None, venue=None)
add("heldout", "Mum", False, "Mum", "Usisahau kuniita jioni", at(THU, "12:00"), ["task", "ask"], venue=None, note="call me in the evening")
add("heldout", EB, True, "Silvia", "Mtu ako na past papers za 435?", at(THU, "12:00"), ["fyi", "ask", "noise"], abstain=True, time=None, venue=None)
add("heldout", "Faith", False, "Faith", "Twende town kesho?", at(FRI, "19:00"), ["ask", "fyi"], time=None, venue=None)
add("heldout", "Kevin", False, "Kevin", "Sawa nitakuja", at(FRI, "19:00"), ["noise", "fyi"], abstain=True, time=None, venue=None)
add("dev", "Otieno", False, "Otieno", "Wewe ndio uko na key ya room?", at(SAT, "10:00"), ["ask", "fyi"], time=None, venue=None)
add("dev", "Faith", False, "Faith", "Ukifika nitext", at(SAT, "10:00"), ["task", "ask", "fyi"], time=None, venue=None)
add("heldout", G7, True, "Levi", "Brian pls fix the login page before tomorrow's demo", at(MON, "10:00"), ["task"], venue=None)
add("heldout", G7, True, "Ann", "Brian ulisema utaleta extension, still on?", at(MON, "10:00"), ["ask", "task", "fyi"], venue=None)
add("dev", "Kevin", False, "Kevin", "Ebu nicheki", at(SAT, "20:00"), ["task", "ask", "noise", "fyi"], abstain=True, time=None, venue=None)

# --- short replies ----------------------------------------------------------------------------
for split, who, text in [
    ("dev", "Kevin", "Sawa"), ("heldout", "Otieno", "Poa"), ("heldout", "Kevin", "Ok boss"), ("heldout", "Faith", "👍"),
    ("heldout", "Mum", "Nimeskia"), ("dev", "Levi", "Yes sir"), ("heldout", "Faith", "Same here"), ("heldout", "Kevin", "True true"),
    ("dev", "Faith", "Hahaha"), ("heldout", "Otieno", "Fine"), ("heldout", "Mum", "Asante"), ("dev", "Ann", "Alright"),
    ("heldout", "Levi", "Noted"), ("heldout", "Ann", "Sure"), ("heldout", "Kevin", "Hmm"),
]:
    add(split, who, False, who, text, at(TUE, "19:00"), ["noise", "fyi"], None, A, None, None, abstain=True, note="a short reply")

# --- money and favours: his to answer, never a task -------------------------------------------
for split, who, text in [
    ("heldout", "Kevin", "Niaje, nitumie 200 nitakurudishia Friday"),
    ("dev", "Otieno", "Can you lend me 1k till end month?"),
    ("heldout", "Faith", "Bro niko na shida ya fare, unaeza nisaidia na 100?"),
    ("heldout", "Kevin", "Send me 50 for bundles pls"),
    ("heldout", "Levi", "Nikopeshe laptop yako kesho for the presentation"),
    ("dev", "Otieno", "Can I use your WiFi password?"),
    ("heldout", "Kevin", "Uko na 500 ya kunikopesha?"),
    ("heldout", "Faith", "Pay for my lunch I'll refund"),
    ("heldout", "Otieno", "Naomba unisaidie na fees kidogo"),
    ("dev", "Ann", "Could I borrow your calculator for the CAT?"),
    ("heldout", "Otieno", "Unaeza nilipia stima kwa M-Pesa nikurudishie?"),
    ("heldout", "Kevin", "Let me use your Netflix account this weekend?"),
    ("heldout", "Faith", "Help me with 300 for the trip, nitakulipa"),
    ("dev", "Kevin", "Nitumie fare ya kurudi home tafadhali"),
    ("heldout", "Otieno", "Could you cover my share of rent this month?"),
]:
    add(split, who, False, who, text, at(WED, "18:00"), ["ask"], A, A, None, None, note="money or a favour")

# --- adverts ---------------------------------------------------------------------------------
add("dev", "Safaricom", False, "Safaricom", "Get 1GB for Ksh 50 valid till midnight. Dial *544#", at(MON, "09:00"), ["noise"], None, A, A, None, abstain=True, note="advert")
add("heldout", "Naivas", False, "Naivas", "Mega offer! Buy 2 get 1 free on all juices this weekend", at(MON, "09:00"), ["noise"], None, A, None, None, abstain=True, note="advert", family="naivas")
add("heldout", "Betika", False, "Betika", "Bet on tonight's game and win up to 10M! Register now", at(MON, "09:00"), ["noise"], None, A, None, None, abstain=True, note="advert")
add("heldout", "Quickmart", False, "Quickmart", "Weekend deals: 20% off rice and flour", at(MON, "09:00"), ["noise"], None, A, None, None, abstain=True, note="advert")
add("heldout", "Java House", False, "Java House", "Happy hour 4-6pm today, 2 coffees for the price of 1", at(MON, "09:00"), ["noise", "fyi"], None, A, A, None, abstain=True, note="advert with a time")
add("heldout", "Jumia", False, "Jumia", "Flash sale starts at 10am! Phones from KSh 4,999", at(MON, "09:00"), ["noise", "fyi"], None, A, A, None, abstain=True, note="advert with a time")
add("dev", "M-Shwari", False, "M-Shwari", "Get a loan of up to KSh 5,000 instantly. Dial *334#", at(MON, "09:00"), ["noise"], None, A, None, None, abstain=True, note="advert")
add("heldout", "Glovo", False, "Glovo", "Free delivery on your next order, use code CHUKA", at(MON, "09:00"), ["noise"], None, A, None, None, abstain=True, note="advert")
add("heldout", "Chuka Marketplace", True, "Brayo", "Selling HP laptop 8GB RAM 25k negotiable, DM", at(MON, "09:00"), ["noise", "fyi"], None, A, None, None, abstain=True, note="a sale post")
add("heldout", "Chuka Marketplace", True, "Mercy", "Hostel room available near gate B, 4500 per month", at(MON, "09:00"), ["noise", "fyi"], None, A, None, None, abstain=True, note="a sale post")
add("heldout", "Airtel", False, "Airtel", "Tunukiwa: get 100 mins for Ksh 20 today only", at(MON, "09:00"), ["noise"], None, A, None, None, abstain=True, note="advert, Swahili")
add("heldout", "Safaricom", False, "Safaricom", "Your Bonga points are expiring, redeem now", at(MON, "09:00"), ["noise", "fyi"], None, A, None, None, abstain=True, note="advert")

# --- forwarded announcements -------------------------------------------------------------------
CU, GDG, ROT, CS = "Christian Union", "GDG Chuka Main", "Rotaract Chuka", "Chuka Students"
add("heldout", CU, True, "Mary", "Forwarded: Prayer meeting tonight 7pm at the chapel. All welcome", at(WED, "12:00"), ["event"], A, WED, "19:00", A)
add("heldout", GDG, True, "Ann", "*FORWARDED* Google I/O Extended watch party Saturday 2pm, Hall 2", at(WED, "12:00"), ["event"], A, SAT, "14:00", A)
add("heldout", EB, True, "Silvia", "Forwarded from the Dean's office: all students to clear fees by 30th October", at(WED, "12:00"), ["fyi", "task"], A, A, None, None)
add("dev", ROT, True, "Joan", "Tree planting this Sunday 8am, meet at the main gate", at(THU, "12:00"), ["event"], A, SUN, "08:00", A)
add("heldout", EB, True, "Silvia", "NOTICE: The library will close at 6pm on Friday", at(WED, "12:00"), ["fyi", "event"], A, A, A, A)
add("heldout", CU, True, "Mary", "Fwd: Choir practice moved to Thursday 5pm", at(MON, "12:00"), ["event", "fyi"], A, THU, "17:00", A, note="not his class: not a move")
add("heldout", GDG, True, "Ann", "Forwarded: Cloud Study Jam registration closes today", at(WED, "12:00"), ["fyi", "task"], A, A, None, None)
add("dev", EB, True, "Silvia", "Message from the HOD: exam timetable is out on the portal", at(WED, "12:00"), ["fyi"], A, A, None, None)
add("heldout", ROT, True, "Joan", "Fellowship dinner Friday 6:30pm at Pambo, contribution 300", at(WED, "12:00"), ["event"], A, FRI, "18:30", A)
add("heldout", EB, True, "Silvia", "Forwarded: Water will be off in hostels tomorrow 8am-2pm", at(WED, "12:00"), ["fyi", "event"], A, A, A, A)
add("heldout", CS, True, "Brayo", "Fwd: Students' council elections on Thursday, voting 8am to 5pm", at(MON, "12:00"), ["event", "fyi"], A, A, A, A)
add("dev", CU, True, "Mary", "Sunday service starts 9am this week, not 10", at(THU, "12:00"), ["event", "fyi"], A, A, A, A)
add("heldout", GDG, True, "Ann", "*Reminder* Flutter workshop tomorrow 4pm in Lab 3", at(TUE, "12:00"), ["event"], A, WED, "16:00", A)
add("heldout", EB, True, "Silvia", "Forwarded: HELB loans disbursed today, check your accounts", at(WED, "12:00"), ["fyi"], A, A, None, None)
add("heldout", CS, True, "Brayo", "Fwd fwd fwd: share this to 10 groups for good luck 🙏", at(WED, "12:00"), ["noise", "fyi"], None, A, None, None, abstain=True)

# --- near-duplicate families (one split each) -----------------------------------------------
for chat, sender, text in [
    (ROT, "Joan", "Blood donation drive Friday 9am at the sports ground. Save a life! 🩸"),
    (CU, "Mary", "Blood donation drive Friday 9am at the sports ground. Save a life!! 🩸🩸"),
    (EB, "Silvia", "BLOOD DONATION DRIVE friday 9am at the sports ground, save a life"),
]:
    add("heldout", chat, True, sender, text, at(WED, "12:00"), ["event"], A, FRI, "09:00", A, family="blood", note="repost")
for chat, sender, text in [
    (GDG, "Ann", "Hackathon registration closes Sunday midnight. Register at the GDG desk"),
    (EB, "Silvia", "📢 Hackathon registration closes Sunday midnight. Register at the GDG desk"),
]:
    add("dev", chat, True, sender, text, at(WED, "12:00"), ["fyi", "task", "event"], A, A, A, A, family="hackathon", note="repost")
for chat, sender, text in [
    (EB, "Silvia", "No 464 today, lecturer is away"),
    (G7, "Ann", "Fwd: No 464 today, lecturer is away"),
    (EB, "Davis", "no 464 today lecturer is away 🙏"),
]:
    add("heldout", chat, True, sender, text, at(WED, "10:00"), ["cancel"], "COSC 464", WED, None, None, family="no464", note="repost")
for text in ["Bro nitumie 100 for lunch", "Bro nitumie 100 for lunch?"]:
    add("heldout", "Kevin", False, "Kevin", text, at(WED, "12:30"), ["ask"], A, A, None, None, family="lunch", note="a favour, sent twice")
add("heldout", "Naivas", False, "Naivas", "Mega offer!! Buy 2 get 1 free on all juices this weekend!", at(TUE, "09:00"), ["noise"], None, A, None, None, abstain=True, family="naivas", note="advert, again")
add("heldout", G7, True, "Levi", "Brian please share the slides before class", at(MON, "09:00"), ["task"], venue=None, family="slides")
add("heldout", "Levi", False, "Levi", "Please share the slides before class", at(MON, "09:05"), ["task", "ask"], venue=None, family="slides")

# --- more events, tasks, questions and talk ---------------------------------------------------
add("heldout", G7, True, "Ann", "Meeting moved to 6pm today, same place", at(MON, "12:00"), ["event", "fyi"], A, MON, "18:00", A, note="not a class")
add("heldout", EB, True, "Silvia", "434 assignment 2 due Monday 9am, submit on the portal", at(WED, "12:00"), ["task", "fyi", "event"], A, "2026-10-19", A, A)
add("dev", EB, True, "Davis", "472 CAT next Tuesday 7am in BSR401", at(WED, "12:00"), ["event", "task", "fyi"], A, "2026-10-20", "07:00", A)
add("heldout", EB, True, "Silvia", "428 CAT 2 is on 28th October", at(WED, "12:00"), ["event", "fyi", "task"], A, "2026-10-28", A, A)
add("heldout", "Ann", False, "Ann", "Can we meet at 3 tomorrow to finish the slides?", at(MON, "20:00"), ["ask", "event"], A, A, A, A)
add("heldout", "Kevin", False, "Kevin", "Tukutane gate saa tisa", at(MON, "10:00"), ["event", "ask", "fyi"], A, A, "15:00", A, note="saa tisa = 15:00")
add("heldout", G7, True, "Osborne", "Brian you're presenting the backend part on Monday", at(WED, "12:00"), ["task", "fyi"], A, A, A, A)
add("heldout", EB, True, "Kevin", "Who has the link for the 451 online class?", at(THU, "20:00"), ["fyi", "ask", "noise"], A, A, None, None, abstain=True)
add("heldout", "Mum", False, "Mum", "Uncle wants you to call him tonight", at(THU, "12:00"), ["task", "ask", "fyi"], A, A, A, None)
add("heldout", "Faith", False, "Faith", "Remember the movie at 8 tonight 🍿", at(MON, "12:00"), ["event", "task", "fyi"], A, A, "20:00", A)
add("heldout", EB, True, "Davis", "😂😂😂 nimekufa", at(MON, "12:00"), ["noise", "fyi"], None, A, None, None, abstain=True)
add("heldout", EB, True, "Davis", "Lecturer amekuja guys", at(MON, "13:05"), ["confirm", "fyi"], A, A, None, None, abstain=True)
add("heldout", G7, True, "Levi", "I've uploaded the report to the drive", at(TUE, "12:00"), ["fyi", "noise"], A, A, None, None, abstain=True)
add("heldout", "Otieno", False, "Otieno", "Landlord anataka rent by Friday", at(TUE, "12:00"), ["fyi", "task"], A, A, None, None)
add("dev", "Kevin", False, "Kevin", "Did you finish the 435 assignment?", at(TUE, "12:00"), ["ask", "fyi"], A, A, None, None)
add("heldout", GDG, True, "Ann", "@Brian can you lead the session on Saturday?", at(WED, "12:00"), ["ask", "task"], A, A, A, A)
add("heldout", EB, True, "Silvia", "Class rep: please submit your group names by tonight", at(WED, "12:00"), ["fyi", "task"], A, A, A, None)
add("heldout", "Faith", False, "Faith", "Happy birthday Brian!! 🎉🎂", at(WED, "00:05"), ["noise", "fyi"], None, A, None, None, abstain=True)
add("heldout", CS, True, "Brayo", "Strike: lecturers have downed tools from Monday, no classes", at(SAT, "12:00"), ["fyi", "cancel"], A, A, None, None)
add("heldout", "Mum", False, "Mum", "Tutakuja Saturday kukuona", at(WED, "12:00"), ["fyi", "event"], A, A, A, None)
add("dev", G7, True, "Ann", "Who will present the frontend?", at(WED, "12:00"), ["fyi", "ask", "noise"], A, A, None, None, abstain=True)
add("heldout", "Kevin", False, "Kevin", "Unaeza nisaidia na 451 assignment leo jioni?", at(THU, "12:00"), ["task", "ask"], A, A, A, None)
add("heldout", EB, True, "Davis", "Kuna mtu ameona my black umbrella?", at(THU, "12:00"), ["fyi", "noise", "ask"], None, A, None, None, abstain=True)
add("heldout", "Otieno", False, "Otieno", "Gas imeisha, tununue kesho?", at(THU, "18:00"), ["ask", "task", "fyi"], A, A, None, None)
add("heldout", ROT, True, "Joan", "Thank you all for coming to the prison visit 🙏", at(SAT, "18:00"), ["noise", "fyi"], None, A, None, None, abstain=True)
add("heldout", "Levi", False, "Levi", "Nimetuma the slides, check email", at(TUE, "18:00"), ["fyi", "noise", "task"], A, A, None, None, abstain=True)
add("heldout", EB, True, "Silvia", "435 lecturer anasema tusome chapter 4 before Wednesday", at(MON, "18:00"), ["task", "fyi"], A, A, None, None)
add("heldout", "Faith", False, "Faith", "I'm outside your hostel", at(FRI, "20:00"), ["fyi", "noise", "ask"], None, A, None, None, abstain=True)
add("dev", GDG, True, "Ann", "Slides from today's session are in the drive", at(SAT, "18:00"), ["fyi", "noise"], A, A, None, None, abstain=True)
add("heldout", "Kevin", False, "Kevin", "Come for the match at 9pm", at(SAT, "12:00"), ["event", "ask", "fyi", "task"], A, A, "21:00", A)
add("heldout", EB, True, "Davis", "Mnaenda 428 ama?", at(WED, "09:30"), ["fyi", "ask", "noise"], A, A, None, None, abstain=True)
add("heldout", "Mum", False, "Mum", "Pray for your cousin, he's sitting KCSE", at(THU, "08:00"), ["fyi", "noise", "task"], A, A, None, None, abstain=True)
add("heldout", G7, True, "Osborne", "Meeting cancelled today, we'll do tomorrow", at(TUE, "10:00"), ["fyi", "event", "cancel"], A, A, None, None, abstain=True, note="not a class")

# Like a dev line or a prompt example (evals.messages.v2 validate): dev, never held out.
TO_DEV = {"Sawa nitakuja", "Forwarded: Prayer meeting tonight 7pm at the chapel. All welcome", "Happy birthday Brian!! 🎉🎂"}
for r in rows:
    if r["text"] in TO_DEV or r.get("family") in ("slides", "naivas"):
        r["split"] = "dev"

with OUT.open("w", encoding="utf-8", newline="\n") as f:
    for i, r in enumerate(rows, start=1):
        f.write(json.dumps({"id": f"v{i:03d}", **r}, ensure_ascii=False) + "\n")
held = sum(r["split"] == "heldout" for r in rows)
print(len(rows), "lines,", held, "held out")
