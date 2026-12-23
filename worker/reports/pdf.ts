/** Minimal dependency-free PDF writer for downloadable operational reports. Text is normalized to ASCII. */
export function buildTextPdf(title: string, body: string, generatedAt = new Date().toISOString()): Uint8Array {
  const clean = (s: string) => s.normalize("NFKD").replace(/[^\\x20-\\x7E]/g, "?").replace(/\\\\/g, "\\\\\\\\").replace(/\\(/g, "\\\\(").replace(/\\)/g, "\\\\)");
  const raw = [title, "Generated: " + generatedAt, "", ...body.replace(/\\r/g, "").split("\\n")];
  const lines: string[] = [];
  for (const line of raw) {
    if (!line) { lines.push(""); continue; }
    let rest = line;
    while (rest.length > 96) { let cut = rest.lastIndexOf(" ", 96); if (cut < 40) cut = 96; lines.push(rest.slice(0, cut)); rest = rest.slice(cut).trimStart(); }
    lines.push(rest);
  }
  const pages: string[][] = [];
  for (let i = 0; i < lines.length; i += 48) pages.push(lines.slice(i, i + 48));
  if (!pages.length) pages.push([]);
  const objects: string[] = [];
  const add = (s: string) => { objects.push(s); return objects.length; };
  const catalogId = add("");
  const pagesId = add("");
  const fontId = add("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>");
  const pageIds: number[] = [];
  for (const page of pages) {
    const stream = ["BT", "/F1 9 Tf", "48 794 Td", "12 TL", ...page.map((line, i) => (i ? "T* " : "") + "(" + clean(line) + ") Tj"), "ET"].join("\\n");
    const streamId = add("<< /Length " + stream.length + " >>\\nstream\\n" + stream + "\\nendstream");
    const pageId = add("<< /Type /Page /Parent " + pagesId + " 0 R /MediaBox [0 0 612 842] /Resources << /Font << /F1 " + fontId + " 0 R >> >> /Contents " + streamId + " 0 R >>");
    pageIds.push(pageId);
  }
  objects[catalogId - 1] = "<< /Type /Catalog /Pages " + pagesId + " 0 R >>";
  objects[pagesId - 1] = "<< /Type /Pages /Kids [" + pageIds.map(id => id + " 0 R").join(" ") + "] /Count " + pageIds.length + " >>";
  let pdf = "%PDF-1.4\\n%ETI\\n";
  const offsets = [0];
  objects.forEach((obj, i) => { offsets.push(pdf.length); pdf += (i + 1) + " 0 obj\\n" + obj + "\\nendobj\\n"; });
  const xref = pdf.length;
  pdf += "xref\\n0 " + (objects.length + 1) + "\\n0000000000 65535 f \\n";
  for (let i = 1; i < offsets.length; i++) pdf += String(offsets[i]).padStart(10, "0") + " 00000 n \\n";
  pdf += "trailer\\n<< /Size " + (objects.length + 1) + " /Root " + catalogId + " 0 R >>\\nstartxref\\n" + xref + "\\n%%EOF";
  return new TextEncoder().encode(pdf);
}