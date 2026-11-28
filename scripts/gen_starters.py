import json, sys, itertools
OUT = sys.argv[1]
seq = itertools.count(1)
def bid(): return "s%d" % next(seq)
def block(t, props, style=None, showIf=""):
    return {"id": bid(), "type": t, "hidden": False, "showIf": showIf, "style": style or {}, "props": props}
def theme(font="Georgia, serif", border=None, primary="#1f3a93", size=14, watermark=None):
    return {"fontFamily": font, "fontSize": size, "textColor": "#222222", "primaryColor": primary, "lineHeight": 1.4,
            "border": border or {"style": "none", "width": 2, "color": "#333333", "padding": 6, "radius": 0, "fullHeight": False},
            "watermark": watermark or {"type": "none", "source": "org", "text": "", "opacity": 0.06, "sizeMm": 110}, "customCss": ""}
def F(key, label, type="text", required=False, default=None, options=None, disclose=False, help=None, maxLength=None, min=None):
    d = {"key": key, "label": label, "type": type, "required": required, "disclose": disclose}
    if default is not None: d["defaultValue"] = default
    if options: d["options"] = options
    if help: d["help"] = help
    if maxLength: d["maxLength"] = maxLength
    if min is not None: d["min"] = min
    return d
def header_center(size=24):
    return block("header", {"layout": "logo-center", "logoSource": "org", "logoHeightMm": 20, "name": "{{org.name}}", "nameSize": size,
                            "nameColor": "", "nameFont": "", "lines": [], "lineSize": 11, "showPhoto": False, "rule": False,
                            "ruleThickness": 1, "ruleColor": "#444444"}, {"marginBottomMm": 2})
def letterhead():
    return block("header", {"layout": "logo-left", "logoSource": "org", "logoHeightMm": 22, "name": "{{org.name}}", "nameSize": 24,
                            "nameColor": "", "nameFont": "", "lines": ["{{org.address}}", "{{#if org.phone}}Ph: {{org.phone}}{{/if}}  {{org.email}}  {{org.website}}"],
                            "lineSize": 11, "showPhoto": False, "rule": True, "ruleThickness": 1.5, "ruleColor": "#444444"}, {"marginBottomMm": 5})
def title(text, size=30, color="", ls=2, underline=False, style=None):
    return block("title", {"text": text, "subtitle": "", "size": size, "underline": underline, "color": color, "letterSpacing": ls}, style or {"marginBottomMm": 3})
def para(text, align="center", hl="bold", lh=1.8, size=0, style=None, showIf=""):
    st = {"align": align, "marginBottomMm": 3}
    if size: st["fontSize"] = size
    if style: st.update(style)
    return block("paragraph", {"text": text, "highlightValues": hl, "lineHeight": lh, "italic": False, "justify": align == "justify"}, st, showIf)
def sig(label, name=""):
    return {"label": label, "name": name, "imageData": "", "imageAsset": ""}
def footer_row(left_label, right_label, qr_caption="Scan to verify"):
    return block("columns", {"gapMm": 6, "columns": [
        {"widthPct": 36, "blocks": [block("signatures", {"gapMm": 16, "line": True, "align": "center", "items": [sig(left_label)]})]},
        {"widthPct": 28, "blocks": [block("qr", {"sizeMm": 22, "align": "center", "caption": qr_caption}),
                                    block("paragraph", {"text": "No. {{certificate.number}}", "highlightValues": "none", "lineHeight": 1.3, "italic": False, "justify": False}, {"align": "center", "fontSize": 9})]},
        {"widthPct": 36, "blocks": [block("signatures", {"gapMm": 16, "line": True, "align": "center", "items": [sig(right_label)]})]},
    ]}, {"marginTopMm": 22})
def page(name, blocks, showIf=""): return {"id": bid(), "name": name, "showIf": showIf, "blocks": blocks}
def design(size, orient, margin, th, pages): return {"version": 1, "page": {"size": size, "orientation": orient, "margin": margin}, "theme": th, "pages": pages}
frame = lambda color: {"style": "double", "width": 6, "color": color, "padding": 10, "radius": 0, "fullHeight": True}

