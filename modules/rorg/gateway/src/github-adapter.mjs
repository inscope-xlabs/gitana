/**
 * GitHub Read-Only Provider Adapter (`P3.2`).
 *
 * Structurally enforces the P1.2 §7 GET-only upstream allowlist:
 *   - GET /repos/{owner}/{repo}
 *   - GET /repos/{owner}/{repo}/branches
 *   - GET /repos/{owner}/{repo}/commits/{ref}
 *   - GET /repos/{owner}/{repo}/contents/{path}?ref={baseSha}
 *   - GET /repos/{owner}/{repo}/git/trees/{sha}
 *   - GET /repos/{owner}/{repo}/git/blobs/{blob_sha}
 *
 * No POST/PUT/PATCH/DELETE methods exist in this module. Public repositories
 * are fetched anonymously (`pat = null`) by default (`rorg-v1.md` §2).
 *
 * Note: Raw file downloads stream directly with `X-RORG-Blob-SHA` and
 * `X-RORG-Base-SHA` without buffering in Worker memory (`P1.2` §4.3).
 */

import { ERROR_CODES, LIMITS } from './types.mjs';
import { sha256Hex } from './crypto.mjs';

const GITHUB_API_BASE = 'https://api.github.com';
const GITHUB_API_VERSION = '2022-11-28';

export class ProviderError extends Error {
  constructor(status, code, message, { retryable = false, retryAfter = null } = {}) {
    super(message);
    this.name = 'ProviderError';
    this.status = status;
    this.code = code;
    this.retryable = retryable;
    this.retryAfter = retryAfter;
  }
}

