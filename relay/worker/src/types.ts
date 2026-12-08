/**
 * Shared types for the Gitana trusted relay.
 *
 * Phase E1 (relay service) and E2 (capability routing) of
 * `docs/x31/merged-plan.md`.
 */

/** Worker bindings. */
export interface Env {
  /** One Durable Object per device; addressed by device id. */
  DEVICE_SESSION: DurableObjectNamespace;
  /** Credential verifier to device id. The relay stores only the verifier. */
  DEVICE_REGISTRY: KVNamespace;
  /** Capability hash to device id and expiry. Never a capability value. */
  CAPABILITY_REGISTRY: KVNamespace;
  /** The grant of every response that the broker enforces. */
  GRANT_REGISTRY: KVNamespace;
  /** The token that the broker pushes with. A response never holds it. */
  GITHUB_TOKEN?: string;
}

/** Relay envelope types (`schemas/relay-envelope.v1.json`). */
export type RelayEnvelopeType =
  | 'request'
  | 'response'
  | 'ack'
  | 'status'
  | 'cancel'
  | 'ping'
  | 'pong'
  | 'error'
  | 'session_hello'
  | 'nav_command'
  | 'nav_reply';

/** The relay transport envelope. */
export interface RelayEnvelope {
  relay_version: string;
  type: RelayEnvelopeType;
  device_id: string;
  session_id: string;
  seq: number;
  correlation_id?: string;
  issued_at: string;
  expires_at: string;
  principal_assertion?: PrincipalAssertion;
  payload?: unknown;
}

/** A principal assertion built by the relay from a verified agent identity. */
export interface PrincipalAssertion {
  agent_id: string;
  scopes?: string[];
  asserted_by: string;
  asserted_at: string;
}

/** One command parameter, in URL order (O5 draft). */
export interface NavParam {
  name: string;
  value: string;
}

/** `nav_command` payload: relay to phone (O5 draft). */
export interface NavCommandPayload {
  /** The capability, forwarded because the phone's record is authoritative. */
  t: string;
  /** The command name; absent means a read of the capability base. */
  cmd?: string;
  /** The command parameters, in URL order. */
  params?: NavParam[];
  /** The command sequence number; required with `cmd`, absent without it. */
  seq?: number;
}

/** `nav_reply` payload: phone to relay (O5 draft). */
export interface NavReplyPayload {
  http_status: number;
  body: string;
  error_code?: string;
}

/**
 * A device control frame.
 *
 * The relay envelope models the request path. The device control plane is
 * worker-internal and carries no repository content: it registers a capability
 * hash with the relay so the relay can route by hash (E2).
 */
export type DeviceControlFrame =
  | {
      kind: 'capability_register';
      /** Base64url SHA-256 of the capability value. The value itself is never sent. */
      hash: string;
      /** Epoch milliseconds after which the capability is no longer routable. */
      expires_at: number;
    }
  | {
      kind: 'capability_revoke';
      /** Base64url SHA-256 of the capability value being revoked. */
      hash: string;
    }
  | {
      kind: 'session_end';
    };

