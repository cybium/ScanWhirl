"""Compress-only public QA fiction; never replaces Paper/Library fixtures."""
from collections import namedtuple
Paper=namedtuple("Paper","width height marks")
PAGES=(
 Paper(800,1080,((300,520,(19,103,116)),(200,810,(28,156,106)))),
 Paper(800,1080,((460,565,(154,59,44)),(400,810,(31,101,161)))),
 Paper(800,1080,((590,610,(102,74,28)),(600,810,(129,57,148)))),
)

def pdf_bytes(title):
    """Three independently colored, asymmetric pages. No external fonts/assets/data."""
    assert title == "atlas-qa-fixture-paper"
    objects = {
        1: b"<< /Type /Catalog /Pages 2 0 R >>",
        2: b"<< /Type /Pages /Kids [4 0 R 6 0 R 8 0 R] /Count 3 >>",
        3: b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
    }
    for i, p in enumerate(PAGES):
        pid = 4 + 2 * i
        objects[pid] = (
            f"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 800 1080] "
            f"/Resources << /Font << /F1 3 0 R >> >> /Contents {pid+1} 0 R >>"
        ).encode()
        text = [f"{title} / fictional page {i+1}", "Workshop 17", "No real content"]
        ops = ["q", "1 1 1 rg 0 0 800 1080 re f"]
        for j, (x, y, color) in enumerate(p.marks):
            comps = " ".join(f"{c/255:.8f}" for c in color)
            w, h = ((340, 118), (159, 181))[j]
            ops.append(f"{comps} rg {x - w//2} {p.height - y - h//2} {w} {h} re f")
        ops.extend(["0.08 0.12 0.14 rg", "BT /F1 30 Tf 72 992 Td"])
        for k, line in enumerate(text):
            if k:
                ops.append("0 -36 Td")
            ops.append(f"({line}) Tj")
        ops.extend(["ET", "Q"])
        content = ("\n".join(ops) + "\n").encode("ascii")
        objects[pid+1] = f"<< /Length {len(content)} >>\nstream\n".encode() + content + b"endstream"
    out = bytearray(b"%PDF-1.4\n%\xe2\xe3\xcf\xd3\n")
    offsets = []
    for key, payload in sorted(objects.items()):
        offsets.append(len(out))
        out += f"{key} 0 obj\n".encode() + payload + b"\nendobj\n"
    xref = len(out)
    out += ("xref\n0 10\n0000000000 65535 f \n" + "".join(
        f"{start:010d} 00000 n \n" for start in offsets
    ) + f"trailer\n<< /Size 10 /Root 1 0 R >>\nstartxref\n{xref}\n%%EOF\n").encode()
    return bytes(out)

if __name__ == "__main__":
    import sys
    sys.stdout.buffer.write(pdf_bytes("atlas-qa-fixture-paper"))

