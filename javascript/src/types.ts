export type TranscriptType = "any" | "manual" | "generated";
/** Where a result came from. "transcriptyt" results used quota. */
export type Source = "youtube" | "transcriptyt";

export interface Snippet {
  text: string;
  /** Seconds. */
  start: number;
  /** Seconds. */
  duration: number;
}

export interface Transcript {
  videoId: string;
  language: string;
  languageCode: string;
  isGenerated: boolean;
  snippets: Snippet[];
  source: Source;
}

export interface TranscriptTrack {
  language: string;
  languageCode: string;
  isGenerated: boolean;
  isTranslatable: boolean;
}

export interface TranscriptList {
  videoId: string;
  transcripts: TranscriptTrack[];
  source: Source;
}

export interface FetchOptions {
  /** Language codes in priority order. Default ["en"]. */
  languages?: readonly string[];
  /** Default "any": manual captions first, then automatic ones. */
  type?: TranscriptType;
  /** Keep tags such as <i> and <b>. Default false. */
  preserveFormatting?: boolean;
}

export interface Image {
  url: string;
  width: number;
  height: number;
}

/** The API's answer, with its own field names. */
export interface VideoMetadata {
  video_id: string;
  title: string;
  description: string;
  author: string;
  channel_id: string;
  length_seconds: number;
  view_count: number | null;
  keywords: string[];
  thumbnails: Image[];
  publish_date: string | null;
  is_live_content: boolean;
  is_members_only: boolean;
  members_only_reason: string | null;
}

/** The API's answer, with its own field names. */
export interface ChannelMetadata {
  channel_id: string;
  handle: string | null;
  title: string;
  description: string;
  vanity_url: string | null;
  subscriber_count_text: string | null;
  video_count: number | null;
  view_count: number | null;
  keywords: string[];
  country: string | null;
  avatars: Image[];
  banners: Image[];
  is_family_safe: boolean | null;
}
