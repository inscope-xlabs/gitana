// Resolves the KV namespace placeholders of wrangler.toml to the namespace IDs of the account.
//
// wrangler.toml names each namespace by its title (for example `gitana-device-registry`) and the
// deploy workflow replaces the title with the real ID, in its own checkout only. Nothing here is
// committed back. A namespace that already carries a 32 character hex ID is left alone.
//
// Only `gitana-grant-registry` is created when it is missing. Any other missing namespace stops the
// run, so a typo can never leave an empty duplicate behind a binding that was meant to be existing.
//
// Usage (from relay/worker):  node scripts/resolve-kv.mjs [wrangler.toml]
// Environment:                CLOUDFLARE_API_TOKEN, CLOUDFLARE_ACCOUNT_ID
// Neither value is ever printed.

import { readFileSync, writeFileSync } from 'node:fs';
import { pathToFileURL } from 'node:url';

const API = 'https://api.cloudflare.com/client/v4';
const ID_PATTERN = /^[0-9a-f]{32}$/;

/** Namespaces the script may create when they are missing. */
export const CREATABLE_TITLES = new Set(['gitana-grant-registry']);

/**
 * Finds every `[[kv_namespaces]]` entry of a wrangler.toml text.
 *
 * @param {string} toml The file text.
 * @returns {{lines: string[], namespaces: Array<{binding: string|null, id: string|null, idLine: number, prefix: string, suffix: string}>}}
 */
export function parseKvNamespaces(toml) {
  const lines = toml.split('\n');
  const namespaces = [];
  let current = null;
  lines.forEach((line, index) => {
    if (/^\s*\[\[kv_namespaces\]\]\s*(#.*)?$/.test(line)) {
      current = { binding: null, id: null, idLine: -1, prefix: '', suffix: '' };
      namespaces.push(current);
      return;
    }
    if (/^\s*\[/.test(line)) {
      current = null;
      return;
    }
    if (current === null) return;
    const binding = line.match(/^\s*binding\s*=\s*"([^"]+)"/);
    if (binding) current.binding = binding[1] ?? null;
    const id = line.match(/^(\s*id\s*=\s*)"([^"]+)"(.*)$/);
    if (id) {
      current.id = id[2] ?? null;
      current.idLine = index;
      current.prefix = id[1] ?? '';
      current.suffix = id[3] ?? '';
    }
  });
  return { lines, namespaces };
}

/**
 * Replaces each title with the ID of the namespace of that title.
 *
 * @param {string} toml The wrangler.toml text.
 * @param {{list: () => Promise<Array<{id: string, title: string}>>, create: (title: string) => Promise<string>}} account
 * @returns {Promise<{toml: string, mapping: Array<{binding: string, title: string|null, id: string, created: boolean}>}>}
 */
export async function resolveKvIds(toml, account) {
  const { lines, namespaces } = parseKvNamespaces(toml);
  if (namespaces.length === 0) throw new Error('wrangler.toml has no kv_namespaces entry');

  const existing = await account.list();
  const idsByTitle = new Map();
  for (const item of existing) {
    idsByTitle.set(item.title, [...(idsByTitle.get(item.title) ?? []), item.id]);
  }

  const mapping = [];
  for (const ns of namespaces) {
    if (ns.binding === null || ns.id === null || ns.idLine < 0) {
      throw new Error('A kv_namespaces entry has no binding or no id');
    }
    if (ID_PATTERN.test(ns.id)) {
      mapping.push({ binding: ns.binding, title: null, id: ns.id, created: false });
      continue;
    }

    const matches = idsByTitle.get(ns.id) ?? [];
    if (matches.length > 1) {
      throw new Error(
        `Binding ${ns.binding}: ${matches.length} namespaces are titled "${ns.id}". Rename or delete the extras so one remains.`,
      );
    }

    let id = matches[0];
    let created = false;
    if (id === undefined) {
      if (!CREATABLE_TITLES.has(ns.id)) {
        const found = [...idsByTitle.keys()].sort().join(', ') || 'none';
        throw new Error(
          `Binding ${ns.binding}: no namespace titled "${ns.id}" exists in the account. Titles found: ${found}.`,
        );
      }
      id = await account.create(ns.id);
      created = true;
    }

    lines[ns.idLine] = `${ns.prefix}"${id}"${ns.suffix}`;
    mapping.push({ binding: ns.binding, title: ns.id, id, created });
  }

  return { toml: lines.join('\n'), mapping };
}

/** Reads a Cloudflare API response and throws a message without the token. */
async function cloudflare(path, token, init = {}) {
  const response = await fetch(`${API}${path}`, {
    ...init,
    headers: {
      authorization: `Bearer ${token}`,
      'content-type': 'application/json',
    },
  });
  let body = null;
  try {
    body = await response.json();
  } catch {
    body = null;
  }
  if (!response.ok || body === null || body.success !== true) {
    const detail = Array.isArray(body?.errors)
      ? body.errors.map((e) => `${e.code ?? ''} ${e.message ?? ''}`.trim()).join('; ')
      : '';
    throw new Error(`Cloudflare API ${init.method ?? 'GET'} ${path} failed with HTTP ${response.status}${detail ? `: ${detail}` : ''}`);
  }
  return body;
}

async function main() {
  const token = process.env.CLOUDFLARE_API_TOKEN;
  const accountId = process.env.CLOUDFLARE_ACCOUNT_ID;
  if (!token || !accountId) {
    throw new Error('CLOUDFLARE_API_TOKEN and CLOUDFLARE_ACCOUNT_ID must both be set');
  }
  if (!/^[0-9a-f]{32}$/.test(accountId)) {
    throw new Error('CLOUDFLARE_ACCOUNT_ID is not a 32 character hex account ID');
  }
  const configPath = process.argv[2] ?? 'wrangler.toml';
  const base = `/accounts/${accountId}/storage/kv/namespaces`;

  const account = {
    async list() {
      const all = [];
      for (let page = 1; page <= 50; page += 1) {
        const body = await cloudflare(`${base}?per_page=100&page=${page}`, token);
        all.push(...body.result.map((n) => ({ id: n.id, title: n.title })));
        const totalPages = body.result_info?.total_pages ?? 1;
        if (page >= totalPages) break;
      }
      return all;
    },
    async create(title) {
      const body = await cloudflare(base, token, { method: 'POST', body: JSON.stringify({ title }) });
      return body.result.id;
    },
  };

  const { toml, mapping } = await resolveKvIds(readFileSync(configPath, 'utf8'), account);
  writeFileSync(configPath, toml);
  for (const m of mapping) {
    const how = m.title === null ? 'id already set' : m.created ? `created "${m.title}"` : `found "${m.title}"`;
    console.log(`${m.binding}: ${m.id} (${how})`);
  }
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  main().catch((error) => {
    console.error(`resolve-kv: ${error.message}`);
    process.exit(1);
  });
}
