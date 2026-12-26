/**
 * Strict, fail-closed validation and normalization helpers for RORG Gateway Core.
 *
 * Implements:
 *  - P1.1 §6.1 Canonical repository identity (`github:<owner>/<repo>`)
 *  - P1.1 §6.2 Exact 40-hex lowercase commit SHA validation
 *  - P1.1 §6.3 Canonical path normalization & segment-boundary prefix matching
 *  - P1.2 §4.1 Strict JSON parsing rejecting duplicate object keys
 *  - D-RORG-02 Fine-grained PAT format screening
 */

import { LIMITS } from './types.mjs';

const OWNER_RE = /^[a-z0-9](?:[a-z0-9-]{0,37}[a-z0-9])?$/;
const REPO_RE = /^[a-z0-9._-]{1,100}$/;
const SHA_RE = /^[0-9a-f]{40}$/;
const FINE_GRAINED_PREFIX = 'github_pat_';
const FINE_GRAINED_MIN_LEN = FINE_GRAINED_PREFIX.length + 22;
const CLASSIC_PREFIXES = ['ghp_', 'gho_', 'ghu_', 'ghs_', 'ghr_'];
const ENCODED_FORBIDDEN_RE = /%2f|%5c|%2e|%00/i;
const SAFE_ID_RE = /^[A-Za-z0-9._-]{1,128}$/;

/**
 * Parse `{ provider, owner, repo }` or `"github:owner/repo"` or `"owner/repo"`
 * into `{ provider: "github", owner, repo, slug, canonicalId }`, or return null.
 */
export function parseCanonicalRepo(input) {
  let provider = 'github';
  let owner;
  let repo;

  if (typeof input === 'string') {
    if (!input || hasControlChars(input)) return null;
    const trimmed = input.trim().toLowerCase();
    let body = trimmed;
    if (trimmed.startsWith('github:')) {
      body = trimmed.slice('github:'.length);
    } else if (trimmed.includes(':')) {
      return null;
    }
    const parts = body.split('/');
    if (parts.length !== 2) return null;
    [owner, repo] = parts;
  } else if (input && typeof input === 'object' && !Array.isArray(input)) {
    if (typeof input.provider !== 'string' || typeof input.owner !== 'string' || typeof input.repo !== 'string') {
      return null;
    }
    if (hasControlChars(input.provider) || hasControlChars(input.owner) || hasControlChars(input.repo)) {
      return null;
    }
    provider = input.provider.trim().toLowerCase();
    owner = input.owner.trim().toLowerCase();
    repo = input.repo.trim().toLowerCase();
  } else {
    return null;
  }

  if (provider !== 'github') return null;
  if (!OWNER_RE.test(owner)) return null;
  if (!REPO_RE.test(repo) || repo === '.' || repo === '..') return null;
  const slug = `${owner}/${repo}`;
  return {
    provider,
    owner,
    repo,
    slug,
    canonicalId: `github:${slug}`,
  };
}

/** Strict 40-character lowercase hex commit SHA check (P1.1 §6.2). */
export function isValidCommitSha(sha) {
  return typeof sha === 'string' && SHA_RE.test(sha);
}

/** Safe identifier check for grantId, credentialId, taskId, etc. */
export function isSafeId(value) {
  return typeof value === 'string' && SAFE_ID_RE.test(value);
}

/** Validate a Git reference segment used in `/commits/{ref}` control queries. */
export function isSafeRef(ref) {
  if (typeof ref !== 'string' || ref.length === 0 || ref.length > 256) return false;
  if (hasControlChars(ref) || ref.includes('..') || ref.includes('\\') || ref.includes(' ') || ENCODED_FORBIDDEN_RE.test(ref)) {
    return false;
  }
  return !ref.startsWith('/') && !ref.endsWith('/');
}

/**
 * Normalize and validate a repository path per P1.1 §6.3.
 *
 * Returns `{ ok: true, path }` (where `""` represents repo root when `allowEmpty`)
 * or `{ ok: false, reason }`.
 */
