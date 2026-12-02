function join(parts: Uint8Array[]) {
  if (parts.length === 1) return parts[0];
  const bytes = new Uint8Array(parts.reduce((size, part) => size + part.length, 0));
  let offset = 0;
  for (const part of parts) {
    bytes.set(part, offset);
    offset += part.length;
  }
  return bytes;
}

function startCodes(bytes: Uint8Array, offset: number) {
  const codes: { offset: number; size: number }[] = [];
  for (let i = offset; i + 2 < bytes.length; i++) {
    if (bytes[i] !== 0 || bytes[i + 1] !== 0) continue;
    if (bytes[i + 2] === 1) {
      codes.push({ offset: i, size: 3 });
      i += 2;
    } else if (bytes[i + 2] === 0 && bytes[i + 3] === 1) {
      codes.push({ offset: i, size: 4 });
      i += 3;
    }
  }
  return codes;
}

function bytesEqual(a?: Uint8Array, b?: Uint8Array) {
  if (!a || !b || a.length !== b.length) return false;
  for (let i = 0; i < a.length; i++) {
    if (a[i] !== b[i]) return false;
  }
  return true;
}

const FALLBACK_CODECS = ['avc1.42E01E', 'avc1.640028'] as const;

function ensure4ByteAnnexB(nal: Uint8Array, prefix: number): Uint8Array {
  if (prefix === 4) return nal;
  const out = new Uint8Array(nal.length + 1);
  out[0] = 0;
  out.set(nal, 1);
  return out;
}

type CodecSupport = { codec: string; optimizeForLatency: boolean; hardwareAcceleration: HardwareAcceleration };
type QueuedUnit = {
  isKey: boolean;
  sps: Uint8Array;
  pps: Uint8Array;
  nals: Uint8Array[];
  streamCodec: string;
  timestamp: number;
};

