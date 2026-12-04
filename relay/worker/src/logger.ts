/**
 * Injectable metadata-only logger seam for the relay Worker.
 *
 * Allowed fields: timestamps, device ID, session ID, correlation ID, route,
 * HTTP method, status, error code, byte counts, and reason tags.
 * Forbidden: credentials, Authorization headers, capabilities, nonces, MAC
 * keys, query strings, repository paths, command arguments, and bodies.
 */

/** Metadata-only log entry. */
export interface MetadataLogEntry {
  timestamp: string;
  event: string;
  route?: string;
  method?: string;
  status?: number;
  errorCode?: string;
  deviceId?: string;
  sessionId?: string;
  correlationId?: string;
  bytes?: number;
  reason?: string;
}

/** Injectable log sink; tests spy on `logSink.write`. */
export const logSink: { write: (entry: MetadataLogEntry) => void } = {
  write(_entry: MetadataLogEntry): void {
    // Metadata-only sink: silent by default in local/test runs so no console
    // scraping is needed and no log transport leaks metadata unintentionally.
  },
};

/** Emits a metadata-only log entry through `logSink`. */
export function emitLog(entry: Omit<MetadataLogEntry, 'timestamp'>): void {
  logSink.write({
    timestamp: new Date().toISOString(),
    ...entry,
  });
}
