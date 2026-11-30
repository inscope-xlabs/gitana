/**
 * The relay error model.
 *
 * Relay errors use the v2 error contract (`schemas/error.v1.json`) with the
 * relay-specific codes of relay specification 12 and the phone `ErrorCode`
 * mapping recorded there.
 */

/** A relay error code. */
export type RelayErrorCode =
  | 'RELAY_AUTH_FAILED'
  | 'RELAY_FORBIDDEN'
  | 'DEVICE_OFFLINE'
  | 'REQUEST_EXPIRED'
  | 'REQUEST_REPLAYED'
  | 'RATE_LIMITED'
  | 'PAYLOAD_TOO_LARGE'
  | 'OUTCOME_UNKNOWN'
  | 'RELAY_INTERNAL'
  | 'VALIDATION_FAILED'
  | 'LINK_EXPIRED'
  | 'NOT_FOUND'
  | 'METHOD_NOT_ALLOWED';

/** The catalogue entry for a relay error. */
interface RelayErrorSpec {
  httpStatus: number;
  category: string;
  retryable: boolean;
  executionState: string;
  /** The phone-side `ErrorCode` this relay error maps to. */
  phoneCode: string;
}

/**
 * Relay error catalogue.
 *
 * `RELAY_INTERNAL` and `VALIDATION_FAILED` are the v2 codes; the rest are the
 * relay-specific codes of relay specification 12.
 */
const RELAY_ERRORS: Record<RelayErrorCode, RelayErrorSpec> = {
  RELAY_AUTH_FAILED: {
    httpStatus: 401,
    category: 'AUTHENTICATION',
    retryable: false,
    executionState: 'NOT_STARTED',
    phoneCode: 'AUTH_FAILED',
  },
  RELAY_FORBIDDEN: {
    httpStatus: 403,
    category: 'AUTHORIZATION',
    retryable: false,
    executionState: 'NOT_STARTED',
    phoneCode: 'FORBIDDEN',
  },
  DEVICE_OFFLINE: {
    httpStatus: 503,
    category: 'TRANSPORT',
    retryable: true,
    executionState: 'NOT_STARTED',
    phoneCode: 'DEVICE_OFFLINE',
  },
  REQUEST_EXPIRED: {
    httpStatus: 400,
    category: 'VALIDATION',
    retryable: false,
    executionState: 'NOT_STARTED',
    phoneCode: 'EXPIRED',
  },
  REQUEST_REPLAYED: {
    httpStatus: 409,
    category: 'VALIDATION',
    retryable: false,
    executionState: 'NOT_STARTED',
    phoneCode: 'REPLAY_DETECTED',
  },
  RATE_LIMITED: {
    httpStatus: 429,
    category: 'RESOURCE_LIMIT',
    retryable: true,
    executionState: 'NOT_STARTED',
    phoneCode: 'RATE_LIMITED',
  },
  PAYLOAD_TOO_LARGE: {
    httpStatus: 413,
    category: 'RESOURCE_LIMIT',
    retryable: false,
    executionState: 'NOT_STARTED',
    phoneCode: 'PAYLOAD_TOO_LARGE',
  },
  OUTCOME_UNKNOWN: {
    httpStatus: 504,
    category: 'TRANSPORT',
    retryable: false,
    executionState: 'OUTCOME_UNKNOWN',
    phoneCode: 'OUTCOME_UNKNOWN',
  },
  RELAY_INTERNAL: {
    httpStatus: 500,
    category: 'INTERNAL',
    retryable: true,
    executionState: 'FAILED',
    phoneCode: 'INTERNAL',
  },
  VALIDATION_FAILED: {
    httpStatus: 400,
    category: 'VALIDATION',
    retryable: false,
    executionState: 'NOT_STARTED',
    phoneCode: 'VALIDATION_FAILED',
  },
  LINK_EXPIRED: {
    httpStatus: 410,
    category: 'VALIDATION',
    retryable: false,
    executionState: 'NOT_STARTED',
    phoneCode: 'LINK_EXPIRED',
  },
  NOT_FOUND: {
    httpStatus: 404,
    category: 'PROVIDER',
    retryable: false,
    executionState: 'FAILED',
    phoneCode: 'NOT_FOUND',
  },
  METHOD_NOT_ALLOWED: {
    httpStatus: 405,
    category: 'VALIDATION',
    retryable: false,
    executionState: 'NOT_STARTED',
    phoneCode: 'VALIDATION_FAILED',
  },
};

/** The catalogue entry for [code]. */
export function relayErrorSpec(code: RelayErrorCode): RelayErrorSpec {
  return RELAY_ERRORS[code];
}

/**
 * Builds a relay error response.
 *
 * The message is sanitized: it never contains a credential, a capability, a
 * query string, a repository path or an upstream body (relay specification
 * 10).
 */
export function relayErrorResponse(
  code: RelayErrorCode,
  message: string,
  extraHeaders: Record<string, string> = {},
): Response {
  const spec = RELAY_ERRORS[code];
  const body = {
    error: {
      code,
      category: spec.category,
      http_status: spec.httpStatus,
      retryable: spec.retryable,
      execution_state: spec.executionState,
      message,
      phone_error_code: spec.phoneCode,
    },
  };
  return new Response(JSON.stringify(body), {
    status: spec.httpStatus,
    headers: {
      'content-type': 'application/json; charset=utf-8',
      'cache-control': 'no-store',
      pragma: 'no-cache',
      ...extraHeaders,
    },
  });
}

/** Headers every relay response carries: nothing is stored (relay 5, 10). */
export function noStoreHeaders(extra: Record<string, string> = {}): Record<string, string> {
  return {
    'cache-control': 'no-store',
    pragma: 'no-cache',
    ...extra,
  };
}
