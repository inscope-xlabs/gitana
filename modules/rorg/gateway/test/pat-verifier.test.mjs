import assert from 'node:assert/strict';
import test from 'node:test';
import { createGitHubPatVerifier } from '../src/pat-verifier.mjs';

const patValue = `github_pat_${'A'.repeat(40)}`;
const repo = { slug: 'acme/repo' };
const refusal = () =>
  Response.json({ message: 'Resource not accessible by personal access token' }, { status: 403 });

function harness({ isPrivate = true, listed = ['acme/repo'], probe = refusal } = {}) {
  const posts = [];
  const verify = createGitHubPatVerifier({
    fetchImpl: async (url, init) => {
      if (init.method === 'POST') {
        posts.push(url);
        return probe();
      }
      if (url.includes('/user/repos')) {
        return Response.json(listed.map((full_name) => ({ full_name, private: true })));
      }
      return Response.json({ full_name: 'acme/repo', private: isPrivate });
    },
  });
  return { posts, run: () => verify({ patValue, repo }) };
}

test('accepts a single-repository token refused on all six probes', async () => {
  const h = harness();
  assert.deepEqual(await h.run(), { ok: true, probeStatus: 'PASSED_PROBES' });
  assert.equal(h.posts.length, 6);
});

test('refuses extra private repositories and public targets without probing', async () => {
  for (const options of [{ listed: ['acme/repo', 'acme/other'] }, { isPrivate: false }, { listed: [] }]) {
    const h = harness(options);
    assert.equal((await h.run()).ok, false);
    assert.equal(h.posts.length, 0);
  }
});

test('stops at the first probe that is not an explicit refusal', async () => {
  const capable = harness({ probe: () => Response.json({}, { status: 422 }) });
  assert.equal((await capable.run()).probeStatus, 'FAILED_WRITE_CAPABLE');
  assert.equal(capable.posts.length, 1);

  const unclear = harness({ probe: () => Response.json({}, { status: 404 }) });
  assert.equal((await unclear.run()).probeStatus, 'AMBIGUOUS_REFUSED');
});