export function createGitHubReadOnlyAdapter({
  fetchImpl = globalThis.fetch.bind(globalThis),
  timeoutMs = LIMITS.UPSTREAM_TIMEOUT_MS,
} = {}) {
  async function githubGet(path, { pat = null, accept = 'application/vnd.github+json' } = {}) {
    if (!path.startsWith('/repos/')) {
      throw new ProviderError(403, ERROR_CODES.WRITE_NOT_PERMITTED, 'Upstream path outside allowlist.');
    }
    const headers = new Headers({
      Accept: accept,
      'X-GitHub-Api-Version': GITHUB_API_VERSION,
      'User-Agent': 'gitana-rorg-gateway/1.0',
    });
    if (pat) {
      headers.set('Authorization', `Bearer ${pat}`);
    }

    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), timeoutMs);
    let response;
    try {
      response = await fetchImpl(`${GITHUB_API_BASE}${path}`, {
        method: 'GET',
        headers,
        signal: controller.signal,
        redirect: 'follow',
      });
    } catch (err) {
      if (err && err.name === 'AbortError') {
        throw new ProviderError(504, ERROR_CODES.UPSTREAM_TIMEOUT, 'GitHub request timed out.', {
          retryable: true,
        });
      }
      throw new ProviderError(502, ERROR_CODES.UPSTREAM_ERROR, 'Could not reach GitHub.', {
        retryable: true,
      });
    } finally {
      clearTimeout(timer);
    }

    if (!response.ok) {
      mapGitHubError(response);
    }
    return response;
  }

  function mapGitHubError(response) {
    const status = response.status;
    const retryAfter = response.headers.get('Retry-After');
    const remaining = response.headers.get('X-RateLimit-Remaining');
    if (status === 429 || (status === 403 && (remaining === '0' || retryAfter !== null))) {
      throw new ProviderError(429, ERROR_CODES.RATE_LIMITED, 'Upstream GitHub rate limit exceeded.', {
        retryable: true,
        retryAfter: retryAfter ?? '60',
      });
    }
    if (status === 401) {
      throw new ProviderError(403, ERROR_CODES.PAT_VALIDATION_FAILED, 'Upstream credential rejected.');
    }
    if (status === 403) {
      throw new ProviderError(403, ERROR_CODES.PAT_VALIDATION_FAILED, 'Upstream access refused.');
    }
    if (status === 404) {
      throw new ProviderError(404, ERROR_CODES.NOT_FOUND, 'Repository resource not found.');
    }
    throw new ProviderError(502, ERROR_CODES.UPSTREAM_ERROR, 'Upstream GitHub error.', {
      retryable: status >= 500,
    });
  }

  function encodeRepoPath(repoPath) {
    return repoPath
      .split('/')
      .filter((s) => s.length > 0)
      .map((s) => encodeURIComponent(s))
      .join('/');
  }

  /**
   * GitHub's contents API follows a symlink to a normal file and returns the
   * target, which may sit outside the grant's `allowedPaths`. The parent
   * directory listing shows the tree entry itself, so require that entry to be
   * a plain file whose blob ID equals the one served. Fails closed, including
   * when the entry is missing from a listing truncated at 1,000 entries.
   */
  async function assertNotSymlink(repo, filePath, blobSha, baseSha, pat) {
    const parent = filePath.split('/').slice(0, -1).join('/');
    const encoded = parent ? `/${encodeRepoPath(parent)}` : '';
    const resp = await githubGet(
      `/repos/${repo.owner}/${repo.repo}/contents${encoded}?ref=${encodeURIComponent(baseSha)}`,
      { pat },
    );
    const listing = await resp.json();
    const entry = Array.isArray(listing) ? listing.find((e) => e.path === filePath) : undefined;
    if (!entry || entry.type !== 'file' || !blobSha || entry.sha !== blobSha) {
      throw new ProviderError(403, ERROR_CODES.PATH_FORBIDDEN, 'Path is a symlink or cannot be verified as a regular file.');
    }
  }

  return {
    /** GET /repos/{owner}/{repo} */
    async getRepo(repo, { pat = null } = {}) {
      const resp = await githubGet(`/repos/${repo.owner}/${repo.repo}`, { pat });
      const data = await resp.json();
      const returnedFullName = typeof data.full_name === 'string' ? data.full_name.toLowerCase() : '';
      if (returnedFullName !== repo.slug) {
        throw new ProviderError(403, ERROR_CODES.REPO_MISMATCH, 'Upstream repository identity mismatch.');
      }
      return {
        canonicalRepoId: repo.canonicalId,
        visibility: data.private === true ? 'private' : 'public',
        defaultBranch: typeof data.default_branch === 'string' ? data.default_branch : null,
      };
    },

    /** GET /repos/{owner}/{repo}/branches */
    async listBranches(repo, { pat = null, page = 1, perPage = LIMITS.TREE_DEFAULT_LIMIT } = {}) {
      const capped = Math.min(Math.max(1, perPage), LIMITS.TREE_MAX_LIMIT);
      const safePage = Math.max(1, page);
      const resp = await githubGet(
        `/repos/${repo.owner}/${repo.repo}/branches?per_page=${capped}&page=${safePage}`,
        { pat },
      );
      const list = await resp.json();
      if (!Array.isArray(list)) {
        throw new ProviderError(502, ERROR_CODES.UPSTREAM_ERROR, 'Unexpected branch list response.');
      }
      const branches = list.map((b) => ({
        name: b.name,
        commitSha: b.commit?.sha ?? null,
        protected: Boolean(b.protected),
      }));
      return {
        branches,
        nextPage: branches.length === capped ? safePage + 1 : null,
      };
    },

    /** GET /repos/{owner}/{repo}/commits/{ref} */
    async resolveCommit(repo, ref, { pat = null } = {}) {
      const resp = await githubGet(
        `/repos/${repo.owner}/${repo.repo}/commits/${encodeURIComponent(ref)}`,
        { pat },
      );
      const data = await resp.json();
      return {
        commitSha: data.sha,
        message: typeof data.commit?.message === 'string' ? data.commit.message : null,
        committedAt: data.commit?.committer?.date ?? data.commit?.author?.date ?? null,
        treeSha: data.commit?.tree?.sha ?? null,
        parents: Array.isArray(data.parents) ? data.parents.map((p) => p.sha).filter(Boolean) : [],
      };
    },

    /**
     * GET /repos/{owner}/{repo}/contents/{path}?ref={baseSha}
     * Returns directory entries when the path resolves to a directory.
     */
    async listDirectory(repo, dirPath, baseSha, { pat = null } = {}) {
      const encoded = dirPath ? `/${encodeRepoPath(dirPath)}` : '';
      const resp = await githubGet(
        `/repos/${repo.owner}/${repo.repo}/contents${encoded}?ref=${encodeURIComponent(baseSha)}`,
        { pat },
      );
      const data = await resp.json();
      if (!Array.isArray(data)) {
        throw new ProviderError(400, ERROR_CODES.INVALID_REQUEST, 'Requested path is not a directory.');
      }
      const prefix = dirPath ? `${dirPath}/` : '';
      if (data.some((entry) => entry.path !== `${prefix}${entry.name}`)) {
        throw new ProviderError(403, ERROR_CODES.PATH_FORBIDDEN, 'Directory resolves to a different path.');
      }
      return data
        .map((entry) => ({
          name: entry.name,
          path: entry.path,
          type: entry.type === 'dir' ? 'dir' : 'file',
          sizeBytes: entry.type === 'dir' ? null : (typeof entry.size === 'number' ? entry.size : null),
          sha: entry.sha ?? null,
        }))
        .sort((a, b) => (a.path < b.path ? -1 : a.path > b.path ? 1 : 0));
    },

    /**
     * Retrieve single file metadata & JSON body (capped at `MAX_FILE_JSON_BYTES`).
     */
    async getFileJson(repo, filePath, baseSha, { pat = null } = {}) {
      const metaResp = await githubGet(
        `/repos/${repo.owner}/${repo.repo}/contents/${encodeRepoPath(filePath)}?ref=${encodeURIComponent(baseSha)}`,
        { pat },
      );
      const meta = await metaResp.json();
      if (Array.isArray(meta) || meta.type !== 'file') {
        throw new ProviderError(400, ERROR_CODES.INVALID_REQUEST, 'Requested path is not a file.');
      }
      await assertNotSymlink(repo, filePath, meta.sha, baseSha, pat);
      const sizeBytes = typeof meta.size === 'number' ? meta.size : 0;
      if (sizeBytes > LIMITS.MAX_FILE_JSON_BYTES) {
        throw new ProviderError(
          413,
          ERROR_CODES.PAYLOAD_TOO_LARGE,
          'File exceeds 1 MiB JSON cap; use format=raw (max 5 MiB) or narrow scope.',
        );
      }

      let rawBytes;
      if (typeof meta.content === 'string' && meta.encoding === 'base64') {
        const cleanB64 = meta.content.replace(/\s+/g, '');
        const binary = atob(cleanB64);
        rawBytes = new Uint8Array(binary.length);
        for (let i = 0; i < binary.length; i++) rawBytes[i] = binary.charCodeAt(i);
      } else {
        const blobResp = await githubGet(
          `/repos/${repo.owner}/${repo.repo}/git/blobs/${encodeURIComponent(meta.sha)}`,
          { pat, accept: 'application/vnd.github.raw+json' },
        );
        const buf = await blobResp.arrayBuffer();
        if (buf.byteLength > LIMITS.MAX_FILE_JSON_BYTES) {
          throw new ProviderError(413, ERROR_CODES.PAYLOAD_TOO_LARGE, 'File exceeds 1 MiB JSON cap.');
        }
        rawBytes = new Uint8Array(buf);
      }

      // Binary files are returned as bytes, never decoded as text (P1.2 §4.3).
      let content = null;
      if (!rawBytes.includes(0)) {
        try {
          content = new TextDecoder('utf-8', { fatal: true, ignoreBOM: true }).decode(rawBytes);
        } catch {
          content = null;
        }
      }
      if (content === null) {
        return { binary: true, bytes: rawBytes, blobSha: meta.sha };
      }
      const hash = await sha256Hex(rawBytes);
      return {
        canonicalRepoId: repo.canonicalId,
        baseSha,
        path: filePath,
        blobSha: meta.sha ?? null,
        sizeBytes: rawBytes.byteLength,
        encoding: 'utf-8',
        content,
        sha256: hash,
        truncated: false,
        contentTrust: 'untrusted',
      };
    },

    /**
     * Stream a single file's raw bytes directly from GitHub (`format=raw`).
     * Never buffers the full file body to hash it (P1.2 §4.3).
     */
    async getFileRawStream(repo, filePath, baseSha, { pat = null } = {}) {
      const metaResp = await githubGet(
        `/repos/${repo.owner}/${repo.repo}/contents/${encodeRepoPath(filePath)}?ref=${encodeURIComponent(baseSha)}`,
        { pat },
      );
      const meta = await metaResp.json();
      if (Array.isArray(meta) || meta.type !== 'file' || !meta.sha) {
        throw new ProviderError(400, ERROR_CODES.INVALID_REQUEST, 'Requested path is not a file.');
      }
      await assertNotSymlink(repo, filePath, meta.sha, baseSha, pat);
      if (typeof meta.size === 'number' && meta.size > LIMITS.MAX_FILE_RAW_BYTES) {
        throw new ProviderError(
          413,
          ERROR_CODES.PAYLOAD_TOO_LARGE,
          'File exceeds 5 MiB raw download limit.',
        );
      }

      const blobResp = await githubGet(
        `/repos/${repo.owner}/${repo.repo}/git/blobs/${encodeURIComponent(meta.sha)}`,
        { pat, accept: 'application/vnd.github.raw+json' },
      );
      const contentLength = Number(blobResp.headers.get('Content-Length') ?? '0');
      if (Number.isFinite(contentLength) && contentLength > LIMITS.MAX_FILE_RAW_BYTES) {
        throw new ProviderError(413, ERROR_CODES.PAYLOAD_TOO_LARGE, 'File exceeds 5 MiB raw download limit.');
      }

      return {
        body: blobResp.body,
        blobSha: meta.sha,
        sizeBytes: typeof meta.size === 'number' ? meta.size : null,
      };
    },
  };
}
