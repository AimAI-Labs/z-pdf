import formatXml from "xml-formatter";

self.onmessage = ({ data }: MessageEvent<string>) => {
  try {
    const text = formatXml(data, {
      indentation: "  ",
      lineSeparator: "\n",
      collapseContent: true,
      strictMode: true,
    });
    self.postMessage({ text });
  } catch {
    self.postMessage({ text: null });
  }
};