S = []
S.append({"key": "blank", "order": 0, "name": "Blank certificate", "category": "other", "description": "An empty landscape page with a title and a name field.",
  "design": design("A4", "LANDSCAPE", [12, 12, 12, 12], theme(), [page("Page 1", [
      header_center(), title("CERTIFICATE", 32), para("This is to certify that"), title("{{recipientName}}", 28, ls=0)])]),
  "fields": [F("recipientName", "Recipient name", required=True, disclose=True, maxLength=120)],
  "testData": {"recipientName": "Jane Doe"}})

S.append({"key": "participation", "order": 1, "name": "Certificate of Participation", "category": "participation",
  "description": "Landscape certificate for events, workshops and competitions.",
  "design": design("A4", "LANDSCAPE", [10, 10, 10, 10], theme(border=frame("#1f3a93")), [page("Certificate", [
      block("spacer", {"heightMm": 8}), header_center(), block("spacer", {"heightMm": 10}),
      title("CERTIFICATE OF PARTICIPATION", 32, "#1f3a93", 3),
      para("This certificate is proudly presented to", hl="none", size=16),
      title("{{recipientName}}", 30, ls=0, style={"italic": True, "marginBottomMm": 3}),
      para("for participating in **{{eventName}}**{{#if organizedBy}} organised by {{organizedBy}}{{/if}}\nheld on {{formatDate eventDate \"d MMMM yyyy\"}}{{#if venue}} at {{venue}}{{/if}}.", hl="none", size=16),
      footer_row("Event Coordinator", "Director")])]),
  "fields": [F("recipientName", "Recipient name", required=True, disclose=True, maxLength=120),
             F("recipientEmail", "Recipient e-mail", "email"),
             F("eventName", "Event name", required=True, disclose=True, maxLength=150),
             F("eventDate", "Event date", "date", required=True, disclose=True),
             F("organizedBy", "Organised by", maxLength=120),
             F("venue", "Venue", maxLength=120)],
  "testData": {"recipientName": "Aarav Sharma", "recipientEmail": "aarav@example.com", "eventName": "National Science Fair 2026",
               "eventDate": "2026-08-14", "organizedBy": "Department of Physics", "venue": "Main Auditorium"}})

S.append({"key": "achievement", "order": 2, "name": "Certificate of Achievement", "category": "achievement",
  "description": "Awards and positions: first, second, third, merit.",
  "design": design("A4", "LANDSCAPE", [10, 10, 10, 10], theme(border=frame("#9a6b00"), primary="#9a6b00",
                   watermark={"type": "text", "source": "org", "text": "EXCELLENCE", "opacity": 0.05, "sizeMm": 120}), [page("Certificate", [
      block("spacer", {"heightMm": 8}), header_center(), block("spacer", {"heightMm": 10}),
      title("CERTIFICATE OF ACHIEVEMENT", 32, "#9a6b00", 3),
      para("is awarded to", hl="none", size=16),
      title("{{recipientName}}", 30, ls=0, style={"italic": True, "marginBottomMm": 3}),
      para("for securing **{{position}}** in **{{competition}}**{{#if category}} ({{category}}){{/if}}\non {{formatDate awardDate \"d MMMM yyyy\"}}.", hl="none", size=16),
      footer_row("Judge", "Principal")])]),
  "fields": [F("recipientName", "Recipient name", required=True, disclose=True, maxLength=120),
             F("recipientEmail", "Recipient e-mail", "email"),
             F("position", "Position", "select", required=True, options=["First Place", "Second Place", "Third Place", "Merit", "Special Mention"], disclose=True),
             F("competition", "Competition", required=True, disclose=True, maxLength=150),
             F("category", "Category / age group", maxLength=80),
             F("awardDate", "Award date", "date", required=True, disclose=True)],
  "testData": {"recipientName": "Meera Iyer", "position": "First Place", "competition": "Inter-School Debate Championship",
               "category": "Senior", "awardDate": "2026-09-05"}})

