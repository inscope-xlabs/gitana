/**
 * Relay limits and bounds.
 *
 * Every value names the decision or the `DV-RTB-...` id it comes from, so a
 * reviewer can check it against the specifications.
 */

/** Relay limits, from the relay specification and the owner decisions. */
export const LIMITS = {
  /** Maximum URL length of the navigation route (XGN-28, 900 characters). */
  MAX_URL_LENGTH: 900,

  /** Maximum number of command parameters in one navigation request. */
  MAX_COMMAND_PARAMS: 8,

  /** Maximum size of a single command parameter value (2 KB per command). */
  MAX_PARAM_VALUE_BYTES: 2048,

  /** Maximum relayed reply size (O5 draft, 8192 bytes). */
  MAX_NAV_REPLY_BYTES: 8192,

  /** Maximum frame size (`DV-RTB-WS-FRAME-MAX-BYTES`, 1 MiB). */
  MAX_FRAME_BYTES: 1_048_576,

  /** Heartbeat interval in seconds (owner decision Q23). */
  PING_INTERVAL_SECONDS: 30,

  /** Dead-peer timeout in seconds (owner decision Q23). */
  DEAD_PEER_TIMEOUT_SECONDS: 90,

  /** How long the relay waits for a `nav_reply` before giving up. */
  NAV_REPLY_TIMEOUT_SECONDS: 30,

  /** Maximum allowed future clock skew on frame `issued_at` in seconds. */
  CLOCK_SKEW_TOLERANCE_SECONDS: 60,

  /** Relay request expiry in seconds (`DV-RTB-RELAY-EXPIRY-S`). */
  RELAY_EXPIRY_SECONDS: 300,

  /** Relay sequence window (`DV-RTB-RELAY-SEQ-WINDOW`). */
  RELAY_SEQ_WINDOW: 64,

  /** Capability lifetime in seconds (XGN-29, 10 minutes). */
  CAPABILITY_LIFETIME_SECONDS: 600,

  /** Navigation deliveries in flight per session (E1, one at a time). */
  MAX_INFLIGHT_NAV_DELIVERIES: 1,

  /** Coarse edge rate limit: requests per minute per client address. */
  EDGE_RATE_LIMIT_PER_MINUTE: 60,

  /** Coarse edge rate-limit window duration in milliseconds. */
  RATE_LIMIT_WINDOW_MS: 60_000,

  /** Minimum capability TTL accepted by the KV namespace. */
  MIN_KV_TTL_SECONDS: 60,

  /**
   * How long a replaced capability stays routable (E8, IR-008): the 90 second window in which
   * the phone answers a byte-identical retry from its cache. The relay only forwards; the phone
   * decides between a retry and reuse.
   */
  RETRY_GRACE_SECONDS: 90,
} as const;

/** Delivery timeout in milliseconds, sourced from `LIMITS.NAV_REPLY_TIMEOUT_SECONDS`. */
export const NAV_REPLY_TIMEOUT_MS = LIMITS.NAV_REPLY_TIMEOUT_SECONDS * 1000;

/** Routes served by the relay. The current scope is exactly these three. */
export const ROUTES = {
  HEALTH: '/gitana/health',
  DEVICE_CONNECT: '/gitana/device/v1/connect',
  NAVIGATION: '/gitana/nav/v1/s',
  BROKER_GRANT: '/gitana/broker/v1/grant',
  BROKER_WRITE: '/gitana/broker/v1/write',
} as const;

/** Header names used by the relay. */
export const HEADERS = {
  /** The device credential, on the WebSocket upgrade. */
  AUTHORIZATION: 'Authorization',
  /** The device nonce, on the WebSocket upgrade (O6 draft). */
  DEVICE_NONCE: 'Gitana-Device-Nonce',
  /** The relay nonce, returned in `session_hello` (O6 draft). */
  RELAY_NONCE: 'relay_nonce',
} as const;

/**
 * Internal headers used by the Worker to hand the device credential to the
 * device's Durable Object. They are never accepted from the public internet:
 * the Durable Object namespace is reachable only through the Worker.
 */
export const INTERNAL_HEADERS = {
  DEVICE_ID: 'X-Gitana-Internal-Device-Id',
  CREDENTIAL: 'X-Gitana-Internal-Credential',
  SESSION_ID: 'X-Gitana-Internal-Session-Id',
} as const;
