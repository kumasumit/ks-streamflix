#!/usr/bin/env bash
# Makes the device round's test data, only under ~/aiDevTest/sf-round (generated, never real media), and writes seed.json there.
#   seed-data.sh            idempotent: files that exist are kept (SEED_REFRESH=1 makes them again)
# Needs python3, macOS textutil / cupsfilter / swiftc (documents), ffmpeg (clips, photo, song; skipped without it).
# The Slow Horses episode stays where it is (~/aiDevTest/sf-075/TV): the seed points the Series library at that folder, read-only; nothing is copied.
set -u
HOME_DIR="${HOME:?}"; R="$HOME_DIR/aiDevTest/sf-round"
case "$R" in "$HOME_DIR"/aiDevTest/sf-round) ;; *) echo "bad folder $R" >&2; exit 1;; esac
mkdir -p "$R/docs" "$R/movies" "$R/songs" "$R/photos" "$R/.bin"
refresh() { [ -n "${SEED_REFRESH:-}" ] || [ ! -s "$1" ]; }
FF="$(command -v ffmpeg || true)"

# ---- documents (the same names and unique words as the 2026-12-14 test round) ----
if refresh "$R/docs/multipage-report.pdf"; then
  # a hand-written 12-page PDF: a big "PAGE n" heading (the device round reads it from the screenshot) and 45 small lines per page
  python3 -I - "$R/docs/multipage-report.pdf" <<'P'
