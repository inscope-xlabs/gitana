/**
 * Form checks for the navigation route.
 *
 * The relay checks form only: route, method, parameter names and order,
 * sizes and rate. It never judges operations, paths or branches (E1).
 */

import { LIMITS } from './limits';
import type { NavParam } from './types';

/** A capability value: `cap_` plus 22 base64url characters. */
const CAPABILITY_PATTERN = /^cap_[A-Za-z0-9_-]{22}$/;

/** The parameter names of one command, in canonical order. */
interface CommandSpec {
  /** Every parameter name, in canonical order. */
  names: string[];
  /** Parameters that may be omitted. */
  optional: string[];
}

/**
 * The command catalogue.
 *
 * `batch` is deliberately absent: it is deferred (Phase E departures table).
 */
export const COMMAND_SPECS: Readonly<Record<string, CommandSpec>> = {
  new: { names: ['op'], optional: [] },
  set: { names: ['field', 'value'], optional: [] },
  append: { names: ['field', 'enc', 'data'], optional: ['enc'] },
  replace: { names: ['part', 'enc', 'data'], optional: ['enc'] },
  unset: { names: ['field'], optional: [] },
  show: { names: ['field', 'page'], optional: [] },
  commit: { names: ['hash'], optional: [] },
  preview: { names: [], optional: [] },
  cancel: { names: [], optional: [] },
  status: { names: [], optional: [] },
};

/** The accepted shape of a navigation request. */
export interface NavForm {
  /** The capability value. The relay routes by its hash and never stores it. */
  capability: string;
  /** The command name; absent means a read of the capability base. */
  command?: string;
  /** The command parameters, in URL order. */
  params: NavParam[];
  /** The command sequence number; present with a command, absent without it. */
  seq?: number;
}

/** The outcome of a form check. */
export type FormCheck =
  | { ok: true; value: NavForm }
  | { ok: false; code: 'VALIDATION_FAILED' | 'PAYLOAD_TOO_LARGE'; message: string };

function fail(code: 'VALIDATION_FAILED' | 'PAYLOAD_TOO_LARGE', message: string): FormCheck {
  return { ok: false, code, message };
}

/**
 * Checks the form of a navigation request.
 *
 * The checks are, in order: the URL length, the parameter names and their
 * order, the capability format, the command name, the command parameter
 * names and their order, the sequence number and the parameter value sizes.
 */
export function checkNavigationRequest(url: URL): FormCheck {
  if (url.href.length > LIMITS.MAX_URL_LENGTH) {
    return fail('PAYLOAD_TOO_LARGE', 'The request URL is longer than the relay allows');
  }

  const entries = [...url.searchParams.entries()];
  if (entries.length > LIMITS.MAX_COMMAND_PARAMS + 2) {
    return fail('VALIDATION_FAILED', 'The request carries too many parameters');
  }
  const names = entries.map(([name]) => name);

  if (names[0] !== 't') {
    return fail('VALIDATION_FAILED', 'The capability parameter must come first');
  }
  const capability = entries[0]?.[1] ?? '';
  if (!CAPABILITY_PATTERN.test(capability)) {
    return fail('VALIDATION_FAILED', 'The capability is not in the expected format');
  }

  const hasCommand = names.length > 1 && names[1] === 'cmd';
  const command = hasCommand ? (entries[1]?.[1] ?? '') : undefined;
  if (hasCommand && command !== undefined && !(command in COMMAND_SPECS)) {
    return fail('VALIDATION_FAILED', 'The command is not in the catalogue');
  }

  const spec = command !== undefined ? COMMAND_SPECS[command] : undefined;
  const tail = names.slice(hasCommand ? 2 : 1);

  let cursor = 0;
  for (const name of spec?.names ?? []) {
    if (tail[cursor] === name) {
      cursor += 1;
      continue;
    }
    if (spec?.optional.includes(name) === true) continue;
    return fail('VALIDATION_FAILED', 'The command parameters are missing or out of order');
  }
  const remaining = tail.slice(cursor);

  if (hasCommand) {
    // The sequence number is last and is required with a command, so a link
    // that was cut short is detectable.
    if (remaining.length !== 1 || remaining[0] !== 'seq') {
      return fail('VALIDATION_FAILED', 'The command sequence number is missing or out of order');
    }
  } else if (remaining.length !== 0) {
    return fail('VALIDATION_FAILED', 'The request carries parameters a capability base read cannot have');
  }

  let seq: number | undefined;
  if (hasCommand) {
    const seqText = entries[entries.length - 1]?.[1] ?? '';
    if (!/^\d+$/.test(seqText)) {
      return fail('VALIDATION_FAILED', 'The command sequence number is not an integer');
    }
    const parsed = Number(seqText);
    if (!Number.isSafeInteger(parsed)) {
      return fail('VALIDATION_FAILED', 'The command sequence number is out of range');
    }
    seq = parsed;
  }

  const params: NavParam[] = [];
  for (const [name, value] of entries) {
    if (name === 't' || name === 'cmd' || name === 'seq') continue;
    if (new TextEncoder().encode(value).byteLength > LIMITS.MAX_PARAM_VALUE_BYTES) {
      return fail('PAYLOAD_TOO_LARGE', 'A command parameter is larger than the relay allows');
    }
    params.push({ name, value });
  }

  const value: NavForm = { capability, params };
  if (command !== undefined) value.command = command;
  if (seq !== undefined) value.seq = seq;
  return { ok: true, value };
}

/** True when [value] has the shape of a capability value. */
export function isCapabilityFormat(value: string): boolean {
  return CAPABILITY_PATTERN.test(value);
}