S.append({"key": "completion", "order": 3, "name": "Course Completion Certificate", "category": "completion",
  "description": "Two pages: the certificate, and an optional course outline page that prints only when an outline is given.",
  "design": design("A4", "LANDSCAPE", [10, 10, 10, 10], theme(font="'Trebuchet MS', sans-serif", border=frame("#0f7285"), primary="#0f7285"), [
      page("Certificate", [
          block("spacer", {"heightMm": 8}), header_center(), block("spacer", {"heightMm": 6}),
          block("image", {"source": "field", "field": "photo", "data": "", "widthMm": 26, "heightMm": 32,
                          "shape": "rounded", "borderColor": "#0f7285", "borderWidth": 1}, {"align": "center", "marginBottomMm": 2}, "photo"),
          title("CERTIFICATE OF COMPLETION", 30, "#0f7285", 3),
          para("This is to certify that", hl="none", size=15),
          title("{{recipientName}}", 28, ls=0, style={"marginBottomMm": 2}),
          para("has successfully completed the course **{{courseName}}**{{#if durationHours}} ({{durationHours}} hours){{/if}}\n"
               "{{#if startDate}}from {{formatDate startDate \"d MMM yyyy\"}} {{/if}}to {{formatDate completionDate \"d MMM yyyy\"}}"
               "{{#if grade}} with grade **{{grade}}**{{/if}}.", hl="none", size=15),
          footer_row("Instructor", "Program Director")]),
      page("Course outline", [
          title("Course outline: {{courseName}}", 20, "#0f7285", 1, style={"marginBottomMm": 4}),
          block("html", {"html": "<div style=\"white-space:pre-line;font-size:14px;line-height:1.6\">{{courseOutline}}</div>"}),
          block("paragraph", {"text": "Certificate No. {{certificate.number}} · {{recipientName}}", "highlightValues": "none", "lineHeight": 1.3,
                              "italic": False, "justify": False}, {"align": "right", "fontSize": 10, "marginTopMm": 8})], "courseOutline")]),
  "fields": [F("recipientName", "Recipient name", required=True, disclose=True, maxLength=120),
             F("recipientEmail", "Recipient e-mail", "email"),
             F("courseName", "Course name", required=True, disclose=True, maxLength=150),
             F("durationHours", "Duration (hours)", "number", min=0),
             F("startDate", "Start date", "date"),
             F("completionDate", "Completion date", "date", required=True, disclose=True),
             F("grade", "Grade", "select", options=["A+", "A", "B", "C", "Pass"], disclose=True),
             F("photo", "Photo", "image", help="Optional passport-size photo"),
             F("courseOutline", "Course outline (prints a second page)", maxLength=4000, help="One topic per line")],
  "testData": {"recipientName": "Daniel O'Connor", "courseName": "Foundations of Data Analysis", "durationHours": "40",
               "startDate": "2026-06-01", "completionDate": "2026-07-15", "grade": "A",
               "courseOutline": "Module 1 – Spreadsheets and data cleaning\nModule 2 – Descriptive statistics\nModule 3 – Visualisation\nModule 4 – Capstone project"}})

school_fields = lambda: [F("recipientName", "Student name", required=True, disclose=True, maxLength=120),
             F("relation", "Son / daughter / ward", "select", required=True, options=["Son", "Daughter", "Ward"], default="Son"),
             F("parentName", "Parent / guardian name", required=True, maxLength=120),
             F("enrolmentNo", "Admission / enrolment no.", required=True, disclose=True, maxLength=40)]
nodate = block("columns", {"gapMm": 4, "columns": [
    {"widthPct": 50, "blocks": [block("paragraph", {"text": "No: {{certificate.number}}", "highlightValues": "none", "lineHeight": 1.4, "italic": False, "justify": False}, {"bold": True})]},
    {"widthPct": 50, "blocks": [block("paragraph", {"text": "Date: {{formatDate certificate.issueDate \"dd-MM-yyyy\"}}", "highlightValues": "none", "lineHeight": 1.4, "italic": False, "justify": False}, {"bold": True, "align": "right"})]}]},
    {"marginBottomMm": 4})