import sys
objs = []
def add(b): objs.append(b); return len(objs)
add(b"<< /Type /Catalog /Pages 2 0 R >>"); add(b"")           # 1 catalog, 2 pages (filled below)
font = add(b"<< /Type /Font /Subtype /Type1 /BaseFont /Courier >>"); bold = add(b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold >>")
kids = []
for p in range(1, 13):
    body = [f"BT /F2 60 Tf 72 740 Td (PAGE {p}) Tj ET"]
    lines = (["Chapter one fenwickrune begins here."] if p == 1 else []) + [f"Page-block {p} line {i}: lorem ipsum filler text for the generated test document." for i in range(1, 46)]
    body.append("BT /F1 9 Tf 12 TL 40 700 Td " + " ".join(f"({l}) Tj T*" for l in lines) + " ET")
    stream = "\n".join(body).encode()
    c = add(b"<< /Length %d >>\nstream\n" % len(stream) + stream + b"\nendstream")
    kids.append(add(b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents %d 0 R /Resources << /Font << /F1 %d 0 R /F2 %d 0 R >> >> >>" % (c, font, bold)))
objs[1] = b"<< /Type /Pages /Count 12 /Kids [" + b" ".join(b"%d 0 R" % k for k in kids) + b"] >>"
out = bytearray(b"%PDF-1.4\n"); offs = []
for i, o in enumerate(objs, 1):
    offs.append(len(out)); out += b"%d 0 obj\n" % i + o + b"\nendobj\n"
x = len(out); out += b"xref\n0 %d\n0000000000 65535 f \n" % (len(objs) + 1)
for o in offs: out += b"%010d 00000 n \n" % o
out += b"trailer\n<< /Size %d /Root 1 0 R >>\nstartxref\n%d\n%%%%EOF\n" % (len(objs) + 1, x)
open(sys.argv[1], "wb").write(out)
P
fi
if refresh "$R/docs/locked-secret.pdf" && [ -s "$R/docs/multipage-report.pdf" ]; then
  if [ ! -x "$R/.bin/enc" ]; then
    cat > "$R/.bin/enc.swift" <<'S'
import PDFKit
let d = PDFDocument(url: URL(fileURLWithPath: CommandLine.arguments[1]))!
_ = d.write(to: URL(fileURLWithPath: CommandLine.arguments[2]), withOptions: [PDFDocumentWriteOption.userPasswordOption: "test-pdf-pass", PDFDocumentWriteOption.ownerPasswordOption: "test-pdf-owner"])
S
    swiftc -O "$R/.bin/enc.swift" -o "$R/.bin/enc" 2>/dev/null
  fi
  [ -x "$R/.bin/enc" ] && "$R/.bin/enc" "$R/docs/multipage-report.pdf" "$R/docs/locked-secret.pdf"
fi
if refresh "$R/docs/legacy-letter.doc"; then
  printf 'Legacy letter. The glimmerfoxtrot paragraph is the second one.\n' > "$R/docs/.l.txt"
  textutil -convert doc "$R/docs/.l.txt" -output "$R/docs/legacy-letter.doc" 2>/dev/null; rm -f "$R/docs/.l.txt"
fi
if refresh "$R/docs/contract-draft.docx"; then
  printf 'Contract draft. The clause about quorblatz indemnity is on page one.\n' > "$R/docs/.c.txt"
  textutil -convert docx "$R/docs/.c.txt" -output "$R/docs/contract-draft.docx" 2>/dev/null; rm -f "$R/docs/.c.txt"
fi
if refresh "$R/docs/budget-sheet.xlsx"; then
  python3 -I - "$R/docs/budget-sheet.xlsx" <<'P'
import sys, zipfile
x = '<?xml version="1.0" encoding="UTF-8"?>'
ns = 'xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"'
with zipfile.ZipFile(sys.argv[1], "w", zipfile.ZIP_DEFLATED) as z:
    z.writestr("[Content_Types].xml", x + '<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/><Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/><Override PartName="/xl/sharedStrings.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sharedStrings+xml"/></Types>')
    z.writestr("_rels/.rels", x + '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/></Relationships>')
    z.writestr("xl/workbook.xml", x + f'<workbook {ns} xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Budget" sheetId="1" r:id="rId1"/></sheets></workbook>')
    z.writestr("xl/_rels/workbook.xml.rels", x + '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/><Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/sharedStrings" Target="sharedStrings.xml"/></Relationships>')
    z.writestr("xl/sharedStrings.xml", x + f'<sst {ns} count="3" uniqueCount="3"><si><t>item</t></si><si><t>amount</t></si><si><t>zeppelinwort</t></si></sst>')
    z.writestr("xl/worksheets/sheet1.xml", x + f'<worksheet {ns}><sheetData><row r="1"><c r="A1" t="s"><v>0</v></c><c r="B1" t="s"><v>1</v></c></row><row r="2"><c r="A2" t="s"><v>2</v></c><c r="B2"><v>42</v></c></row></sheetData></worksheet>')
P
fi
refresh "$R/docs/fruit-table.csv" && printf 'name,qty,note\napple,3,crisp\npear,5,juicy\nkumquatzo,7,rare\n' > "$R/docs/fruit-table.csv"
refresh "$R/docs/garden-plan.md" && printf '# Garden plan\n\nThe marzipanix border needs planting in spring.\n\n- tulips\n- roses\n' > "$R/docs/garden-plan.md"
refresh "$R/docs/harvest-notes.txt" && printf 'Plain notes about the harvest. Secret word: plumbaggio appears here.\nLine two.\n' > "$R/docs/harvest-notes.txt"

# a long list: the list-place check goes far down it (sorted last, so the real documents stay at the top)
for i in 01 02 03 04 05 06 07 08 09 10 11 12; do refresh "$R/docs/zz-extra-$i.txt" && printf 'Filler document %s for a long list.\n' "$i" > "$R/docs/zz-extra-$i.txt"; done

# ---- short normal clips (H.264 + AAC, direct play), a photo and a song: made here, test-only ----
if [ -n "$FF" ]; then
  n=0
  for t in "Round Clip One (2021)" "Round Clip Two (2022)"; do
    n=$((n + 1))
    refresh "$R/movies/$t.mp4" && "$FF" -loglevel error -y -f lavfi -i "testsrc=duration=150:size=640x360:rate=24" -f lavfi -i "sine=frequency=$((330 + n * 110)):duration=150" \
      -c:v libx264 -preset ultrafast -pix_fmt yuv420p -c:a aac -shortest -movflags +faststart "$R/movies/$t.mp4"
  done
  refresh "$R/photos/test-pattern.jpg" && "$FF" -loglevel error -y -f lavfi -i "testsrc2=size=1280x720:rate=1" -frames:v 1 "$R/photos/test-pattern.jpg"
  refresh "$R/songs/test-tone.mp3" && "$FF" -loglevel error -y -f lavfi -i "sine=frequency=440:duration=20" -c:a libmp3lame "$R/songs/test-tone.mp3"
else
  echo "seed-data: ffmpeg not found, so no clips, photo or song (their checks will SKIP)" >&2
fi

# ---- the seed (passwords are made once and kept in seed.json, mode 600; never printed) ----
SLOW="$HOME_DIR/aiDevTest/sf-075/TV"
python3 -I - "$R" "$SLOW" <<'P'
import json, os, secrets, sys
r, slow = sys.argv[1], sys.argv[2]
path = os.path.join(r, "seed.json")
old = json.load(open(path)) if os.path.exists(path) else {}
pw = lambda k: old.get(k, {}).get("password") or secrets.token_urlsafe(12)
libs = [("Movies", "movies", f"{r}/movies"), ("Series", "shows", slow), ("Songs", "songs", f"{r}/songs"), ("Photos", "photos", f"{r}/photos"), ("Documents", "documents", f"{r}/docs")]
seed = {"owner": {"name": "dev-owner", "password": pw("owner")}, "viewer": {"name": "dev-viewer", "password": pw("viewer")}, "pin": "4821",
        "libraries": [{"name": n, "kind": k, "folders": [f]} for n, k, f in libs if os.path.isdir(f) and os.listdir(f)],
        "profiles": [{"name": "dev-kid", "password": (old.get("profiles") or [{}])[0].get("password") or secrets.token_urlsafe(12), "pin": "2468"}]}
fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
with os.fdopen(fd, "w") as f: json.dump(seed, f, indent=1)
print("seed libraries:", ", ".join(l["name"] for l in seed["libraries"]))
P
