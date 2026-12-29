const VIDEO_ID = /^[A-Za-z0-9_-]{11}$/;
const CHANNEL_ID = /^UC[A-Za-z0-9_-]{22}$/;
const HANDLE = /^[A-Za-z0-9._-]{3,30}$/;

/** The parsed URL when it is an http(s) YouTube URL without credentials. */
function youtubeUrl(value: string): { url: URL; short: boolean } | undefined {
  if (/[\\\u0000-\u0020\u007f-\u009f]/.test(value)) return undefined;
  const text = value.split("?", 1)[0]!.includes("://") ? value : `https://${value}`;
  let url: URL;
  try {
    url = new URL(text);
  } catch {
    return undefined;
  }
  if (!/^https?:$/.test(url.protocol) || url.username || url.password) return undefined;
  const host = url.hostname.replace(/\.$/, "");
  if (host === "youtu.be" || host === "www.youtu.be") return { url, short: true };
  const known = ["youtube.com", "youtube-nocookie.com"].some((d) => host === d || host.endsWith(`.${d}`));
  return known ? { url, short: false } : undefined;
}

/** The 11-character ID from an ID or a YouTube video URL, or undefined. */
export function extractVideoId(value: string): string | undefined {
  const text = value.trim();
  if (VIDEO_ID.test(text)) return text;
  const parsed = youtubeUrl(text);
  if (!parsed) return undefined;
  const { url, short } = parsed;
  const candidate = short
    ? url.pathname.replace(/^\/+/, "").split("/")[0]
    : url.searchParams.get("v") || /^\/(?:shorts|embed|live|v)\/([^/]+)/.exec(url.pathname)?.[1];
  return candidate && VIDEO_ID.test(candidate) ? candidate : undefined;
}

/** A UC... channel ID or an @handle from an ID, handle or channel URL, or undefined. */
export function extractChannelRef(value: string): string | undefined {
  let text = value.trim();
  if (text.includes("/")) {
    const parsed = youtubeUrl(text);
    if (!parsed || parsed.short) return undefined;
    const match = /^\/(?:channel\/(UC[^/]+)|(@[^/]+))(?:\/|$)/.exec(parsed.url.pathname);
    if (!match) return undefined;
    text = (match[1] ?? match[2])!;
  }
  if (CHANNEL_ID.test(text)) return text;
  const handle = text.replace(/^@/, "");
  return HANDLE.test(handle) ? `@${handle}` : undefined;
}
