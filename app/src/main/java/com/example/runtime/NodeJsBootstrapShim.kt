package com.example.runtime

/**
 * Generates the embedded Node.js-compatible JavaScript bootstrap shim for QuickJS-NG.
 * Kept in its own module for clarity and direct testability.
 */
object NodeJsBootstrapShim {

    internal fun jsQuote(value: String): String {
        val sb = StringBuilder(value.length + 2)
        sb.append('"')
        for (ch in value) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\u2028' -> sb.append("\\u2028")
                '\u2029' -> sb.append("\\u2029")
                else -> if (ch.code < 0x20) {
                    sb.append(String.format("\\u%04x", ch.code))
                } else {
                    sb.append(ch)
                }
            }
        }
        sb.append('"')
        return sb.toString()
    }

    fun build(argvJson: String, envJson: String, nodeVersion: String): String = """
(function () {
  const host = globalThis.__cp;
  const __fmt = (v) => {
    if (v === null) return 'null';
    if (v === undefined) return 'undefined';
    if (typeof v === 'string') return v;
    if (v instanceof Error) return v.stack || (v.name + ': ' + v.message);
    if (typeof Buffer !== 'undefined' && Buffer.isBuffer(v)) {
      const hex = Array.from(v.subarray(0, 50)).map(b => b.toString(16).padStart(2, '0')).join(' ');
      return '<Buffer ' + hex + (v.length > 50 ? ' ... ' + (v.length - 50) + ' more bytes' : '') + '>';
    }
    if (typeof v === 'object') {
      try { return JSON.stringify(v, null, 2); } catch (_) { return String(v); }
    }
    return String(v);
  };

  globalThis.console = {
    log: (...a) => host.out(a.map(__fmt).join(' ')),
    info: (...a) => host.out(a.map(__fmt).join(' ')),
    debug: (...a) => host.out(a.map(__fmt).join(' ')),
    dir: (v) => host.out(__fmt(v)),
    warn: (...a) => host.err(a.map(__fmt).join(' ')),
    error: (...a) => host.err(a.map(__fmt).join(' ')),
    assert: (cond, ...a) => { if (!cond) host.err('Assertion failed: ' + a.map(__fmt).join(' ')); },
    _timers: {},
    time: (label = 'default') => { console._timers[label] = host.nowMs(); },
    timeEnd: (label = 'default') => {
      const start = console._timers[label];
      if (start !== undefined) {
        host.out(label + ': ' + (host.nowMs() - start).toFixed(2) + 'ms');
        delete console._timers[label];
      }
    }
  };

  const __env = JSON.parse(${jsQuote(envJson)});
  const __argv = JSON.parse(${jsQuote(argvJson)});

  globalThis.process = {
    version: ${jsQuote(nodeVersion)},
    versions: { node: ${jsQuote(nodeVersion.removePrefix("v"))}, quickjs: 'ng-es2023' },
    platform: 'linux',
    arch: 'arm64',
    env: __env,
    argv: __argv,
    execPath: '/usr/bin/node',
    cwd: () => host.cwd(),
    chdir: (d) => host.chdir(String(d)),
    exit: (code = 0) => {
      host.exit(Number(code) || 0);
      throw new Error('__CODEPILOT_PROCESS_EXIT__');
    },
    stdout: { write: (s) => { host.out(String(s).replace(/\n$/, '')); return true; }, isTTY: false },
    stderr: { write: (s) => { host.err(String(s).replace(/\n$/, '')); return true; }, isTTY: false },
    nextTick: (fn, ...args) => Promise.resolve().then(() => fn(...args)),
    hrtime: Object.assign(
      (prev) => {
        const ms = host.nowMs();
        const sec = Math.floor(ms / 1000);
        const ns = Math.floor((ms % 1000) * 1e6);
        return prev ? [sec - prev[0], ns - prev[1]] : [sec, ns];
      },
      { bigint: () => BigInt(Math.floor(host.nowMs())) * 1000000n }
    ),
    on: () => globalThis.process,
    once: () => globalThis.process,
    off: () => globalThis.process,
    emit: () => false
  };

  // Timers backed by Kotlin coroutines
  let __timerSeq = 1;
  const __activeTimers = new Set();
  globalThis.setTimeout = (fn, ms = 0, ...args) => {
    const id = __timerSeq++;
    __activeTimers.add(id);
    host.sleep(Number(ms) || 0).then(() => {
      if (__activeTimers.delete(id) && typeof fn === 'function') fn(...args);
    });
    return id;
  };
  globalThis.clearTimeout = (id) => { __activeTimers.delete(id); };
  globalThis.setInterval = (fn, ms = 100, ...args) => {
    const id = __timerSeq++;
    __activeTimers.add(id);
    const loop = () => {
      host.sleep(Math.max(10, Number(ms) || 100)).then(() => {
        if (!__activeTimers.has(id)) return;
        if (typeof fn === 'function') fn(...args);
        if (__activeTimers.has(id)) loop();
      });
    };
    loop();
    return id;
  };
  globalThis.clearInterval = (id) => { __activeTimers.delete(id); };

  // Pure binary-safe UTF-8 & Base64 helpers (no byte >= 0x80 corruption)
  const __B64_CHARS = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/';
  const __B64_LOOKUP = new Int16Array(128).fill(-1);
  for (let i = 0; i < __B64_CHARS.length; i++) __B64_LOOKUP[__B64_CHARS.charCodeAt(i)] = i;

  function __bytesToBase64(bytes) {
    if (!bytes || bytes.length === 0) return '';
    const u8 = bytes instanceof Uint8Array ? bytes : new Uint8Array(bytes);
    let out = '';
    const len = u8.length;
    for (let i = 0; i < len; i += 3) {
      const b0 = u8[i];
      const has1 = i + 1 < len;
      const has2 = i + 2 < len;
      const b1 = has1 ? u8[i + 1] : 0;
      const b2 = has2 ? u8[i + 2] : 0;
      out += __B64_CHARS[b0 >> 2];
      out += __B64_CHARS[((b0 & 3) << 4) | (b1 >> 4)];
      out += has1 ? __B64_CHARS[((b1 & 15) << 2) | (b2 >> 6)] : '=';
      out += has2 ? __B64_CHARS[b2 & 63] : '=';
    }
    return out;
  }

  function __base64ToBytes(str) {
    const clean = String(str || '').replace(/[\r\n\s]+/g, '').replace(/-/g, '+').replace(/_/g, '/');
    if (!clean.length) return new Uint8Array(0);
    const pad = (4 - (clean.length % 4)) % 4;
    const padded = clean + '='.repeat(pad);
    const out = new Uint8Array((padded.length / 4) * 3);
    let o = 0;
    for (let i = 0; i < padded.length; i += 4) {
      const c0 = __B64_LOOKUP[padded.charCodeAt(i)] ?? -1;
      const c1 = __B64_LOOKUP[padded.charCodeAt(i + 1)] ?? -1;
      const ch2 = padded.charCodeAt(i + 2);
      const ch3 = padded.charCodeAt(i + 3);
      const c2 = ch2 === 61 ? -2 : (__B64_LOOKUP[ch2] ?? -1);
      const c3 = ch3 === 61 ? -2 : (__B64_LOOKUP[ch3] ?? -1);
      if (c0 < 0 || c1 < 0) break;
      out[o++] = (c0 << 2) | (c1 >> 4);
      if (c2 >= 0) {
        out[o++] = ((c1 & 15) << 4) | (c2 >> 2);
        if (c3 >= 0) out[o++] = ((c2 & 3) << 6) | c3;
      }
    }
    return o === out.length ? out : out.subarray(0, o);
  }

  function __utf8Encode(str) {
    const s = String(str);
    const out = [];
    for (let i = 0; i < s.length; i++) {
      let c = s.charCodeAt(i);
      if (c >= 0xd800 && c <= 0xdbff && i + 1 < s.length) {
        const next = s.charCodeAt(i + 1);
        if (next >= 0xdc00 && next <= 0xdfff) {
          c = 0x10000 + ((c - 0xd800) << 10) + (next - 0xdc00);
          i++;
        }
      }
      if (c < 0x80) out.push(c);
      else if (c < 0x800) out.push(0xc0 | (c >> 6), 0x80 | (c & 0x3f));
      else if (c < 0x10000) out.push(0xe0 | (c >> 12), 0x80 | ((c >> 6) & 0x3f), 0x80 | (c & 0x3f));
      else out.push(0xf0 | (c >> 18), 0x80 | ((c >> 12) & 0x3f), 0x80 | ((c >> 6) & 0x3f), 0x80 | (c & 0x3f));
    }
    return new Uint8Array(out);
  }

  function __utf8Decode(bytes) {
    const u8 = bytes instanceof Uint8Array ? bytes : new Uint8Array(bytes);
    let out = '';
    let i = 0;
    while (i < u8.length) {
      const b0 = u8[i++];
      if (b0 < 0x80) {
        out += String.fromCharCode(b0);
      } else if ((b0 & 0xe0) === 0xc0 && i < u8.length) {
        const b1 = u8[i++];
        out += String.fromCharCode(((b0 & 0x1f) << 6) | (b1 & 0x3f));
      } else if ((b0 & 0xf0) === 0xe0 && i + 1 < u8.length) {
        const b1 = u8[i++];
        const b2 = u8[i++];
        out += String.fromCharCode(((b0 & 0x0f) << 12) | ((b1 & 0x3f) << 6) | (b2 & 0x3f));
      } else if ((b0 & 0xf8) === 0xf0 && i + 2 < u8.length) {
        const b1 = u8[i++];
        const b2 = u8[i++];
        const b3 = u8[i++];
        let cp = ((b0 & 0x07) << 18) | ((b1 & 0x3f) << 12) | ((b2 & 0x3f) << 6) | (b3 & 0x3f);
        cp -= 0x10000;
        out += String.fromCharCode(0xd800 + (cp >> 10), 0xdc00 + (cp & 0x3ff));
      } else {
        out += '\uFFFD';
      }
    }
    return out;
  }

  globalThis.TextEncoder = class TextEncoder {
    encode(str = '') { return __utf8Encode(str); }
  };
  globalThis.TextDecoder = class TextDecoder {
    decode(bytes = new Uint8Array(0)) {
      if (bytes instanceof ArrayBuffer) return __utf8Decode(new Uint8Array(bytes));
      if (ArrayBuffer.isView(bytes)) return __utf8Decode(new Uint8Array(bytes.buffer, bytes.byteOffset, bytes.byteLength));
      return __utf8Decode(bytes);
    }
  };

  function __toUint8Array(data, encoding) {
    if (data instanceof Uint8Array) return data;
    if (ArrayBuffer.isView(data)) return new Uint8Array(data.buffer, data.byteOffset, data.byteLength);
    if (data instanceof ArrayBuffer) return new Uint8Array(data);
    return BufferPolyfill.from(String(data), encoding || 'utf8');
  }

  // Binary-safe Buffer implementation
  class BufferPolyfill extends Uint8Array {
    static from(input, encodingOrOffset = 'utf8', length) {
      if (typeof input === 'string') {
        const enc = String(encodingOrOffset || 'utf8').toLowerCase();
        if (enc === 'base64' || enc === 'base64url') {
          const decoded = __base64ToBytes(input);
          const out = new BufferPolyfill(decoded.length);
          out.set(decoded);
          return out;
        }
        if (enc === 'hex') {
          const clean = input.replace(/\s+/g, '');
          const len = Math.floor(clean.length / 2);
          const out = new BufferPolyfill(len);
          for (let i = 0; i < len; i++) out[i] = parseInt(clean.slice(i * 2, i * 2 + 2), 16) & 0xff;
          return out;
        }
        if (enc === 'latin1' || enc === 'binary' || enc === 'ascii') {
          const out = new BufferPolyfill(input.length);
          for (let i = 0; i < input.length; i++) out[i] = input.charCodeAt(i) & 0xff;
          return out;
        }
        const bytes = __utf8Encode(input);
        const out = new BufferPolyfill(bytes.length);
        out.set(bytes);
        return out;
      }
      if (input instanceof ArrayBuffer) {
        const off = Number(encodingOrOffset) || 0;
        const view = length !== undefined ? new Uint8Array(input, off, length) : new Uint8Array(input, off);
        const out = new BufferPolyfill(view.length);
        out.set(view);
        return out;
      }
      if (ArrayBuffer.isView(input)) {
        const view = new Uint8Array(input.buffer, input.byteOffset, input.byteLength);
        const out = new BufferPolyfill(view.length);
        out.set(view);
        return out;
      }
      if (Array.isArray(input)) {
        const out = new BufferPolyfill(input.length);
        for (let i = 0; i < input.length; i++) out[i] = Number(input[i]) & 0xff;
        return out;
      }
      return new BufferPolyfill(0);
    }
    static alloc(size, fill = 0, encoding = 'utf8') {
      const b = new BufferPolyfill(Number(size) || 0);
      if (fill !== undefined && fill !== 0) {
        if (typeof fill === 'number') {
          b.fill(fill & 0xff);
        } else {
          const fillBytes = __toUint8Array(fill, encoding);
          if (fillBytes.length > 0) {
            for (let i = 0; i < b.length; i++) b[i] = fillBytes[i % fillBytes.length];
          }
        }
      }
      return b;
    }
    static allocUnsafe(size) { return new BufferPolyfill(Number(size) || 0); }
    static concat(list, totalLength) {
      const bufs = list.map(x => __toUint8Array(x));
      const total = totalLength !== undefined ? totalLength : bufs.reduce((s, x) => s + x.length, 0);
      const out = new BufferPolyfill(total);
      let off = 0;
      for (const item of bufs) {
        if (off >= total) break;
        const slice = item.length > total - off ? item.subarray(0, total - off) : item;
        out.set(slice, off);
        off += slice.length;
      }
      return out;
    }
    static isBuffer(obj) { return obj instanceof BufferPolyfill || obj instanceof Uint8Array; }
    static byteLength(input, encoding = 'utf8') {
      if (input instanceof Uint8Array || ArrayBuffer.isView(input) || input instanceof ArrayBuffer) return input.byteLength;
      return BufferPolyfill.from(String(input), encoding).length;
    }
    equals(other) {
      if (!(other instanceof Uint8Array) || other.length !== this.length) return false;
      for (let i = 0; i < this.length; i++) if (this[i] !== other[i]) return false;
      return true;
    }
    toString(encoding = 'utf8', start = 0, end = this.length) {
      const view = (start === 0 && end === this.length) ? this : this.subarray(start, end);
      const enc = String(encoding || 'utf8').toLowerCase();
      if (enc === 'base64') return __bytesToBase64(view);
      if (enc === 'base64url') return __bytesToBase64(view).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
      if (enc === 'hex') {
        let h = '';
        for (let i = 0; i < view.length; i++) h += view[i].toString(16).padStart(2, '0');
        return h;
      }
      if (enc === 'latin1' || enc === 'binary' || enc === 'ascii') {
        let s = '';
        for (let i = 0; i < view.length; i++) s += String.fromCharCode(view[i]);
        return s;
      }
      return __utf8Decode(view);
    }
  }
  globalThis.Buffer = BufferPolyfill;

  class EventEmitter {
    constructor() { this._ev = {}; }
    on(e, fn) { (this._ev[e] = this._ev[e] || []).push(fn); return this; }
    addListener(e, fn) { return this.on(e, fn); }
    once(e, fn) {
      const w = (...a) => { this.off(e, w); fn(...a); };
      return this.on(e, w);
    }
    off(e, fn) { this._ev[e] = (this._ev[e] || []).filter(x => x !== fn); return this; }
    removeListener(e, fn) { return this.off(e, fn); }
    removeAllListeners(e) { if (e) delete this._ev[e]; else this._ev = {}; return this; }
    listeners(e) { return (this._ev[e] || []).slice(); }
    emit(e, ...a) {
      const list = (this._ev[e] || []).slice();
      for (const fn of list) fn(...a);
      return list.length > 0;
    }
  }

  // Always install full WHATWG-style URLSearchParams & URL (even if engine provides a minimal URL)
  function __encodeFormParam(str) {
    return encodeURIComponent(String(str)).replace(/%20/g, '+');
  }
  function __decodeFormParam(str) {
    return decodeURIComponent(String(str).replace(/\+/g, ' '));
  }

  class CodePilotURLSearchParams {
    constructor(init = '', onChange = null) {
      this._entries = [];
      this._onChange = typeof onChange === 'function' ? onChange : null;
      if (typeof init === 'string') {
        this._parseString(init);
      } else if (init instanceof CodePilotURLSearchParams) {
        for (const [k, v] of init._entries) this._entries.push([k, v]);
      } else if (Array.isArray(init)) {
        for (const pair of init) {
          if (Array.isArray(pair) && pair.length >= 2) {
            this._entries.push([String(pair[0]), String(pair[1])]);
          }
        }
      } else if (init && typeof init === 'object') {
        for (const k of Object.keys(init)) this._entries.push([String(k), String(init[k])]);
      }
    }
    _parseString(str) {
      this._entries.length = 0;
      const clean = String(str || '').replace(/^\?/, '');
      if (!clean) return;
      for (const part of clean.split('&')) {
        if (!part) continue;
        const eq = part.indexOf('=');
        const k = eq >= 0 ? __decodeFormParam(part.slice(0, eq)) : __decodeFormParam(part);
        const v = eq >= 0 ? __decodeFormParam(part.slice(eq + 1)) : '';
        this._entries.push([k, v]);
      }
    }
    _notify() { if (this._onChange) this._onChange(); }
    get size() { return this._entries.length; }
    append(name, value) {
      this._entries.push([String(name), String(value)]);
      this._notify();
    }
    delete(name, value) {
      const key = String(name);
      const hasVal = value !== undefined;
      const val = hasVal ? String(value) : null;
      this._entries = this._entries.filter(([k, v]) => k !== key || (hasVal && v !== val));
      this._notify();
    }
    get(name) {
      const key = String(name);
      for (const [k, v] of this._entries) if (k === key) return v;
      return null;
    }
    getAll(name) {
      const key = String(name);
      const res = [];
      for (const [k, v] of this._entries) if (k === key) res.push(v);
      return res;
    }
    has(name, value) {
      const key = String(name);
      const hasVal = value !== undefined;
      const val = hasVal ? String(value) : null;
      return this._entries.some(([k, v]) => k === key && (!hasVal || v === val));
    }
    set(name, value) {
      const key = String(name);
      const val = String(value);
      let replaced = false;
      const next = [];
      for (const [k, v] of this._entries) {
        if (k === key) {
          if (!replaced) { next.push([key, val]); replaced = true; }
        } else {
          next.push([k, v]);
        }
      }
      if (!replaced) next.push([key, val]);
      this._entries = next;
      this._notify();
    }
    sort() {
      this._entries.sort((a, b) => (a[0] < b[0] ? -1 : a[0] > b[0] ? 1 : 0));
      this._notify();
    }
    keys() { return this._entries.map(e => e[0])[Symbol.iterator](); }
    values() { return this._entries.map(e => e[1])[Symbol.iterator](); }
    entries() { return this._entries.map(e => [e[0], e[1]])[Symbol.iterator](); }
    forEach(cb, thisArg) { for (const [k, v] of this._entries) cb.call(thisArg, v, k, this); }
    [Symbol.iterator]() { return this.entries(); }
    toString() {
      return this._entries.map(([k, v]) => __encodeFormParam(k) + '=' + __encodeFormParam(v)).join('&');
    }
  }

  function __normalizeUrlPath(p) {
    const segs = String(p || '/').split('/');
    const out = [];
    for (let i = 0; i < segs.length; i++) {
      const seg = segs[i];
      if (seg === '' && i === 0) continue;
      if (seg === '.') continue;
      if (seg === '..') { if (out.length) out.pop(); }
      else out.push(seg);
    }
    return '/' + out.join('/');
  }

  function __parseRawUrl(raw) {
    const s = String(raw);
    const m = s.match(/^([a-zA-Z][a-zA-Z0-9+.-]*:)?(\/\/([^/?#]*))?([^?#]*)(\?[^#]*)?(#.*)?$/);
    const protocol = (m && m[1]) ? m[1].toLowerCase() : '';
    const hasSlashes = Boolean(m && m[2]);
    const authority = (m && m[3]) || '';
    let auth = '';
    let hostPort = authority;
    const atIdx = authority.lastIndexOf('@');
    if (atIdx >= 0) {
      auth = authority.slice(0, atIdx);
      hostPort = authority.slice(atIdx + 1);
    }
    let username = '';
    let password = '';
    if (auth) {
      const col = auth.indexOf(':');
      if (col >= 0) { username = auth.slice(0, col); password = auth.slice(col + 1); }
      else username = auth;
    }
    let hostname = hostPort;
    let port = '';
    if (hostPort.startsWith('[')) {
      const endBracket = hostPort.indexOf(']');
      if (endBracket >= 0) {
        hostname = hostPort.slice(0, endBracket + 1);
        if (hostPort[endBracket + 1] === ':') port = hostPort.slice(endBracket + 2);
      }
    } else {
      const col = hostPort.lastIndexOf(':');
      if (col >= 0) { hostname = hostPort.slice(0, col); port = hostPort.slice(col + 1); }
    }
    const pathname = (m && m[4]) ? m[4] : (hasSlashes ? '/' : '');
    const search = (m && m[5]) || '';
    const hash = (m && m[6]) || '';
    return { protocol, hasSlashes, auth, username, password, hostname, port, host: port ? (hostname + ':' + port) : hostname, pathname, search, hash };
  }

  class CodePilotURL {
    constructor(input, base) {
      const inp = String(input);
      let resolved;
      const pInp = __parseRawUrl(inp);
      if (pInp.protocol) {
        resolved = pInp;
        if (resolved.hasSlashes) resolved.pathname = __normalizeUrlPath(resolved.pathname || '/');
      } else {
        if (base === undefined || base === null) {
          throw new TypeError('Invalid URL: ' + inp);
        }
        const b = base instanceof CodePilotURL ? base : new CodePilotURL(String(base));
        if (inp.startsWith('//')) {
          resolved = __parseRawUrl(b.protocol + inp);
          resolved.pathname = __normalizeUrlPath(resolved.pathname || '/');
        } else if (inp.startsWith('#')) {
          resolved = __parseRawUrl(b.href);
          resolved.hash = inp;
        } else if (inp.startsWith('?')) {
          resolved = __parseRawUrl(b.href);
          const hashIdx = inp.indexOf('#');
          resolved.search = hashIdx >= 0 ? inp.slice(0, hashIdx) : inp;
          resolved.hash = hashIdx >= 0 ? inp.slice(hashIdx) : '';
        } else {
          resolved = __parseRawUrl(b.origin + '/');
          resolved.username = b.username;
          resolved.password = b.password;
          let targetPath = pInp.pathname;
          if (!targetPath) {
            targetPath = b.pathname || '/';
          } else if (!targetPath.startsWith('/')) {
            const baseDir = (b.pathname || '/').replace(/\/[^/]*$/, '/');
            targetPath = baseDir + targetPath;
          }
          resolved.pathname = __normalizeUrlPath(targetPath);
          resolved.search = (!pInp.pathname && !pInp.search) ? b.search : pInp.search;
          resolved.hash = pInp.hash;
        }
      }
      this.protocol = resolved.protocol;
      this.username = resolved.username;
      this.password = resolved.password;
      this.hostname = resolved.hostname;
      this.port = resolved.port;
      this.pathname = resolved.pathname || '/';
      this._search = resolved.search || '';
      this.hash = resolved.hash || '';
      this._searchParams = new CodePilotURLSearchParams(this._search, () => {
        const s = this._searchParams.toString();
        this._search = s ? ('?' + s) : '';
      });
    }
    get host() { return this.port ? (this.hostname + ':' + this.port) : this.hostname; }
    set host(v) {
      const s = String(v);
      const col = s.lastIndexOf(':');
      if (col >= 0) { this.hostname = s.slice(0, col); this.port = s.slice(col + 1); }
      else { this.hostname = s; this.port = ''; }
    }
    get origin() { return (this.protocol && this.hostname) ? (this.protocol + '//' + this.host) : 'null'; }
    get search() { return this._search; }
    set search(v) {
      const s = String(v || '');
      this._search = s ? (s.startsWith('?') ? s : ('?' + s)) : '';
      this._searchParams._parseString(this._search);
    }
    get searchParams() { return this._searchParams; }
    get href() {
      const auth = this.username ? (this.username + (this.password ? (':' + this.password) : '') + '@') : '';
      const authority = this.hostname ? ('//' + auth + this.host) : '';
      return this.protocol + authority + this.pathname + this._search + this.hash;
    }
    set href(v) {
      const next = new CodePilotURL(String(v));
      this.protocol = next.protocol;
      this.username = next.username;
      this.password = next.password;
      this.hostname = next.hostname;
      this.port = next.port;
      this.pathname = next.pathname;
      this.search = next.search;
      this.hash = next.hash;
    }
    toString() { return this.href; }
    toJSON() { return this.href; }
  }

  const urlMod = {
    URL: CodePilotURL,
    URLSearchParams: CodePilotURLSearchParams,
    parse: (u, parseQueryString = false) => {
      const p = __parseRawUrl(u);
      const queryStr = p.search ? p.search.slice(1) : '';
      let queryVal = queryStr || null;
      if (parseQueryString) {
        const obj = {};
        const sp = new CodePilotURLSearchParams(queryStr);
        for (const [k, v] of sp.entries()) {
          if (Object.prototype.hasOwnProperty.call(obj, k)) {
            obj[k] = Array.isArray(obj[k]) ? [...obj[k], v] : [obj[k], v];
          } else {
            obj[k] = v;
          }
        }
        queryVal = obj;
      }
      const pathname = p.pathname || (p.hasSlashes ? '/' : null);
      const path = (pathname || '') + (p.search || '');
      return {
        protocol: p.protocol || null,
        slashes: p.hasSlashes || null,
        auth: p.auth || null,
        host: p.host || null,
        port: p.port || null,
        hostname: p.hostname || null,
        hash: p.hash || null,
        search: p.search || null,
        query: queryVal,
        pathname,
        path: path || null,
        href: String(u)
      };
    },
    format: (obj) => {
      if (obj instanceof CodePilotURL) return obj.href;
      if (typeof obj === 'string') return obj;
      const proto = obj.protocol ? (obj.protocol.endsWith(':') ? obj.protocol : obj.protocol + ':') : '';
      const slashes = (obj.slashes || proto === 'http:' || proto === 'https:') ? '//' : '';
      const auth = obj.auth ? obj.auth + '@' : '';
      const host = obj.host || (obj.hostname ? (obj.port ? obj.hostname + ':' + obj.port : obj.hostname) : '');
      const pathname = obj.pathname || '';
      const search = obj.search || (obj.query && typeof obj.query === 'object' ? '?' + new CodePilotURLSearchParams(obj.query).toString() : (obj.query ? '?' + obj.query : ''));
      const hash = obj.hash ? (obj.hash.startsWith('#') ? obj.hash : '#' + obj.hash) : '';
      return proto + (host ? slashes + auth + host : '') + pathname + search + hash;
    },
    resolve: (from, to) => new CodePilotURL(to, from).href
  };
  globalThis.URL = CodePilotURL;
  globalThis.URLSearchParams = CodePilotURLSearchParams;

  // fetch() backed by OkHttp (binary-safe via bodyBase64)
  globalThis.fetch = async (url, init = {}) => {
    const targetUrl = url instanceof CodePilotURL ? url.href : String(url);
    let bodyStr = null;
    if (init.body !== undefined && init.body !== null) {
      if (init.body instanceof Uint8Array || ArrayBuffer.isView(init.body)) {
        bodyStr = BufferPolyfill.from(init.body).toString('utf8');
      } else {
        bodyStr = String(init.body);
      }
    }
    const raw = await host.httpFetch(
      targetUrl,
      String(init.method || 'GET'),
      JSON.stringify(init.headers || {}),
      bodyStr
    );
    const parsed = JSON.parse(raw);
    const rawBytes = parsed.bodyBase64 !== undefined
      ? __base64ToBytes(parsed.bodyBase64)
      : __utf8Encode(parsed.body || '');
    const bodyText = parsed.body !== undefined ? parsed.body : __utf8Decode(rawBytes);
    return {
      status: parsed.status,
      statusText: parsed.statusText,
      ok: parsed.ok,
      headers: {
        get: (k) => parsed.headers[String(k).toLowerCase()] ?? null,
        entries: () => Object.entries(parsed.headers)[Symbol.iterator]()
      },
      text: async () => bodyText,
      json: async () => JSON.parse(bodyText),
      arrayBuffer: async () => rawBytes.slice().buffer,
      bytes: async () => rawBytes.slice()
    };
  };

  // Core Node.js built-in modules
  const pathMod = {
    sep: '/',
    delimiter: ':',
    isAbsolute: (p) => String(p).startsWith('/'),
    normalize: (p) => {
      const s = String(p).replace(/\\/g, '/');
      const abs = s.startsWith('/');
      const parts = [];
      for (const seg of s.split('/')) {
        if (!seg || seg === '.') continue;
        if (seg === '..') { if (parts.length && parts[parts.length - 1] !== '..') parts.pop(); else if (!abs) parts.push('..'); }
        else parts.push(seg);
      }
      return (abs ? '/' : '') + parts.join('/') || (abs ? '/' : '.');
    },
    join: (...args) => pathMod.normalize(args.filter(Boolean).join('/')),
    resolve: (...args) => {
      let cur = host.cwd();
      for (const a of args) {
        if (!a) continue;
        cur = String(a).startsWith('/') ? String(a) : cur + '/' + String(a);
      }
      return pathMod.normalize(cur);
    },
    dirname: (p) => {
      const n = pathMod.normalize(p);
      const idx = n.lastIndexOf('/');
      if (idx < 0) return '.';
      if (idx === 0) return '/';
      return n.slice(0, idx);
    },
    basename: (p, ext) => {
      const n = pathMod.normalize(p).replace(/\/+$/, '');
      const base = n.slice(n.lastIndexOf('/') + 1);
      return (ext && base.endsWith(ext)) ? base.slice(0, -ext.length) : base;
    },
    extname: (p) => {
      const base = pathMod.basename(p);
      const idx = base.lastIndexOf('.');
      return idx > 0 ? base.slice(idx) : '';
    },
    relative: (from, to) => {
      const a = pathMod.resolve(from).split('/').filter(Boolean);
      const b = pathMod.resolve(to).split('/').filter(Boolean);
      let i = 0;
      while (i < a.length && i < b.length && a[i] === b[i]) i++;
      return [...Array(a.length - i).fill('..'), ...b.slice(i)].join('/') || '.';
    },
    parse: (p) => ({
      root: String(p).startsWith('/') ? '/' : '',
      dir: pathMod.dirname(p),
      base: pathMod.basename(p),
      ext: pathMod.extname(p),
      name: pathMod.basename(p, pathMod.extname(p))
    })
  };
  pathMod.posix = pathMod;

  function __extractEncoding(opts) {
    if (typeof opts === 'string') return opts;
    if (opts && typeof opts === 'object' && opts.encoding) return opts.encoding;
    return null;
  }

  // Binary-safe fs module
  const fsMod = {
    existsSync: (p) => host.exists(String(p)),
    readFileSync: (p, opts) => {
      const b64 = host.readFileBase64(String(p));
      const raw = __base64ToBytes(b64);
      const buf = BufferPolyfill.from(raw);
      const enc = __extractEncoding(opts);
      return enc ? buf.toString(enc) : buf;
    },
    writeFileSync: (p, data, opts) => {
      const enc = __extractEncoding(opts) || 'utf8';
      const bytes = __toUint8Array(data, enc);
      host.writeFileBase64(String(p), __bytesToBase64(bytes));
    },
    appendFileSync: (p, data, opts) => {
      const enc = __extractEncoding(opts) || 'utf8';
      const bytes = __toUint8Array(data, enc);
      host.appendFileBase64(String(p), __bytesToBase64(bytes));
    },
    mkdirSync: (p, opts) => { host.mkdir(String(p), Boolean(opts && opts.recursive)); },
    readdirSync: (p) => JSON.parse(host.readdir(String(p))),
    unlinkSync: (p) => { host.unlink(String(p)); },
    rmSync: (p, opts) => { host.rm(String(p), Boolean(opts && opts.recursive)); },
    rmdirSync: (p, opts) => { host.rm(String(p), Boolean(opts && opts.recursive)); },
    copyFileSync: (s, d) => { host.copyFile(String(s), String(d)); },
    renameSync: (s, d) => { host.rename(String(s), String(d)); },
    realpathSync: (p) => host.realpath(String(p)),
    statSync: (p) => {
      const st = JSON.parse(host.statJson(String(p)));
      if (!st.exists) throw new Error('ENOENT: no such file or directory: ' + p);
      return {
        size: st.size,
        mtimeMs: st.mtimeMs,
        mtime: new Date(st.mtimeMs),
        isFile: () => st.isFile,
        isDirectory: () => st.isDirectory,
        isSymbolicLink: () => false
      };
    },
    createReadStream: (p, opts) => {
      const stream = new EventEmitter();
      const enc = __extractEncoding(opts);
      const highWaterMark = (opts && typeof opts === 'object' && opts.highWaterMark) || 65536;
      stream.pipe = (dest) => {
        stream.on('data', (chunk) => dest.write(chunk));
        stream.on('end', () => dest.end());
        stream.on('error', (err) => dest.emit && dest.emit('error', err));
        return dest;
      };
      Promise.resolve().then(() => {
        try {
          const buf = fsMod.readFileSync(p);
          for (let off = 0; off < buf.length; off += highWaterMark) {
            const slice = BufferPolyfill.from(buf.subarray(off, Math.min(off + highWaterMark, buf.length)));
            stream.emit('data', enc ? slice.toString(enc) : slice);
          }
          stream.emit('end');
          stream.emit('close');
        } catch (err) {
          stream.emit('error', err);
        }
      });
      return stream;
    },
    createWriteStream: (p, opts) => {
      const stream = new EventEmitter();
      const chunks = [];
      let ended = false;
      const defaultEnc = __extractEncoding(opts) || 'utf8';
      stream.write = (chunk, encoding, cb) => {
        const enc = typeof encoding === 'string' ? encoding : defaultEnc;
        const done = typeof encoding === 'function' ? encoding : cb;
        chunks.push(__toUint8Array(chunk, enc));
        if (typeof done === 'function') done();
        return true;
      };
      stream.end = (chunk, encoding, cb) => {
        if (ended) return stream;
        ended = true;
        if (typeof chunk === 'function') { cb = chunk; chunk = undefined; }
        else if (typeof encoding === 'function') { cb = encoding; encoding = undefined; }
        if (chunk !== undefined && chunk !== null) {
          chunks.push(__toUint8Array(chunk, encoding || defaultEnc));
        }
        try {
          const merged = BufferPolyfill.concat(chunks);
          fsMod.writeFileSync(p, merged);
          if (typeof cb === 'function') cb();
          stream.emit('finish');
          stream.emit('close');
        } catch (err) {
          stream.emit('error', err);
        }
        return stream;
      };
      return stream;
    },
    promises: {
      readFile: async (p, opts) => fsMod.readFileSync(p, opts),
      writeFile: async (p, data, opts) => fsMod.writeFileSync(p, data, opts),
      appendFile: async (p, data, opts) => fsMod.appendFileSync(p, data, opts),
      mkdir: async (p, opts) => fsMod.mkdirSync(p, opts),
      readdir: async (p) => fsMod.readdirSync(p),
      stat: async (p) => fsMod.statSync(p),
      unlink: async (p) => fsMod.unlinkSync(p),
      rm: async (p, opts) => fsMod.rmSync(p, opts),
      copyFile: async (s, d) => fsMod.copyFileSync(s, d),
      rename: async (s, d) => fsMod.renameSync(s, d)
    }
  };
  fsMod.readFile = (p, opts, cb) => {
    const fn = typeof opts === 'function' ? opts : cb;
    const readOpts = typeof opts === 'function' ? null : opts;
    try { fn && fn(null, fsMod.readFileSync(p, readOpts)); }
    catch (e) { fn && fn(e); }
  };
  fsMod.writeFile = (p, data, opts, cb) => {
    const fn = typeof opts === 'function' ? opts : cb;
    const writeOpts = typeof opts === 'function' ? null : opts;
    try { fsMod.writeFileSync(p, data, writeOpts); fn && fn(null); } catch (e) { fn && fn(e); }
  };

  // Standard HTTP STATUS_CODES (IANA / Node.js)
  const HTTP_STATUS_CODES = {
    100: 'Continue', 101: 'Switching Protocols', 102: 'Processing', 103: 'Early Hints',
    200: 'OK', 201: 'Created', 202: 'Accepted', 203: 'Non-Authoritative Information',
    204: 'No Content', 205: 'Reset Content', 206: 'Partial Content', 207: 'Multi-Status',
    208: 'Already Reported', 226: 'IM Used',
    300: 'Multiple Choices', 301: 'Moved Permanently', 302: 'Found', 303: 'See Other',
    304: 'Not Modified', 305: 'Use Proxy', 307: 'Temporary Redirect', 308: 'Permanent Redirect',
    400: 'Bad Request', 401: 'Unauthorized', 402: 'Payment Required', 403: 'Forbidden',
    404: 'Not Found', 405: 'Method Not Allowed', 406: 'Not Acceptable',
    407: 'Proxy Authentication Required', 408: 'Request Timeout', 409: 'Conflict',
    410: 'Gone', 411: 'Length Required', 412: 'Precondition Failed', 413: 'Payload Too Large',
    414: 'URI Too Long', 415: 'Unsupported Media Type', 416: 'Range Not Satisfiable',
    417: 'Expectation Failed', 418: "I'm a Teapot", 421: 'Misdirected Request',
    422: 'Unprocessable Entity', 423: 'Locked', 424: 'Failed Dependency', 425: 'Too Early',
    426: 'Upgrade Required', 428: 'Precondition Required', 429: 'Too Many Requests',
    431: 'Request Header Fields Too Large', 451: 'Unavailable For Legal Reasons',
    500: 'Internal Server Error', 501: 'Not Implemented', 502: 'Bad Gateway',
    503: 'Service Unavailable', 504: 'Gateway Timeout', 505: 'HTTP Version Not Supported',
    506: 'Variant Also Negotiates', 507: 'Insufficient Storage', 508: 'Loop Detected',
    509: 'Bandwidth Limit Exceeded', 510: 'Not Extended', 511: 'Network Authentication Required'
  };

  // Shared HTTP / HTTPS client request via OkHttp host.httpFetch bridge
  function __clientRequest(defaultProtocol, urlOrOpts, optsOrCb, maybeCb) {
    let opts = {};
    let cb = null;
    if (typeof urlOrOpts === 'string' || urlOrOpts instanceof CodePilotURL) {
      const parsed = urlOrOpts instanceof CodePilotURL ? urlOrOpts : new CodePilotURL(urlOrOpts);
      opts = {
        protocol: parsed.protocol,
        hostname: parsed.hostname,
        port: parsed.port,
        path: parsed.pathname + parsed.search
      };
      if (typeof optsOrCb === 'function') { cb = optsOrCb; }
      else {
        if (optsOrCb && typeof optsOrCb === 'object') Object.assign(opts, optsOrCb);
        if (typeof maybeCb === 'function') cb = maybeCb;
      }
    } else if (urlOrOpts && typeof urlOrOpts === 'object') {
      opts = Object.assign({}, urlOrOpts);
      cb = typeof optsOrCb === 'function' ? optsOrCb : maybeCb;
    }

    const req = new EventEmitter();
    if (typeof cb === 'function') req.on('response', cb);
    const reqHeaders = Object.assign({}, opts.headers || {});
    const bodyChunks = [];
    let aborted = false;
    let ended = false;

    req.setHeader = (k, v) => { reqHeaders[String(k)] = String(v); };
    req.getHeader = (k) => {
      const lk = String(k).toLowerCase();
      for (const key of Object.keys(reqHeaders)) if (key.toLowerCase() === lk) return reqHeaders[key];
      return undefined;
    };
    req.write = (chunk, encoding) => {
      if (chunk !== undefined && chunk !== null) bodyChunks.push(__toUint8Array(chunk, typeof encoding === 'string' ? encoding : 'utf8'));
      return true;
    };
    req.abort = () => { aborted = true; req.emit('abort'); };
    req.destroy = () => { aborted = true; req.emit('close'); };
    req.end = (chunk, encoding, endCb) => {
      if (ended) return req;
      ended = true;
      if (typeof chunk === 'function') { endCb = chunk; chunk = undefined; }
      else if (typeof encoding === 'function') { endCb = encoding; encoding = undefined; }
      if (chunk !== undefined && chunk !== null) bodyChunks.push(__toUint8Array(chunk, encoding || 'utf8'));
      if (typeof endCb === 'function') endCb();
      if (aborted) return req;

      const proto = opts.protocol || defaultProtocol;
      const hostName = opts.hostname || opts.host || 'localhost';
      const portPart = (opts.port && !String(hostName).includes(':')) ? (':' + opts.port) : '';
      const pathPart = opts.path || '/';
      const fullUrl = opts.href || (proto + '//' + hostName + portPart + (pathPart.startsWith('/') ? pathPart : '/' + pathPart));
      const method = String(opts.method || 'GET').toUpperCase();
      const bodyStr = bodyChunks.length > 0 ? BufferPolyfill.concat(bodyChunks).toString('utf8') : null;

      host.httpFetch(fullUrl, method, JSON.stringify(reqHeaders), bodyStr).then((raw) => {
        if (aborted) return;
        const parsed = JSON.parse(raw);
        const bytes = parsed.bodyBase64 !== undefined
          ? BufferPolyfill.from(__base64ToBytes(parsed.bodyBase64))
          : BufferPolyfill.from(parsed.body || '', 'utf8');
        let encodingMode = null;
        const res = Object.assign(new EventEmitter(), {
          statusCode: parsed.status,
          statusMessage: parsed.statusText || HTTP_STATUS_CODES[parsed.status] || '',
          headers: parsed.headers || {},
          httpVersion: '1.1',
          setEncoding: (enc) => { encodingMode = enc; return res; },
          resume: () => res
        });
        req.emit('response', res);
        Promise.resolve().then(() => {
          if (bytes.length > 0) {
            res.emit('data', encodingMode ? bytes.toString(encodingMode) : bytes);
          }
          res.emit('end');
          res.emit('close');
        });
      }).catch((err) => {
        if (!aborted) req.emit('error', err instanceof Error ? err : new Error(String(err)));
      });
      return req;
    };
    return req;
  }

  // Real loopback HTTP server bridged to Kotlin ServerSocket with async res.end() support
  let __serverSeq = 1;
  const __httpServers = {};
  globalThis.__cpDispatchHttpRequest = (serverId, reqId, reqJson) => {
    const srv = __httpServers[serverId];
    if (!srv) {
      host.finishHttpResponse(reqId, JSON.stringify({
        status: 404,
        statusMessage: 'Not Found',
        headers: { 'content-type': 'text/plain; charset=utf-8' },
        bodyBase64: __bytesToBase64(__utf8Encode('Server stopped'))
      }));
      return;
    }
    const rawReq = JSON.parse(reqJson);
    const req = Object.assign(new EventEmitter(), {
      method: rawReq.method,
      url: rawReq.url,
      headers: rawReq.headers || {},
      body: rawReq.body || '',
      httpVersion: '1.1'
    });
    let statusCode = 200;
    let statusMessage = '';
    const outHeaders = {};
    const chunks = [];
    let finished = false;

    const finalize = () => {
      if (finished) return;
      finished = true;
      res.headersSent = true;
      res.writableEnded = true;
      const merged = BufferPolyfill.concat(chunks);
      const finalStatus = Number(res.statusCode || statusCode) || 200;
      const finalMsg = res.statusMessage || statusMessage || HTTP_STATUS_CODES[finalStatus] || 'OK';
      host.finishHttpResponse(reqId, JSON.stringify({
        status: finalStatus,
        statusMessage: finalMsg,
        headers: outHeaders,
        bodyBase64: __bytesToBase64(merged)
      }));
      res.emit('finish');
    };

    const res = Object.assign(new EventEmitter(), {
      statusCode: 200,
      statusMessage: '',
      headersSent: false,
      writableEnded: false,
      setHeader: (k, v) => { outHeaders[String(k).toLowerCase()] = Array.isArray(v) ? v.join(', ') : String(v); },
      getHeader: (k) => outHeaders[String(k).toLowerCase()],
      hasHeader: (k) => Object.prototype.hasOwnProperty.call(outHeaders, String(k).toLowerCase()),
      removeHeader: (k) => { delete outHeaders[String(k).toLowerCase()]; },
      getHeaders: () => Object.assign({}, outHeaders),
      writeHead: (code, msgOrHeaders, maybeHeaders) => {
        statusCode = Number(code) || 200;
        res.statusCode = statusCode;
        let hdrs = maybeHeaders;
        if (typeof msgOrHeaders === 'string') {
          statusMessage = msgOrHeaders;
          res.statusMessage = msgOrHeaders;
        } else if (msgOrHeaders && typeof msgOrHeaders === 'object') {
          hdrs = msgOrHeaders;
        }
        if (hdrs && typeof hdrs === 'object') {
          for (const k of Object.keys(hdrs)) res.setHeader(k, hdrs[k]);
        }
        res.headersSent = true;
        return res;
      },
      write: (chunk, encoding, cb) => {
        if (finished) return false;
        const enc = typeof encoding === 'string' ? encoding : 'utf8';
        const done = typeof encoding === 'function' ? encoding : cb;
        if (chunk !== undefined && chunk !== null) {
          chunks.push(__toUint8Array(chunk, enc));
        }
        res.headersSent = true;
        if (typeof done === 'function') done();
        return true;
      },
      end: (chunk, encoding, cb) => {
        if (finished) return res;
        if (typeof chunk === 'function') { cb = chunk; chunk = undefined; }
        else if (typeof encoding === 'function') { cb = encoding; encoding = undefined; }
        if (chunk !== undefined && chunk !== null) {
          chunks.push(__toUint8Array(chunk, typeof encoding === 'string' ? encoding : 'utf8'));
        }
        finalize();
        if (typeof cb === 'function') cb();
        return res;
      }
    });

    try {
      const ret = typeof srv.handler === 'function' ? srv.handler(req, res) : null;
      if (ret && typeof ret.catch === 'function') {
        ret.catch((err) => {
          if (!finished) {
            res.statusCode = 500;
            res.setHeader('content-type', 'text/plain; charset=utf-8');
            chunks.length = 0;
            chunks.push(__utf8Encode('Internal Server Error: ' + (err && err.message ? err.message : String(err))));
            finalize();
          }
        });
      }
      Promise.resolve().then(() => {
        if (rawReq.body) {
          req.emit('data', BufferPolyfill.from(rawReq.body, 'utf8'));
        }
        req.emit('end');
      });
    } catch (err) {
      if (!finished) {
        res.statusCode = 500;
        res.setHeader('content-type', 'text/plain; charset=utf-8');
        chunks.length = 0;
        chunks.push(__utf8Encode('Internal Server Error: ' + (err && err.message ? err.message : String(err))));
        finalize();
      }
    }
  };

  const httpMod = {
    createServer: (handler) => {
      const id = __serverSeq++;
      const srv = Object.assign(new EventEmitter(), {
        _port: 0,
        address: () => ({ address: '127.0.0.1', port: srv._port, family: 'IPv4' }),
        listen: (port, hostOrCb, maybeCb) => {
          const cb = typeof hostOrCb === 'function' ? hostOrCb : maybeCb;
          __httpServers[id] = { handler };
          srv._port = host.startHttpServer(id, Number(port) || 0);
          if (typeof cb === 'function') cb();
          srv.emit('listening');
          return srv;
        },
        close: (cb) => {
          host.stopHttpServer(id);
          delete __httpServers[id];
          if (typeof cb === 'function') cb();
          srv.emit('close');
          return srv;
        }
      });
      return srv;
    },
    request: (urlOrOpts, optsOrCb, maybeCb) => __clientRequest('http:', urlOrOpts, optsOrCb, maybeCb),
    get: (urlOrOpts, optsOrCb, maybeCb) => {
      const req = __clientRequest('http:', urlOrOpts, optsOrCb, maybeCb);
      req.end();
      return req;
    },
    STATUS_CODES: HTTP_STATUS_CODES,
    METHODS: ['DELETE', 'GET', 'HEAD', 'OPTIONS', 'PATCH', 'POST', 'PUT']
  };

  const httpsMod = {
    request: (urlOrOpts, optsOrCb, maybeCb) => __clientRequest('https:', urlOrOpts, optsOrCb, maybeCb),
    get: (urlOrOpts, optsOrCb, maybeCb) => {
      const req = __clientRequest('https:', urlOrOpts, optsOrCb, maybeCb);
      req.end();
      return req;
    },
    Agent: class HttpsAgent {},
    globalAgent: {},
    createServer: () => {
      throw new Error("https.createServer (TLS server) is not supported in CodePilot's embedded Node. Use http.createServer on 127.0.0.1 for local preview.");
    }
  };

  const osMod = {
    EOL: '\n',
    platform: () => 'linux',
    arch: () => 'arm64',
    type: () => 'Linux',
    homedir: () => __env.HOME || host.cwd(),
    tmpdir: () => (__env.HOME || host.cwd()) + '/tmp',
    cpus: () => [{ model: 'Android ARM64' }]
  };

  // Binary-safe crypto module: createHash, createHmac, randomBytes, randomUUID
  const cryptoMod = {
    randomUUID: () => host.randomUUID(),
    randomBytes: (n, cb) => {
      const count = Number(n);
      if (!Number.isFinite(count) || count < 0) {
        const err = new RangeError('The value of "size" is out of range. Received ' + n);
        if (typeof cb === 'function') { cb(err); return; }
        throw err;
      }
      const bytes = count === 0 ? new Uint8Array(0) : __base64ToBytes(host.randomBytesBase64(Math.floor(count)));
      const buf = BufferPolyfill.from(bytes);
      if (typeof cb === 'function') { Promise.resolve().then(() => cb(null, buf)); return; }
      return buf;
    },
    createHash: (algo) => {
      const chunks = [];
      return {
        update(data, inputEncoding) {
          chunks.push(__toUint8Array(data, inputEncoding || 'utf8'));
          return this;
        },
        digest(enc) {
          const merged = BufferPolyfill.concat(chunks);
          const digestB64 = host.hashBase64(String(algo || 'sha256'), __bytesToBase64(merged));
          const rawBuf = BufferPolyfill.from(__base64ToBytes(digestB64));
          if (!enc || enc === 'buffer') return rawBuf;
          return rawBuf.toString(enc);
        }
      };
    },
    createHmac: (algo, key) => {
      const keyBytes = __toUint8Array(key, 'utf8');
      const chunks = [];
      return {
        update(data, inputEncoding) {
          chunks.push(__toUint8Array(data, inputEncoding || 'utf8'));
          return this;
        },
        digest(enc) {
          const merged = BufferPolyfill.concat(chunks);
          const macB64 = host.hmacBase64(String(algo || 'sha256'), __bytesToBase64(keyBytes), __bytesToBase64(merged));
          const rawBuf = BufferPolyfill.from(__base64ToBytes(macB64));
          if (!enc || enc === 'buffer') return rawBuf;
          return rawBuf.toString(enc);
        }
      };
    }
  };

  const qsMod = {
    parse: (str) => {
      const res = {};
      const sp = new CodePilotURLSearchParams(str);
      for (const [k, v] of sp.entries()) {
        if (Object.prototype.hasOwnProperty.call(res, k)) {
          res[k] = Array.isArray(res[k]) ? [...res[k], v] : [res[k], v];
        } else {
          res[k] = v;
        }
      }
      return res;
    },
    stringify: (obj) => new CodePilotURLSearchParams(obj || {}).toString()
  };

  const utilMod = {
    format: (...args) => args.map(__fmt).join(' '),
    inspect: (v) => __fmt(v),
    promisify: (fn) => (...args) => new Promise((res, rej) => fn(...args, (e, v) => e ? rej(e) : res(v))),
    TextEncoder: globalThis.TextEncoder,
    TextDecoder: globalThis.TextDecoder
  };

  const assertMod = Object.assign(
    (cond, msg) => { if (!cond) throw new Error(msg || 'AssertionError'); },
    {
      ok: (cond, msg) => { if (!cond) throw new Error(msg || 'AssertionError'); },
      strictEqual: (a, b, msg) => { if (a !== b) throw new Error(msg || ('Expected ' + a + ' === ' + b)); },
      notStrictEqual: (a, b, msg) => { if (a === b) throw new Error(msg || ('Expected ' + a + ' !== ' + b)); },
      deepStrictEqual: (a, b, msg) => { if (JSON.stringify(a) !== JSON.stringify(b)) throw new Error(msg || 'DeepStrictEqual failed'); }
    }
  );

  // Honest stubs for unsupported Node.js native modules
  const UNSUPPORTED_BUILTINS = new Set(['child_process', 'net', 'zlib', 'worker_threads']);

  const builtins = {
    fs: fsMod, 'fs/promises': fsMod.promises,
    path: pathMod, 'path/posix': pathMod,
    os: osMod,
    http: httpMod,
    https: httpsMod,
    crypto: cryptoMod,
    events: Object.assign(EventEmitter, { EventEmitter }),
    url: urlMod,
    querystring: qsMod,
    util: utilMod,
    assert: assertMod,
    buffer: { Buffer: BufferPolyfill },
    process: globalThis.process,
    stream: { EventEmitter, Readable: EventEmitter, Writable: EventEmitter, Transform: EventEmitter }
  };

  // CommonJS require() resolver supporting local files, package.json "exports" + "main", and node_modules
  const __moduleCache = {};

  function __resolveExportTarget(target) {
    if (typeof target === 'string') return target;
    if (Array.isArray(target)) {
      for (const item of target) {
        const hit = __resolveExportTarget(item);
        if (hit) return hit;
      }
      return null;
    }
    if (target && typeof target === 'object') {
      for (const cond of ['require', 'node', 'default']) {
        if (Object.prototype.hasOwnProperty.call(target, cond)) {
          const hit = __resolveExportTarget(target[cond]);
          if (hit) return hit;
        }
      }
    }
    return null;
  }

  function __resolvePackageExports(pkgDir, exportsField, subpath) {
    if (!exportsField) return null;
    const key = subpath || '.';
    if (typeof exportsField === 'string') {
      if (key !== '.') return null;
      return __tryFile(pathMod.resolve(pkgDir, exportsField));
    }
    if (exportsField && typeof exportsField === 'object') {
      const keys = Object.keys(exportsField);
      const isSubpathMap = keys.some(k => k === '.' || k.startsWith('./'));
      if (!isSubpathMap) {
        if (key !== '.') return null;
        const target = __resolveExportTarget(exportsField);
        return target ? __tryFile(pathMod.resolve(pkgDir, target)) : null;
      }
      if (Object.prototype.hasOwnProperty.call(exportsField, key)) {
        const target = __resolveExportTarget(exportsField[key]);
        return target ? __tryFile(pathMod.resolve(pkgDir, target)) : null;
      }
      // Wildcard subpath match (e.g. "./*": "./src/*.js")
      for (const pattern of keys) {
        const starIdx = pattern.indexOf('*');
        if (starIdx < 0) continue;
        const prefix = pattern.slice(0, starIdx);
        const suffix = pattern.slice(starIdx + 1);
        if (key.startsWith(prefix) && key.endsWith(suffix) && key.length >= prefix.length + suffix.length) {
          const matched = key.slice(prefix.length, key.length - suffix.length);
          const rawTarget = __resolveExportTarget(exportsField[pattern]);
          if (rawTarget) {
            const expanded = rawTarget.replace(/\*/g, matched);
            const hit = __tryFile(pathMod.resolve(pkgDir, expanded));
            if (hit) return hit;
          }
        }
      }
    }
    return null;
  }

  function __tryFile(p) {
    if (host.isFile(p)) return p;
    for (const ext of ['.js', '.cjs', '.json']) {
      if (host.isFile(p + ext)) return p + ext;
    }
    if (host.isDir(p)) {
      const pkg = p + '/package.json';
      if (host.isFile(pkg)) {
        try {
          const parsed = JSON.parse(host.readFile(pkg));
          if (parsed.exports) {
            const expHit = __resolvePackageExports(p, parsed.exports, '.');
            if (expHit) return expHit;
          }
          if (parsed.main) {
            const m = __tryFile(pathMod.resolve(p, parsed.main));
            if (m) return m;
          }
        } catch (err) {
          if (typeof console !== 'undefined' && console.warn) {
            console.warn('[CodePilot Node] Failed to parse package.json at ' + pkg + ': ' + (err && err.message ? err.message : String(err)));
          }
        }
      }
      for (const idx of ['index.js', 'index.cjs', 'index.json']) {
        if (host.isFile(p + '/' + idx)) return p + '/' + idx;
      }
    }
    return null;
  }

  function __splitPackageSpecifier(spec) {
    if (spec.startsWith('@')) {
      const parts = spec.split('/');
      if (parts.length < 2) return { pkgName: spec, subpath: '.' };
      const pkgName = parts[0] + '/' + parts[1];
      const rest = parts.slice(2).join('/');
      return { pkgName, subpath: rest ? ('./' + rest) : '.' };
    }
    const slash = spec.indexOf('/');
    if (slash < 0) return { pkgName: spec, subpath: '.' };
    return { pkgName: spec.slice(0, slash), subpath: './' + spec.slice(slash + 1) };
  }

  function __resolveModule(id, fromDir) {
    const clean = String(id).replace(/^node:/, '');
    if (UNSUPPORTED_BUILTINS.has(clean)) {
      throw new Error(clean + " is not supported in CodePilot's embedded Node");
    }
    if (Object.prototype.hasOwnProperty.call(builtins, clean)) return { builtin: clean };
    if (clean.startsWith('./') || clean.startsWith('../') || clean.startsWith('/')) {
      const hit = __tryFile(pathMod.resolve(fromDir, clean));
      if (hit) return { file: hit };
      throw new Error("Cannot find module '" + id + "' from '" + fromDir + "'");
    }
    const { pkgName, subpath } = __splitPackageSpecifier(clean);
    let dir = fromDir;
    while (true) {
      const pkgDir = pathMod.join(dir, 'node_modules', pkgName);
      const pkgJsonPath = pkgDir + '/package.json';
      if (host.isFile(pkgJsonPath)) {
        try {
          const parsed = JSON.parse(host.readFile(pkgJsonPath));
          if (parsed.exports) {
            const expHit = __resolvePackageExports(pkgDir, parsed.exports, subpath);
            if (expHit) return { file: expHit };
          }
        } catch (err) {
          if (typeof console !== 'undefined' && console.warn) {
            console.warn('[CodePilot Node] Failed to resolve exports in ' + pkgJsonPath + ': ' + (err && err.message ? err.message : String(err)));
          }
        }
      }
      const hit = __tryFile(pathMod.join(dir, 'node_modules', clean));
      if (hit) return { file: hit };
      const parent = pathMod.dirname(dir);
      if (parent === dir) break;
      dir = parent;
    }
    throw new Error("Cannot find module '" + id + "' (try `npm install " + pkgName + "`)");
  }

  function __makeRequire(fromDir) {
    const req = (id) => {
      const resolved = __resolveModule(id, fromDir);
      if (resolved.builtin) return builtins[resolved.builtin];
      const file = resolved.file;
      if (__moduleCache[file]) return __moduleCache[file].exports;
      const mod = { exports: {}, filename: file, id: file, loaded: false };
      __moduleCache[file] = mod;
      if (file.endsWith('.json')) {
        mod.exports = JSON.parse(host.readFile(file));
        mod.loaded = true;
        return mod.exports;
      }
      let src = host.readFile(file);
      if (src.startsWith('#!')) src = src.slice(src.indexOf('\n') + 1);
      const dir = pathMod.dirname(file);
      const localReq = __makeRequire(dir);
      const fn = new Function('exports', 'require', 'module', '__filename', '__dirname', src);
      fn(mod.exports, localReq, mod, file, dir);
      mod.loaded = true;
      return mod.exports;
    };
    req.resolve = (id) => {
      const r = __resolveModule(id, fromDir);
      return r.builtin || r.file;
    };
    req.cache = __moduleCache;
    return req;
  }

  globalThis.require = __makeRequire(host.cwd());
  globalThis.__cpRunMain = (absFile) => {
    const dir = pathMod.dirname(absFile);
    const localReq = __makeRequire(dir);
    let src = host.readFile(absFile);
    if (src.startsWith('#!')) src = src.slice(src.indexOf('\n') + 1);
    const mod = { exports: {}, filename: absFile, id: '.', loaded: false };
    const fn = new Function('exports', 'require', 'module', '__filename', '__dirname', src);
    fn(mod.exports, localReq, mod, absFile, dir);
    mod.loaded = true;
  };
})();
""".trimIndent()
}
