import { SELF } from 'cloudflare:test';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { checkNavigationRequest, isCapabilityFormat } from '../src/form';
import { LIMITS } from '../src/limits';
import { checkEdgeRateLimit, resetEdgeRateLimit } from '../src/rate-limit';

/** A capability value in the production format. */
const CAPABILITY = 'cap_AAAAAAAAAAAAAAAAAAAAAA';
const TEXT_ENCODER = new TextEncoder();

function url(query: string): URL {
  return new URL(`https://relay.example/gitana/nav/v1/s${query}`);
}

describe('the capability format', () => {
  it('accepts cap_ plus 22 base64url characters', () => {
    expect(isCapabilityFormat(CAPABILITY)).toBe(true);
    expect(isCapabilityFormat('cap_AAAAAAAAAAAAAAAAAAAAA')).toBe(false);
    expect(isCapabilityFormat('cap_AAAAAAAAAAAAAAAAAAAAA$')).toBe(false);
    expect(isCapabilityFormat('tok_AAAAAAAAAAAAAAAAAAAAAA')).toBe(false);
  });
});

describe('the navigation form check', () => {
  it('accepts a capability base read', () => {
    const result = checkNavigationRequest(url(`?t=${CAPABILITY}`));
    expect(result.ok).toBe(true);
    if (!result.ok) return;
    expect(result.value.capability).toBe(CAPABILITY);
    expect(result.value.command).toBeUndefined();
    expect(result.value.seq).toBeUndefined();
    expect(result.value.params).toEqual([]);
  });

  it('accepts a command with its parameters and sequence number', () => {
    const result = checkNavigationRequest(
      url(`?t=${CAPABILITY}&cmd=new&op=read_file&seq=7`),
    );
    expect(result.ok).toBe(true);
    if (!result.ok) return;
    expect(result.value.command).toBe('new');
    expect(result.value.seq).toBe(7);
    expect(result.value.params).toEqual([{ name: 'op', value: 'read_file' }]);
  });

  it('accepts an optional parameter in its canonical order', () => {
    const withEnc = checkNavigationRequest(
      url(`?t=${CAPABILITY}&cmd=append&field=content&enc=text&data=abc&seq=1`),
    );
    expect(withEnc.ok).toBe(true);
    const withoutEnc = checkNavigationRequest(
      url(`?t=${CAPABILITY}&cmd=append&field=content&data=abc&seq=1`),
    );
    expect(withoutEnc.ok).toBe(true);
  });

  it('refuses parameters that are out of order', () => {
    const result = checkNavigationRequest(
      url(`?t=${CAPABILITY}&cmd=append&field=content&data=abc&enc=text&seq=1`),
    );
    expect(result.ok).toBe(false);
  });

  it('refuses required parameters in reverse order (contract requires canonical order)', () => {
    const result = checkNavigationRequest(
      url(`?t=${CAPABILITY}&cmd=set&value=abc&field=content&seq=1`),
    );
    expect(result.ok).toBe(false);
    if (result.ok) return;
    expect(result.code).toBe('VALIDATION_FAILED');
  });

  it('refuses a command that is not in the catalogue', () => {
    const result = checkNavigationRequest(url(`?t=${CAPABILITY}&cmd=batch&ops=x&seq=1`));
    expect(result.ok).toBe(false);
    if (result.ok) return;
    expect(result.code).toBe('VALIDATION_FAILED');
  });

  it('refuses a command without a sequence number', () => {
    const result = checkNavigationRequest(url(`?t=${CAPABILITY}&cmd=status`));
    expect(result.ok).toBe(false);
  });

  it('refuses a sequence number that is not an integer', () => {
    const result = checkNavigationRequest(url(`?t=${CAPABILITY}&cmd=status&seq=abc`));
    expect(result.ok).toBe(false);
  });

  it('refuses a capability that is not first', () => {
    const result = checkNavigationRequest(url(`?cmd=status&t=${CAPABILITY}&seq=1`));
    expect(result.ok).toBe(false);
  });

  it('refuses a capability that is not in the expected format', () => {
    const result = checkNavigationRequest(url('?t=not-a-capability'));
    expect(result.ok).toBe(false);
    if (result.ok) return;
    expect(result.code).toBe('VALIDATION_FAILED');
  });

  it('refuses a URL that is longer than the relay allows', () => {
    const long = 'x'.repeat(LIMITS.MAX_URL_LENGTH);
    const result = checkNavigationRequest(url(`?t=${CAPABILITY}&cmd=set&field=a&value=${long}`));
    expect(result.ok).toBe(false);
    if (result.ok) return;
    expect(result.code).toBe('PAYLOAD_TOO_LARGE');
  });

  it('refuses a parameter that is larger than the relay allows', () => {
    const long = 'x'.repeat(LIMITS.MAX_PARAM_VALUE_BYTES + 1);
    const result = checkNavigationRequest(url(`?t=${CAPABILITY}&cmd=set&field=a&value=${long}`));
    expect(result.ok).toBe(false);
    if (result.ok) return;
    expect(result.code).toBe('PAYLOAD_TOO_LARGE');
  });

  it('refuses extra parameters on a capability base read', () => {
    const result = checkNavigationRequest(url(`?t=${CAPABILITY}&seq=1`));
    expect(result.ok).toBe(false);
  });
});