export function normalizeRepoPath(raw, { allowEmpty = false } = {}) {
  if (typeof raw !== 'string') return { ok: false, reason: 'Path must be a string.' };
  if (raw.length === 0) {
    return allowEmpty ? { ok: true, path: '' } : { ok: false, reason: 'Path must not be empty.' };
  }
  if (hasControlChars(raw) || raw.includes('\\') || raw.includes('\u0000')) {
    return { ok: false, reason: 'Path contains forbidden characters.' };
  }
  if (ENCODED_FORBIDDEN_RE.test(raw)) {
    return { ok: false, reason: 'Path contains forbidden encoded sequences.' };
  }
  // Check double-encoded sequences by attempting a single decode and re-checking.
  let decoded = raw;
  try {
    decoded = decodeURIComponent(raw);
  } catch {
    return { ok: false, reason: 'Path contains invalid percent encoding.' };
  }
  if (decoded !== raw && (hasControlChars(decoded) || decoded.includes('\\') || decoded.includes('/') || decoded.includes('..') || ENCODED_FORBIDDEN_RE.test(decoded))) {
    return { ok: false, reason: 'Encoded path traversal rejected.' };
  }
  if (raw.startsWith('/') || raw.endsWith('/')) {
    return { ok: false, reason: 'Path must not start or end with /.' };
  }

  const byteLen = new TextEncoder().encode(raw).length;
  if (byteLen > LIMITS.MAX_PATH_BYTES) {
    return { ok: false, reason: 'Path exceeds maximum byte length.' };
  }

  const segments = raw.split('/');
  if (segments.length > LIMITS.MAX_PATH_SEGMENTS) {
    return { ok: false, reason: 'Path exceeds maximum segment depth.' };
  }
  for (const seg of segments) {
    if (seg.length === 0 || seg === '.' || seg === '..') {
      return { ok: false, reason: 'Path contains invalid segment.' };
    }
  }
  return { ok: true, path: raw };
}

/** Validate `allowedPaths` array for grant creation (P1.2 §4.1). */
export function validateAllowedPaths(allowedPaths) {
  if (!Array.isArray(allowedPaths) || allowedPaths.length === 0) {
    return { ok: false, reason: 'allowedPaths must be a non-empty array.' };
  }
  if (allowedPaths.length === 1 && allowedPaths[0] === '*') {
    return { ok: true, paths: ['*'] };
  }
  const normalized = [];
  for (const entry of allowedPaths) {
    if (entry === '*') {
      return { ok: false, reason: '"*" cannot be combined with other path prefixes.' };
    }
    const res = normalizeRepoPath(entry, { allowEmpty: false });
    if (!res.ok) return { ok: false, reason: `Invalid allowedPaths entry: ${res.reason}` };
    normalized.push(res.path);
  }
  return { ok: true, paths: [...new Set(normalized)] };
}

/**
 * Segment-boundary prefix match per P1.1 §6.3 #4:
 * `"src"` matches `"src"` and `"src/App.kt"`, NOT `"src-old/App.kt"`.
 */
export function isPathAllowed(path, allowedPaths) {
  if (!Array.isArray(allowedPaths) || allowedPaths.length === 0) return false;
  if (allowedPaths.length === 1 && allowedPaths[0] === '*') return true;
  if (path === '') return false;
  return allowedPaths.some((prefix) => path === prefix || path.startsWith(`${prefix}/`));
}

/**
 * True if `dirPath` is allowed itself OR is a strict ancestor directory of an
 * allowed prefix (so `/tree` can navigate down without leaking sibling names).
 */
export function isDirNavigable(dirPath, allowedPaths) {
  if (!Array.isArray(allowedPaths) || allowedPaths.length === 0) return false;
  if (allowedPaths.length === 1 && allowedPaths[0] === '*') return true;
  if (dirPath === '') return true;
  return allowedPaths.some(
    (prefix) => dirPath === prefix || dirPath.startsWith(`${prefix}/`) || prefix.startsWith(`${dirPath}/`),
  );
}

/**
 * Parse JSON strictly while rejecting duplicate keys in any object (P1.2 §4.1).
 */
export function parseStrictJson(rawText) {
  if (typeof rawText !== 'string') {
    return { ok: false, reason: 'Request body must be text.' };
  }
  const trimmed = rawText.trim();
  if (trimmed.length === 0) {
    return { ok: false, reason: 'Request body is empty.' };
  }
  let parsed;
  try {
    parsed = JSON.parse(trimmed);
  } catch {
    return { ok: false, reason: 'Malformed JSON.' };
  }
  if (hasDuplicateJsonKeys(trimmed)) {
    return { ok: false, reason: 'Duplicate JSON keys are not permitted.' };
  }
  return { ok: true, value: parsed };
}

