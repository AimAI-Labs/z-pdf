export function triggerPdfDownload(bytes: Uint8Array, filename: string): void {
  const normalized = filename.toLowerCase().endsWith(".pdf") ? filename : `${filename}.pdf`;
  const blob = new Blob([bytes as BlobPart], { type: "application/pdf" });
  triggerBlobDownload(blob, normalized);
}

export function triggerTextDownload(
  text: string,
  filename: string,
  mimeType = "text/plain;charset=utf-8",
): void {
  const blob = new Blob([text], { type: mimeType });
  triggerBlobDownload(blob, filename);
}

function triggerBlobDownload(blob: Blob, filename: string): void {
  const url = URL.createObjectURL(blob);
  const link = window.document.createElement("a");
  link.href = url;
  link.download = filename;
  window.document.body.appendChild(link);
  link.click();
  link.remove();
  window.setTimeout(() => URL.revokeObjectURL(url), 1000);
}