describe('E1 — form validation edge-case matrix', () => {
  describe('duplicate parameters', () => {
    it('form: duplicate key with same value refused', () => {
      const res = checkNavigationRequest(
        url(`?t=${CAPABILITY}&t=${CAPABILITY}`),
      );
      expect(res.ok).toBe(false);
      if (!res.ok) expect(res.code).toBe('VALIDATION_FAILED');
    });

    it('form: duplicate key with different value refused', () => {
      const res = checkNavigationRequest(
        url(`?t=${CAPABILITY}&cmd=set&field=a&field=b&value=x&seq=1`),
      );
      expect(res.ok).toBe(false);
      if (!res.ok) expect(res.code).toBe('VALIDATION_FAILED');
    });

    it('form: duplicate key appearing in different parameter order refused', () => {
      const res = checkNavigationRequest(
        url(`?t=${CAPABILITY}&cmd=set&field=a&value=x&field=b&seq=1`),
      );
      expect(res.ok).toBe(false);
      if (!res.ok) expect(res.code).toBe('VALIDATION_FAILED');
    });
  });

  describe('unknown and missing parameters', () => {
    it('form: unknown parameter refused', () => {
      const res = checkNavigationRequest(
        url(`?t=${CAPABILITY}&cmd=status&extra=1&seq=1`),
      );
      expect(res.ok).toBe(false);
      if (!res.ok) expect(res.code).toBe('VALIDATION_FAILED');
    });

    it('form: unknown parameter with empty value refused', () => {
      const res = checkNavigationRequest(url(`?t=${CAPABILITY}&extra=`));
      expect(res.ok).toBe(false);
      if (!res.ok) expect(res.code).toBe('VALIDATION_FAILED');
    });

    it('form: multiple unknown parameters refused', () => {
      const res = checkNavigationRequest(
        url(`?t=${CAPABILITY}&foo=1&bar=2`),
      );
      expect(res.ok).toBe(false);
      if (!res.ok) expect(res.code).toBe('VALIDATION_FAILED');
    });

    it('form: missing required field refused', () => {
      const noCap = checkNavigationRequest(url(''));
      expect(noCap.ok).toBe(false);
      const noFieldVal = checkNavigationRequest(
        url(`?t=${CAPABILITY}&cmd=set&field=content&seq=1`),
      );
      expect(noFieldVal.ok).toBe(false);
    });
  });

  describe('length limits (measured in UTF-8 bytes)', () => {
    it('form: URL length == limit accepted', () => {
      const prefix = `https://relay.example/gitana/nav/v1/s?t=${CAPABILITY}&cmd=set&field=a&value=`;
      const suffix = '&seq=1';
      const fillLen = LIMITS.MAX_URL_LENGTH - prefix.length - suffix.length;
      const target = new URL(`${prefix}${'v'.repeat(fillLen)}${suffix}`);
      expect(TEXT_ENCODER.encode(target.href).length).toBe(LIMITS.MAX_URL_LENGTH);
      const res = checkNavigationRequest(target);
      expect(res.ok).toBe(true);
    });

    it('form: URL length == limit+1 refused', () => {
      const prefix = `https://relay.example/gitana/nav/v1/s?t=${CAPABILITY}&cmd=set&field=a&value=`;
      const suffix = '&seq=1';
      const fillLen = LIMITS.MAX_URL_LENGTH - prefix.length - suffix.length + 1;
      const target = new URL(`${prefix}${'v'.repeat(fillLen)}${suffix}`);
      expect(TEXT_ENCODER.encode(target.href).length).toBe(LIMITS.MAX_URL_LENGTH + 1);
      const res = checkNavigationRequest(target);
      expect(res.ok).toBe(false);
      if (!res.ok) expect(res.code).toBe('PAYLOAD_TOO_LARGE');
    });

    it('form: command bytes == limit accepted', () => {
      const prefix = `https://relay.example/gitana/nav/v1/s?t=${CAPABILITY}&cmd=set&field=a&value=`;
      const suffix = '&seq=1';
      const maxValBytes = Math.min(
        LIMITS.MAX_PARAM_VALUE_BYTES,
        LIMITS.MAX_URL_LENGTH - prefix.length - suffix.length,
      );
      const value = 'a'.repeat(maxValBytes);
      expect(TEXT_ENCODER.encode(value).length).toBe(maxValBytes);
      const res = checkNavigationRequest(new URL(`${prefix}${value}${suffix}`));
      expect(res.ok).toBe(true);
    });

    it('form: command bytes == limit+1 refused', () => {
      const overValue = 'a'.repeat(LIMITS.MAX_PARAM_VALUE_BYTES + 1);
      expect(TEXT_ENCODER.encode(overValue).length).toBe(LIMITS.MAX_PARAM_VALUE_BYTES + 1);
      const res = checkNavigationRequest(
        url(`?t=${CAPABILITY}&cmd=set&field=a&value=${overValue}&seq=1`),
      );
      expect(res.ok).toBe(false);
      if (!res.ok) expect(res.code).toBe('PAYLOAD_TOO_LARGE');
    });

    it('form: multi-byte UTF-8 command respects byte limit', () => {
      // '€' is 1 UTF-16 code unit but 3 UTF-8 bytes (and 9 URL-encoded bytes: %E2%82%AC).
      // Verify UTF-8 byte count is strictly greater than JS .length and bounded properly.
      const euroRepeat = '€'.repeat(50);
      expect(euroRepeat.length).toBe(50);
      expect(TEXT_ENCODER.encode(euroRepeat).length).toBe(150);
      const okUrl = url(`?t=${CAPABILITY}&cmd=set&field=a&value=${encodeURIComponent(euroRepeat)}&seq=1`);
      expect(okUrl.href.length).toBeLessThanOrEqual(LIMITS.MAX_URL_LENGTH);
      expect(checkNavigationRequest(okUrl).ok).toBe(true);

      // Exceeding MAX_PARAM_VALUE_BYTES via multi-byte characters (700 chars * 3 bytes = 2100 > 2048)
      const overMultiByte = '€'.repeat(700);
      expect(overMultiByte.length).toBeLessThan(LIMITS.MAX_PARAM_VALUE_BYTES);
      expect(TEXT_ENCODER.encode(overMultiByte).length).toBeGreaterThan(LIMITS.MAX_PARAM_VALUE_BYTES);
      const overRes = checkNavigationRequest(
        url(`?t=${CAPABILITY}&cmd=set&field=a&value=${overMultiByte}&seq=1`),
      );
      expect(overRes.ok).toBe(false);
      if (!overRes.ok) expect(overRes.code).toBe('PAYLOAD_TOO_LARGE');
    });
  });

  describe('encoding', () => {
    it('form: valid percent-encoding round-trip', () => {
      const res = checkNavigationRequest(
        url(`?t=${CAPABILITY}&cmd=set&field=a&value=hello%20world%2Fpath&seq=1`),
      );
      expect(res.ok).toBe(true);
      if (!res.ok) return;
      // Relay preserves percent-encoding as received so the phone decodes once.
      expect(res.value.params).toEqual([
        { name: 'field', value: 'a' },
        { name: 'value', value: 'hello%20world%2Fpath' },
      ]);
    });

    it('form: malformed percent-encoding refused (%, %Z, %1, %FF)', () => {
      for (const bad of ['%', '%Z', '%1', 'abc%2Gdef', '%FF']) {
        const res = checkNavigationRequest(
          url(`?t=${CAPABILITY}&cmd=set&field=a&value=${bad}&seq=1`),
        );
        expect(res.ok).toBe(false);
        if (!res.ok) expect(res.code).toBe('VALIDATION_FAILED');
      }
    });

    it('form: + vs %20 handling matches contract', () => {
      const res = checkNavigationRequest(
        url(`?t=${CAPABILITY}&cmd=set&field=a&value=a+b%20c&seq=1`),
      );
      expect(res.ok).toBe(true);
      if (!res.ok) return;
      // '+' is NOT converted to space; both '+' and '%20' stay distinct as received.
      expect(res.value.params[1]?.value).toBe('a+b%20c');
    });

    it('form: non-ASCII UTF-8 percent-encoded accepted', () => {
      const encoded = encodeURIComponent('café 日本語');
      const res = checkNavigationRequest(
        url(`?t=${CAPABILITY}&cmd=set&field=a&value=${encoded}&seq=1`),
      );
      expect(res.ok).toBe(true);
      if (!res.ok) return;
      expect(decodeURIComponent(res.value.params[1]!.value)).toBe('café 日本語');
    });

    it('form: empty or malformed query segments refused', () => {
      expect(checkNavigationRequest(url(`?t=${CAPABILITY}&&cmd=status&seq=1`)).ok).toBe(false);
      expect(checkNavigationRequest(url(`?t=${CAPABILITY}&cmd`)).ok).toBe(false);
    });
  });

  describe('invalid sequence', () => {
    it('form: sequence non-integer refused', () => {
      for (const badSeq of ['abc', '1.5', '1e2', '+1', '01', '']) {
        const res = checkNavigationRequest(
          url(`?t=${CAPABILITY}&cmd=status&seq=${badSeq}`),
        );
        expect(res.ok).toBe(false);
        if (!res.ok) expect(res.code).toBe('VALIDATION_FAILED');
      }
    });

    it('form: sequence negative refused', () => {
      const res = checkNavigationRequest(url(`?t=${CAPABILITY}&cmd=status&seq=-1`));
      expect(res.ok).toBe(false);
      if (!res.ok) expect(res.code).toBe('VALIDATION_FAILED');
    });

    it('form: sequence overflow refused', () => {
      for (const big of ['9007199254740992', '99999999999999999999']) {
        const res = checkNavigationRequest(url(`?t=${CAPABILITY}&cmd=status&seq=${big}`));
        expect(res.ok).toBe(false);
        if (!res.ok) expect(res.code).toBe('VALIDATION_FAILED');
      }
    });
  });

  describe('rate limits', () => {
    beforeEach(() => {
      vi.useFakeTimers();
      vi.setSystemTime(new Date('2026-12-04T12:00:00.000Z'));
      resetEdgeRateLimit();
    });

    afterEach(() => {
      resetEdgeRateLimit();
      vi.useRealTimers();
    });

    it('form: rate-limit N under threshold pass', () => {
      for (let i = 0; i < LIMITS.EDGE_RATE_LIMIT_PER_MINUTE; i += 1) {
        const decision = checkEdgeRateLimit('198.51.100.1');
        expect(decision.allowed).toBe(true);
      }
    });

    it('form: rate-limit N+1 -> 429', async () => {
      const ip = '198.51.100.2';
      for (let i = 0; i < LIMITS.EDGE_RATE_LIMIT_PER_MINUTE; i += 1) {
        const res = await SELF.fetch(`https://relay.example/gitana/nav/v1/s?t=${CAPABILITY}`, {
          headers: { 'cf-connecting-ip': ip },
        });
        expect(res.status).not.toBe(429);
      }
      const over = await SELF.fetch(`https://relay.example/gitana/nav/v1/s?t=${CAPABILITY}`, {
        headers: { 'cf-connecting-ip': ip },
      });
      expect(over.status).toBe(429);
      expect(over.headers.get('retry-after')).not.toBeNull();
      const body = (await over.json()) as { error: { code: string } };
      expect(body.error.code).toBe('RATE_LIMITED');
    });

    it('form: rate-limit recovers after cooldown (fake clock)', async () => {
      const ip = '198.51.100.3';
      for (let i = 0; i < LIMITS.EDGE_RATE_LIMIT_PER_MINUTE; i += 1) {
        expect(checkEdgeRateLimit(ip).allowed).toBe(true);
      }
      const blocked = checkEdgeRateLimit(ip);
      expect(blocked.allowed).toBe(false);

      vi.advanceTimersByTime(LIMITS.RATE_LIMIT_WINDOW_MS + 1);
      const recovered = checkEdgeRateLimit(ip);
      expect(recovered.allowed).toBe(true);
    });
  });

  describe('forbidden methods at route layer', () => {
    it('form: forbidden method refused at form/route layer', async () => {
      const res = await SELF.fetch(`https://relay.example/gitana/nav/v1/s?t=${CAPABILITY}`, {
        method: 'POST',
        body: 'ignored',
      });
      expect(res.status).toBe(405);
      expect(res.headers.get('allow')).toBe('GET');
    });
  });
});