/** Reject objects containing keys outside `allowedKeys` (P1.2 §4.1). */
export function findUnknownFields(obj, allowedKeys) {
  if (!obj || typeof obj !== 'object' || Array.isArray(obj)) return ['<root>'];
  const allowed = new Set(allowedKeys);
  return Object.keys(obj).filter((k) => !allowed.has(k));
}

/** Lightweight scanner to detect duplicate object keys in valid JSON text. */
function hasDuplicateJsonKeys(text) {
  let i = 0;
  const n = text.length;

  const skipWs = () => {
    while (i < n && (text[i] === ' ' || text[i] === '\t' || text[i] === '\r' || text[i] === '\n')) i++;
  };

  const readString = () => {
    const start = i;
    i++; // opening quote
    while (i < n) {
      const ch = text[i++];
      if (ch === '\\') {
        i++; // escaped char
      } else if (ch === '"') {
        return JSON.parse(text.slice(start, i));
      }
    }
    return '';
  };

  const scanValue = () => {
    skipWs();
    const ch = text[i];
    if (ch === '{') {
      i++;
      const keys = new Set();
      skipWs();
      if (text[i] === '}') {
        i++;
        return false;
      }
      while (i < n) {
        skipWs();
        if (text[i] !== '"') return true;
        const key = readString();
        if (keys.has(key)) return true;
        keys.add(key);
        skipWs();
        i++; // ':'
        if (scanValue()) return true;
        skipWs();
        if (text[i] === ',') {
          i++;
        } else if (text[i] === '}') {
          i++;
          return false;
        } else {
          return true;
        }
      }
      return false;
    }
    if (ch === '[') {
      i++;
      skipWs();
      if (text[i] === ']') {
        i++;
        return false;
      }
      while (i < n) {
        if (scanValue()) return true;
        skipWs();
        if (text[i] === ',') {
          i++;
        } else if (text[i] === ']') {
          i++;
          return false;
        } else {
          return true;
        }
      }
      return false;
    }
    if (ch === '"') {
      readString();
      return false;
    }
    while (i < n && text[i] !== ',' && text[i] !== '}' && text[i] !== ']' && !/\s/.test(text[i])) i++;
    return false;
  };

  return scanValue();
}

/**
 * Screen PAT token prefix per D-RORG-02.
 * Returns `"ok"`, `"classic"`, or `"invalid"`.
 */
export function classifyPatFormat(rawToken) {
  if (typeof rawToken !== 'string') return 'invalid';
  const token = rawToken.trim();
  if (!token || /\s/.test(token) || hasControlChars(token)) return 'invalid';
  if (CLASSIC_PREFIXES.some((p) => token.startsWith(p))) return 'classic';
  if (!token.startsWith(FINE_GRAINED_PREFIX) || token.length < FINE_GRAINED_MIN_LEN) return 'invalid';
  return 'ok';
}

/** Redact Class B `/v1/l/<token>/` segments from URLs and logs (P1.3 §5.5). */
export function redactLinkTokenInPath(pathname) {
  if (typeof pathname !== 'string') return '';
  return pathname.replace(/^\/v1\/l\/[^/]+(?=\/|$)/, '/v1/l/<REDACTED>');
}

/** Build canonical sorted query string for HMAC signing (P1.2 §2.1). */
export function canonicalPathWithSortedQuery(url) {
  const entries = [...url.searchParams.entries()].sort((a, b) => {
    const keyCmp = a[0] < b[0] ? -1 : a[0] > b[0] ? 1 : 0;
    if (keyCmp !== 0) return keyCmp;
    return a[1] < b[1] ? -1 : a[1] > b[1] ? 1 : 0;
  });
  if (entries.length === 0) return url.pathname;
  const qs = entries
    .map(([k, v]) => `${encodeURIComponent(k)}=${encodeURIComponent(v)}`)
    .join('&');
  return `${url.pathname}?${qs}`;
}

export function hasControlChars(str) {
  for (let i = 0; i < str.length; i++) {
    const code = str.charCodeAt(i);
    if (code < 0x20 || code === 0x7f) return true;
  }
  return false;
}
