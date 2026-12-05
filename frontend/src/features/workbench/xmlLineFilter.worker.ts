self.onmessage = ({ data }: MessageEvent<{ text: string; keyword: string }>) => {
  const lines = data.text.split(/\r\n|\r|\n/);
  const matched: string[] = [];
  const lineNumbers: number[] = [];
  for (const [index, line] of lines.entries()) {
    if (line.toLowerCase().includes(data.keyword)) {
      matched.push(line);
      lineNumbers.push(index + 1);
    }
  }
  self.postMessage({ text: matched.join("\n"), lineNumbers });
};