def portrait_footer(label="Principal"):
    return block("columns", {"gapMm": 4, "columns": [
        {"widthPct": 40, "blocks": [block("qr", {"sizeMm": 22, "align": "left", "caption": "Scan to verify"})]},
        {"widthPct": 60, "blocks": [block("signatures", {"gapMm": 18, "line": False, "align": "right", "items": [sig(label)]})]}]}, {"marginTopMm": 8})
pborder = {"style": "solid", "width": 1.5, "color": "#444444", "padding": 8, "radius": 0, "fullHeight": True}

S.append({"key": "bonafide", "order": 4, "name": "Bonafide Certificate", "category": "bonafide",
  "description": "Confirms that a student is enrolled, for scholarships, bank accounts or travel.",
  "design": design("A4", "PORTRAIT", [12, 12, 12, 12], theme(font="'Times New Roman', Times, serif", border=pborder), [page("Certificate", [
      letterhead(), title("BONAFIDE CERTIFICATE", 20, ls=2, underline=True, style={"marginBottomMm": 6}), nodate,
      para("This is to certify that **{{recipientName}}**, {{lower relation}} of {{parentName}}, bearing admission number "
           "**{{enrolmentNo}}**, is a bonafide student of this institution, studying in **{{className}}** during the academic year "
           "**{{academicYear}}**.{{#if dateOfBirth}} As per our records, the date of birth is {{formatDate dateOfBirth \"dd-MM-yyyy\"}} "
           "({{dateInWords dateOfBirth}}).{{/if}}\n\nTo the best of our knowledge the student bears a good moral character.\n\n"
           "This certificate is issued on request for the purpose of **{{purpose}}**.", align="justify", hl="none", lh=2, size=15),
      portrait_footer()])]),
  "fields": school_fields() + [F("className", "Class / course", required=True, disclose=True, maxLength=60),
             F("academicYear", "Academic year", required=True, disclose=True, maxLength=20, help="e.g. 2026-27"),
             F("dateOfBirth", "Date of birth", "date"),
             F("purpose", "Purpose", required=True, default="Scholarship", maxLength=120)],
  "testData": {"recipientName": "Priya Nair", "relation": "Daughter", "parentName": "Suresh Nair", "enrolmentNo": "ADM-2019-0412",
               "className": "Class X", "academicYear": "2026-27", "dateOfBirth": "2011-04-23", "purpose": "Scholarship application"}})

S.append({"key": "study", "order": 5, "name": "Study Certificate", "category": "study",
  "description": "States the period and classes a student studied at the institution.",
  "design": design("A4", "PORTRAIT", [12, 12, 12, 12], theme(font="'Times New Roman', Times, serif", border=pborder), [page("Certificate", [
      letterhead(), title("STUDY & CONDUCT CERTIFICATE", 20, ls=2, underline=True, style={"marginBottomMm": 6}), nodate,
      para("This is to certify that **{{recipientName}}**, {{lower relation}} of {{parentName}} (admission no. **{{enrolmentNo}}**), "
           "studied in this institution from **{{fromClass}}** in **{{fromYear}}** to **{{toClass}}** in **{{toYear}}**.\n\n"
           "The medium of instruction was {{medium}}.\n\nDuring this period the student's conduct and character were **{{conduct}}**.",
           align="justify", hl="none", lh=2, size=15),
      portrait_footer()])]),
  "fields": school_fields() + [F("fromClass", "From class", required=True, maxLength=40), F("fromYear", "From year", required=True, maxLength=10),
             F("toClass", "To class", required=True, maxLength=40), F("toYear", "To year", required=True, maxLength=10),
             F("medium", "Medium of instruction", "select", required=True, options=["English", "Hindi", "Telugu", "Tamil", "Kannada", "Other"], default="English"),
             F("conduct", "Conduct", "select", required=True, options=["Excellent", "Very Good", "Good", "Satisfactory"], default="Good")],
  "testData": {"recipientName": "Rahul Verma", "relation": "Son", "parentName": "Anil Verma", "enrolmentNo": "ADM-2016-0098",
               "fromClass": "Class I", "fromYear": "2016", "toClass": "Class X", "toYear": "2026", "medium": "English", "conduct": "Very Good"}})

