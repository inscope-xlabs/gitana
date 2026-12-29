/**
 * Read-only verification of a fine-grained PAT (RIR-006, credential model §4).
 *
 * This is the credential validator service of API contract §7: the only code that
 * sends a POST to GitHub, and only the six fixed, deliberately invalid requests
 * below. It must never be imported by the data plane or the content adapter.
 *
 * In order, stopping at the first failure: the repository is the one requested and
 * private; the token lists no other private repository (CR-RORG-004); every probe
 * is refused for lack of permission.
 */

const API = 'https://api.github.com';
const REFUSAL = 'Resource not accessible by personal access token';
const MAX_LIST_PAGES = 10;

const PROBES = Object.freeze([
  ['Contents write', '/git/refs', { ref: 'refs/heads/rorg-probe', sha: '0'.repeat(40) }],
  ['Pull requests write', '/pulls', {}],
  ['Issues write', '/issues', {}],
  ['Administration write', '/keys', {}],
  ['Webhooks write', '/hooks', { name: 'rorg-invalid' }],
  ['Actions variables write', '/actions/variables', {}],
]);

const refused = (reason) => ({ ok: false, probeStatus: 'AMBIGUOUS_REFUSED', reason });
const writeCapable = (reason) => ({ ok: false, probeStatus: 'FAILED_WRITE_CAPABLE', reason });

export function createGitHubPatVerifier({
  fetchImpl = globalThis.fetch.bind(globalThis),
  timeoutMs = 10_000,
} = {}) {
  async function call(pat, path, body) {
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), timeoutMs);
    try {
      return await fetchImpl(`${API}${path}`, {
        method: body === undefined ? 'GET' : 'POST',
        headers: {
          Authorization: `Bearer ${pat}`,
          Accept: 'application/vnd.github+json',
          'X-GitHub-Api-Version': '2022-11-28',
          'User-Agent': 'gitana-rorg-gateway/1.0',
        },
        body: body === undefined ? undefined : JSON.stringify(body),
        signal: controller.signal,
        redirect: 'manual',
      });
    } finally {
      clearTimeout(timer);
    }
  }

  return async function verifyPat({ patValue, repo }) {
    if (!patValue?.startsWith('github_pat_') || !repo) {
      return refused('A fine-grained token and a valid repository are required.');
    }
    const slug = repo.slug;
    const isTarget = (name) => typeof name === 'string' && name.toLowerCase() === slug.toLowerCase();
    try {
      const repoResponse = await call(patValue, `/repos/${slug}`);
      if (repoResponse.status !== 200) return refused('The token cannot read the repository.');
      const info = await repoResponse.json();
      if (!isTarget(info.full_name)) return refused('GitHub returned a different repository.');
      if (info.private !== true) return refused('Tokens are accepted for private repositories only.');

      let listed = 0;
      for (let page = 1; ; page += 1) {
        if (page > MAX_LIST_PAGES) return refused('The repository list is too long to check.');
        const response = await call(patValue, `/user/repos?per_page=100&page=${page}`);
        if (response.status !== 200) return refused('The repository list could not be read.');
        for (const item of await response.json()) {
          if (item.private !== true) continue;
          if (!isTarget(item.full_name)) return refused('The token reaches other private repositories.');
          listed += 1;
        }
        if (!(response.headers.get('Link') ?? '').includes('rel="next"')) break;
      }
      if (listed === 0) return refused('The token does not list this repository.');

      for (const [capability, path, body] of PROBES) {
        const response = await call(patValue, `/repos/${slug}${path}`, body);
        const text = await response.text();
        if (
          response.status === 429 ||
          response.headers.get('Retry-After') !== null ||
          response.headers.get('X-RateLimit-Remaining') === '0'
        ) {
          return refused('GitHub rate limit reached. Try again later.');
        }
        if (response.status === 422 || (response.status >= 200 && response.status < 300)) {
          return writeCapable(`The token has ${capability}.`);
        }
        if (response.status !== 403 || !text.includes(REFUSAL)) {
          return refused(`Could not confirm that ${capability} is refused (HTTP ${response.status}).`);
        }
      }
      return { ok: true, probeStatus: 'PASSED_PROBES' };
    } catch {
      return refused('GitHub could not be checked. Try again.');
    }
  };
}