// screenrecord sends an Annex B byte stream. ADB reads can split or combine NAL units.
export function decodeAndroidVideo(onFrame: (frame: VideoFrame) => void, onError: (message: string) => void) {
  const decoder = new VideoDecoder({ output: onFrame, error: (reason) => onError(reason.message) });
  let closed = false;
  let pending = new Uint8Array(0);
  let started = false;
  let prefixSize = 0;
  let sps: Uint8Array | undefined;
  let pps: Uint8Array | undefined;
  let configuredSps: Uint8Array | undefined;
  let streamCodec = '';
  let configuredCodec = '';
  let accessUnit: Uint8Array[] = [];
  let hasSlice = false;
  let key = false;
  let needKey = true;
  let lastTimestamp = -1;
  let sourceTimestamp: number | undefined;
  let sourceClock: { pts: bigint; local: number } | undefined;
  let idleTimer = 0;
  let queuedUnits: QueuedUnit[] = [];
  let flushingQueue = false;
  const resolvedCodecs = new Map<string, CodecSupport>();
  const pendingResolutions = new Map<string, Promise<CodecSupport>>();

  function resolveCodec(codec: string): Promise<CodecSupport> {
    const cached = resolvedCodecs.get(codec);
    if (cached) return Promise.resolve(cached);
    const inflight = pendingResolutions.get(codec);
    if (inflight) return inflight;
    const task = (async () => {
      const candidates = Array.from(new Set([codec, ...FALLBACK_CODECS].filter(Boolean)));
      if (typeof VideoDecoder.isConfigSupported === 'function') {
        for (const candidate of candidates) {
          for (const hardwareAcceleration of ['prefer-hardware', 'no-preference'] as const) {
            try {
              const optimizeForLatency = true;
              const support = await VideoDecoder.isConfigSupported({
                codec: candidate,
                hardwareAcceleration,
                optimizeForLatency,
              });
              if (support.supported) {
                const match = { codec: candidate, optimizeForLatency, hardwareAcceleration };
                resolvedCodecs.set(codec, match);
                return match;
              }
            } catch {
              // Try next fallback codec.
            }
          }
        }
      }
      const fallback = { codec, optimizeForLatency: true, hardwareAcceleration: 'no-preference' } as const;
      resolvedCodecs.set(codec, fallback);
      return fallback;
    })();
    pendingResolutions.set(codec, task);
    void task.finally(() => pendingResolutions.delete(codec));
    return task;
  }

  function configureWithFallback(preferred: CodecSupport, spsBytes: Uint8Array, sourceCodec: string) {
    const candidates = Array.from(new Set([preferred.codec, sourceCodec, ...FALLBACK_CODECS].filter(Boolean)));
    let lastError: unknown;
    for (const codec of candidates) {
      for (const latencyFlag of preferred.optimizeForLatency ? [true, false] : [false]) {
        try {
          decoder.configure({
            codec,
            hardwareAcceleration: latencyFlag ? preferred.hardwareAcceleration : 'no-preference',
            ...(latencyFlag ? { optimizeForLatency: true } : {}),
          });
          configuredCodec = sourceCodec;
          configuredSps = spsBytes;
          return;
        } catch (err) {
          lastError = err;
        }
      }
    }
    throw lastError instanceof Error ? lastError : new Error(String(lastError ?? 'Unsupported H.264 codec.'));
  }

  function resetDecoder() {
    if (decoder.state === 'configured') decoder.reset();
    configuredCodec = '';
    configuredSps = undefined;
    queuedUnits = [];
    needKey = true;
  }

  function drainQueue() {
    if (flushingQueue || closed || decoder.state === 'closed') return;
    while (queuedUnits.length > 0 && !closed && (decoder.state as CodecState) !== 'closed') {
      const unit = queuedUnits[0];
      const needsConfigure = configuredCodec !== unit.streamCodec || !bytesEqual(unit.sps, configuredSps);
      if (needsConfigure) {
        const cached = resolvedCodecs.get(unit.streamCodec);
        if (!cached) {
          flushingQueue = true;
          void resolveCodec(unit.streamCodec)
            .then(() => {
              flushingQueue = false;
              drainQueue();
            })
            .catch((err) => {
              flushingQueue = false;
              if (!closed) onError(String(err));
            });
          return;
        }
        if (decoder.state === 'configured') decoder.reset();
        configureWithFallback(cached, unit.sps, unit.streamCodec);
      }
      queuedUnits.shift();
      decoder.decode(new EncodedVideoChunk({
        type: unit.isKey ? 'key' : 'delta',
        timestamp: unit.timestamp,
        data: join(unit.isKey ? [unit.sps, unit.pps, ...unit.nals] : unit.nals),
      }));
    }
  }

  function submit() {
    if (!hasSlice) return;
    const nals = accessUnit;
    const isKey = key;
    accessUnit = [];
    hasSlice = false;
    key = false;
    if (closed || !sps || !pps || decoder.state === 'closed') return;
    const pendingUnit = queuedUnits[queuedUnits.length - 1];
    const activeCodec = pendingUnit?.streamCodec ?? configuredCodec;
    const activeSps = pendingUnit?.sps ?? configuredSps;
    const spsChanged = Boolean(activeSps && !bytesEqual(sps, activeSps));
    if (activeCodec !== streamCodec || spsChanged || decoder.decodeQueueSize + queuedUnits.length > 16) {
      resetDecoder();
    }
    if (needKey && !isKey) return;
    needKey = false;
    const timestamp = Math.max(sourceTimestamp ?? Math.round(performance.now() * 1000), lastTimestamp + 1);
    lastTimestamp = timestamp;
    queuedUnits.push({ isKey, sps, pps, nals, streamCodec, timestamp });
    drainQueue();
  }

  function nal(rawBytes: Uint8Array, prefix: number) {
    const bytes = ensure4ByteAnnexB(rawBytes, prefix);
    const normPrefix = 4;
    const type = bytes[normPrefix] & 0x1f;
    if (type === 7 && bytes.length >= normPrefix + 4) {
      submit();
      sps = bytes;
      streamCodec = 'avc1.' + Array.from(bytes.subarray(normPrefix + 1, normPrefix + 4),
        (value) => value.toString(16).padStart(2, '0')).join('');
      return;
    }
    if (type === 8) {
      submit();
      pps = bytes;
      return;
    }
    if (type === 9 || type === 6) submit();
    if (type === 1 || type === 5) {
      // An unsigned Exp-Golomb value of zero starts with a one bit (first_mb_in_slice).
      if (bytes.length > normPrefix + 1 && (bytes[normPrefix + 1] & 0x80)) submit();
      hasSlice = true;
      key ||= type === 5;
    }
    accessUnit.push(bytes);
  }

  function flush() {
    window.clearTimeout(idleTimer);
    idleTimer = 0;
    if (closed || decoder.state === 'closed') return;
    if (started && pending.length > prefixSize) {
      const tail = pending;
      const tailPrefix = prefixSize;
      pending = new Uint8Array(0);
      started = false;
      prefixSize = 0;
      nal(tail, tailPrefix);
    }
    submit();
  }

  function scheduleFlush() {
    window.clearTimeout(idleTimer);
    idleTimer = window.setTimeout(() => {
      idleTimer = 0;
      try {
        flush();
      } catch (error) {
        if (!closed) onError(String(error));
      }
    }, 35);
  }

  function pushBytes(chunk: Uint8Array) {
      if (closed || decoder.state === 'closed') return;
      const bytes = join([pending, chunk]);
      const codes = startCodes(bytes, started ? Math.max(prefixSize, pending.length - 3) : 0);
      let offset = 0;
      for (const code of codes) {
        if (started && code.offset > offset + prefixSize) nal(bytes.slice(offset, code.offset), prefixSize);
        offset = code.offset;
        prefixSize = code.size;
        started = true;
      }
      pending = started ? bytes.slice(offset) : bytes.slice(-3);
      if (pending.length > 4 * 1024 * 1024) throw new Error('Android sent an oversized video unit.');
      if (started) scheduleFlush();
  }

  function pushPacket(packet: Uint8Array) {
    // A framed scrcpy packet ends on an access-unit boundary. Parse views of
    // that packet directly to avoid the streaming parser's copies and timer.
    const codes = startCodes(packet, 0);
    for (let i = 0; i < codes.length; i++) {
      const { offset, size } = codes[i];
      const end = codes[i + 1]?.offset ?? packet.length;
      if (end > offset + size) nal(packet.subarray(offset, end), size);
    }
    submit();
  }

  return {
    push(chunk: Uint8Array) {
      // Framed scrcpy packets carry one complete encoder output buffer and its PTS.
      // screenrecord still arrives as a raw Annex B stream.
      if (chunk.length > 12 && chunk[0] === 0x41 && chunk[1] === 0x56 && chunk[2] === 0x43 && chunk[3] === 0x31) {
        const flagsAndPts = new DataView(chunk.buffer, chunk.byteOffset, chunk.byteLength).getBigUint64(4);
        if ((flagsAndPts & 0x8000000000000000n) === 0n) {
          const pts = flagsAndPts & 0x3fffffffffffffffn;
          const local = Math.round(performance.now() * 1000);
          sourceClock ??= { pts, local };
          const elapsed = pts - sourceClock.pts;
          // WebCodecs requires safe integer timestamps. Rebase the device clock
          // and fall back to the arrival clock if the device resets its clock.
          const converted = sourceClock.local + Number(elapsed);
          if (Number.isSafeInteger(converted) && Math.abs(converted - local) < 10_000_000) {
            sourceTimestamp = converted;
          } else {
            sourceClock = { pts, local };
            sourceTimestamp = local;
          }
        }
        try {
          pushPacket(chunk.subarray(12));
        } finally {
          sourceTimestamp = undefined;
        }
      } else {
        pushBytes(chunk);
      }
    },
    flush,
    close() {
      closed = true;
      window.clearTimeout(idleTimer);
      idleTimer = 0;
      queuedUnits = [];
      if (decoder.state !== 'closed') decoder.close();
    },
  };
}
