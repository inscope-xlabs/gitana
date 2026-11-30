import { describe, expect, it } from 'vitest';

import { checkNavigationRequest, isCapabilityFormat } from '../src/form';
import { LIMITS } from '../src/limits';

/** A capability value in the production format. */
const CAPABILITY = 'cap_AAAAAAAAAAAAAAAAAAAAAA';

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