tc_items = [("1. Name of the pupil", "recipientName"), ("2. Parent / guardian name", "parentName"), ("3. Nationality", "nationality"),
            ("4. Date of birth (in figures and words)", "{{formatDate dateOfBirth \"dd-MM-yyyy\"}} ({{dateInWords dateOfBirth}})"),
            ("5. Admission number", "enrolmentNo"), ("6. Date of admission", "{{formatDate admissionDate \"dd-MM-yyyy\"}}"),
            ("7. Class in which the pupil last studied", "lastClass"), ("8. Qualified for promotion", "promotion"),
            ("9. All dues paid", "duesPaid"), ("10. Date of leaving", "{{formatDate leavingDate \"dd-MM-yyyy\"}}"),
            ("11. Reason for leaving", "reason"), ("12. General conduct", "conduct"), ("13. Remarks", "remarks")]
S.append({"key": "transfer", "order": 6, "name": "Transfer Certificate", "category": "transfer",
  "description": "School leaving / transfer certificate with the standard numbered particulars.",
  "design": design("A4", "PORTRAIT", [10, 10, 10, 10], theme(font="'Times New Roman', Times, serif", size=13, border=pborder), [page("Certificate", [
      letterhead(), title("TRANSFER CERTIFICATE", 20, ls=2, underline=True, style={"marginBottomMm": 4}), nodate,
      block("fields", {"columns": 1, "labelWidthPct": 45, "separator": ":", "valueStyle": "dotted", "labelBold": False, "bordered": False,
                       "items": [{"label": l, "value": v} for l, v in tc_items]}, {"marginBottomMm": 4}),
      para("Certified that the above information is in accordance with the school register.", align="left", hl="none", lh=1.6, size=13),
      portrait_footer()])]),
  "fields": [F("recipientName", "Pupil name", required=True, disclose=True, maxLength=120),
             F("parentName", "Parent / guardian name", required=True, maxLength=120),
             F("nationality", "Nationality", default="Indian", maxLength=40),
             F("dateOfBirth", "Date of birth", "date", required=True),
             F("enrolmentNo", "Admission number", required=True, disclose=True, maxLength=40),
             F("admissionDate", "Date of admission", "date", required=True),
             F("lastClass", "Class last studied", required=True, disclose=True, maxLength=40),
             F("promotion", "Qualified for promotion", "select", required=True, options=["Yes", "No", "Not applicable"], default="Yes"),
             F("duesPaid", "All dues paid", "select", required=True, options=["Yes", "No"], default="Yes"),
             F("leavingDate", "Date of leaving", "date", required=True, disclose=True),
             F("reason", "Reason for leaving", required=True, default="Parent's request", maxLength=200),
             F("conduct", "General conduct", "select", required=True, options=["Excellent", "Very Good", "Good", "Satisfactory"], default="Good"),
             F("remarks", "Remarks", maxLength=300)],
  "testData": {"recipientName": "Fatima Khan", "parentName": "Imran Khan", "nationality": "Indian", "dateOfBirth": "2010-11-02",
               "enrolmentNo": "ADM-2015-0333", "admissionDate": "2015-06-10", "lastClass": "Class X", "promotion": "Yes",
               "duesPaid": "Yes", "leavingDate": "2026-04-30", "reason": "Relocation", "conduct": "Excellent", "remarks": ""}})

for s in S:
    json.dump(s, open(f"{OUT}/{s['key']}.json", "w"), indent=1)
print(len(S), "starters")
