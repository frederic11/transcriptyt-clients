import type { Snippet } from "./types.js";

function timestamp(seconds: number, separator: string): string {
  const total = Math.round(seconds * 1000);
  const pad = (value: number, width = 2) => String(value).padStart(width, "0");
  return (
    `${pad(Math.floor(total / 3_600_000))}:${pad(Math.floor(total / 60_000) % 60)}:` +
    `${pad(Math.floor(total / 1000) % 60)}${separator}${pad(total % 1000, 3)}`
  );
}

/** Snippets as plain text without timestamps, SubRip or WebVTT. A cue ends when the next one starts. */
export function formatSnippets(snippets: readonly Snippet[], format: "text" | "srt" | "webvtt"): string {
  if (format === "text") return snippets.map((s) => s.text).join("\n");
  const srt = format === "srt";
  const cues = snippets.map((snippet, i) => {
    const end = Math.min(snippet.start + snippet.duration, snippets[i + 1]?.start ?? Infinity);
    const separator = srt ? "," : ".";
    const time = `${timestamp(snippet.start, separator)} --> ${timestamp(end, separator)}`;
    return srt ? `${i + 1}\n${time}\n${snippet.text}` : `${time}\n${snippet.text.replaceAll("-->", "--&gt;")}`;
  });
  return `${srt ? "" : "WEBVTT\n\n"}${cues.join("\n\n")}\n`;
}
