package com.example.runtime

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

class NodeShimVerificationTest {

    @Test
    fun base64AndCryptoHostPrimitives_areBinarySafeAcrossAll256Bytes() {
        val allBytes = ByteArray(256) { it.toByte() }
        val encoded = NpmPackageManager.encodeBase64(allBytes)
        val decoded = NodeJsRuntimeEngine.decodeBase64(encoded)
        assertArrayEquals("All 256 byte values must roundtrip cleanly through Base64", allBytes, decoded)

        // Verify SHA-256 and HMAC-SHA256 match standard RFC vectors
        val shaHello = MessageDigest.getInstance("SHA-256")
            .digest("hello".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        assertEquals("2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824", shaHello)

        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec("secret".toByteArray(Charsets.UTF_8), "HmacSHA256"))
        val hmacHex = mac.doFinal("message".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        assertEquals("8b5f48702995c1598c573db1e21866a9b825d4a794d169d7060a03605796360b", hmacHex)
    }

    @Test
    fun nodeBootstrapShim_verifiesAllSevenFixesInIsolatedSandbox() {
        val projectDir = Files.createTempDirectory("codepilot_node_shim_test_").toFile()
        try {
            // 1. Real 1x1 PNG binary fixture containing non-UTF8 bytes (0x89, 0x00, 0xFF, 0xFE, 0x80)
            val pngBytes = byteArrayOf(
                0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
                0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
                0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01,
                0x08, 0x06, 0x00, 0x00, 0x00, 0x1F, 0x15, 0xC4.toByte(),
                0x89.toByte(), 0x00, 0x00, 0x00, 0x0A, 0x49, 0x44, 0x41,
                0x54, 0x78, 0x9C.toByte(), 0x63, 0x00, 0x01, 0x00, 0x00,
                0x05, 0x00, 0x01, 0x0D, 0x0A, 0x2D, 0xB4.toByte(), 0x00,
                0x00, 0x00, 0x00, 0x49, 0x45, 0x4E, 0x44, 0xAE.toByte(),
                0x42, 0x60, 0x82.toByte(), 0xFF.toByte(), 0xFE.toByte(), 0x80.toByte()
            )
            File(projectDir, "sample.png").writeBytes(pngBytes)

            // 2. node_modules fixtures for package.json "exports" (string, conditional, subpath, wildcard) & "main"
            val pkgStrDir = File(projectDir, "node_modules/pkg-exports-str").apply { mkdirs() }
            File(pkgStrDir, "package.json").writeText("""{"name":"pkg-exports-str","exports":"./dist/entry.js"}""")
            File(pkgStrDir, "dist").mkdirs()
            File(pkgStrDir, "dist/entry.js").writeText("""module.exports = { kind: 'string-export' };""")

            val pkgCondDir = File(projectDir, "node_modules/pkg-exports-cond").apply { mkdirs() }
            File(pkgCondDir, "package.json").writeText(
                """
                {
                  "name": "pkg-exports-cond",
                  "main": "./wrong-main.js",
                  "exports": {
                    ".": { "require": "./cjs/index.js", "default": "./esm/index.js" },
                    "./helper": { "default": "./cjs/helper.js" }
                  }
                }
                """.trimIndent()
            )
            File(pkgCondDir, "cjs").mkdirs()
            File(pkgCondDir, "cjs/index.js").writeText("""module.exports = { kind: 'cond-require' };""")
            File(pkgCondDir, "cjs/helper.js").writeText("""module.exports = { add: (a, b) => a + b };""")
            File(pkgCondDir, "wrong-main.js").writeText("""module.exports = { kind: 'wrong-main' };""")

            val pkgMainDir = File(projectDir, "node_modules/pkg-main-only").apply { mkdirs() }
            File(pkgMainDir, "package.json").writeText("""{"name":"pkg-main-only","main":"./lib/m.js"}""")
            File(pkgMainDir, "lib").mkdirs()
            File(pkgMainDir, "lib/m.js").writeText("""module.exports = { kind: 'main-fallback' };""")

            // 3. Test script project verifying all 7 fixes against our exact NodeJsBootstrapShim
            val testScript = File(projectDir, "verify_shim.js")
            testScript.writeText(
                """
                const assert = require('assert');
                const fs = require('fs');
                const crypto = require('crypto');
                const http = require('http');
                const https = require('https');
                const urlMod = require('url');

                const results = [];
                function record(name, fn) {
                  try {
                    fn();
                    results.push('PASS: ' + name);
                  } catch (err) {
                    results.push('FAIL: ' + name + ' -> ' + (err && err.message ? err.message : String(err)));
                  }
                }

                // 1. fs binary-safe PNG roundtrip (Buffer & Uint8Array)
                record('1_fs_binary_png_roundtrip', () => {
                  const orig = fs.readFileSync('sample.png');
                  assert.ok(Buffer.isBuffer(orig), 'readFileSync without encoding must return Buffer');
                  assert.strictEqual(orig.length, ${pngBytes.size}, 'PNG length mismatch');
                  assert.strictEqual(orig[0], 0x89, 'PNG magic byte 0 corrupted');
                  assert.strictEqual(orig[orig.length - 3], 0xff, '0xFF byte corrupted');
                  assert.strictEqual(orig[orig.length - 2], 0xfe, '0xFE byte corrupted');
                  assert.strictEqual(orig[orig.length - 1], 0x80, '0x80 byte corrupted');

                  fs.writeFileSync('out_buf.png', orig);
                  const copyBuf = fs.readFileSync('out_buf.png');
                  assert.ok(orig.equals(copyBuf), 'Buffer writeFileSync roundtrip mismatch');

                  const u8 = new Uint8Array(orig);
                  fs.writeFileSync('out_u8.png', u8);
                  const copyU8 = fs.readFileSync('out_u8.png');
                  assert.ok(orig.equals(copyU8), 'Uint8Array writeFileSync roundtrip mismatch');
                });

                // 2. crypto createHash (string + multi-update binary Buffer), createHmac, randomBytes
                record('2_crypto_hash_hmac_randomBytes', () => {
                  const hHello = crypto.createHash('sha256').update('hello').digest('hex');
                  assert.strictEqual(hHello, '2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824');

                  const png = fs.readFileSync('sample.png');
                  const whole = crypto.createHash('sha256').update(png).digest('hex');
                  const split = crypto.createHash('sha256')
                    .update(png.subarray(0, 17))
                    .update(png.subarray(17, 41))
                    .update(png.subarray(41))
                    .digest('hex');
                  assert.strictEqual(split, whole, 'Multi-update binary SHA-256 mismatch');
                  const rawDigest = crypto.createHash('sha256').update('hello').digest();
                  assert.ok(Buffer.isBuffer(rawDigest) && rawDigest.length === 32, 'digest() without encoding must return 32-byte Buffer');

                  const mac = crypto.createHmac('sha256', 'secret').update('message').digest('hex');
                  assert.strictEqual(mac, '8b5f48702995c1598c573db1e21866a9b825d4a794d169d7060a03605796360b');

                  const r1 = crypto.randomBytes(32);
                  const r2 = crypto.randomBytes(32);
                  assert.ok(Buffer.isBuffer(r1), 'randomBytes must return Buffer');
                  assert.strictEqual(r1.length, 32, 'randomBytes(32) must have length 32');
                  assert.ok(!r1.equals(r2), 'two randomBytes(32) calls must not collide');
                  const uniqueBytes = new Set(Array.from(r1));
                  assert.ok(uniqueBytes.size >= 16, 'randomBytes(32) entropy too low: ' + uniqueBytes.size);
                });

                // 3. https separated from http server + client methods present
                record('3_https_not_http_alias', () => {
                  assert.notStrictEqual(https, http, 'https must not be an alias of http');
                  assert.strictEqual(typeof https.get, 'function');
                  assert.strictEqual(typeof https.request, 'function');
                  assert.strictEqual(typeof http.get, 'function');
                  assert.strictEqual(typeof http.request, 'function');
                  let threw = false;
                  try { https.createServer(); } catch (e) {
                    threw = String(e.message).includes("not supported in CodePilot's embedded Node");
                  }
                  assert.ok(threw, 'https.createServer should throw clear unsupported message');
                });

                // 4. URL & URLSearchParams + url.parse + relative bases
                record('4_url_and_searchParams', () => {
                  const u = new URL('/api/v1/items?a=1&tag=one', 'https://example.com:8443/base/page.html');
                  assert.strictEqual(u.protocol, 'https:');
                  assert.strictEqual(u.hostname, 'example.com');
                  assert.strictEqual(u.port, '8443');
                  assert.strictEqual(u.pathname, '/api/v1/items');
                  assert.strictEqual(u.searchParams.get('a'), '1');
                  assert.strictEqual(u.searchParams.has('tag'), true);
                  u.searchParams.set('a', '2');
                  u.searchParams.append('tag', 'two');
                  assert.strictEqual(u.searchParams.toString(), 'a=2&tag=one&tag=two');
                  assert.strictEqual(u.search, '?a=2&tag=one&tag=two');
                  assert.strictEqual(u.href, 'https://example.com:8443/api/v1/items?a=2&tag=one&tag=two');

                  const rel = new URL('../sibling?q=hello+world', 'https://example.com/a/b/c');
                  assert.strictEqual(rel.href, 'https://example.com/a/sibling?q=hello+world');
                  assert.strictEqual(rel.searchParams.get('q'), 'hello world');

                  const emptyRel = new URL('', 'https://example.com/p?x=1');
                  assert.strictEqual(emptyRel.href, 'https://example.com/p?x=1');

                  const parsed = urlMod.parse('https://example.com/search?k=v&k=v2#top', true);
                  assert.strictEqual(parsed.pathname, '/search');
                  assert.deepStrictEqual(parsed.query, { k: ['v', 'v2'] });
                });

                // 6. package.json exports & main resolution
                record('6_package_json_exports', () => {
                  assert.strictEqual(require('pkg-exports-str').kind, 'string-export');
                  assert.strictEqual(require('pkg-exports-cond').kind, 'cond-require');
                  assert.strictEqual(require('pkg-exports-cond/helper').add(2, 3), 5);
                  assert.strictEqual(require('pkg-main-only').kind, 'main-fallback');
                });

                // 7. Honest unsupported module stubs
                record('7_unsupported_module_stubs', () => {
                  for (const modName of ['child_process', 'net', 'zlib', 'worker_threads']) {
                    let msg = '';
                    try { require(modName); } catch (e) { msg = String(e.message || e); }
                    assert.strictEqual(
                      msg,
                      modName + " is not supported in CodePilot's embedded Node",
                      'Unexpected message for ' + modName + ': ' + msg
                    );
                  }
                });

                // 1b (streams) & 5 (async res.end + multiple res.write + STATUS_CODES + http.get)
                (async () => {
                  try {
                    await new Promise((resolve, reject) => {
                      const rs = fs.createReadStream('sample.png', { highWaterMark: 16 });
                      const ws = fs.createWriteStream('out_stream.png');
                      ws.on('finish', resolve);
                      ws.on('error', reject);
                      rs.on('error', reject);
                      rs.pipe(ws);
                    });
                    const orig = fs.readFileSync('sample.png');
                    const streamed = fs.readFileSync('out_stream.png');
                    assert.ok(orig.equals(streamed), 'Stream binary PNG copy mismatch');
                    results.push('PASS: 1b_fs_streams_binary_copy');
                  } catch (err) {
                    results.push('FAIL: 1b_fs_streams_binary_copy -> ' + err.message);
                  }

                  try {
                    for (const code of [100, 200, 201, 204, 301, 302, 304, 400, 401, 403, 404, 418, 429, 500, 502, 503, 504]) {
                      assert.ok(typeof http.STATUS_CODES[code] === 'string' && http.STATUS_CODES[code].length > 0, 'Missing STATUS_CODES[' + code + ']');
                    }

                    const srv = http.createServer(async (req, res) => {
                      await new Promise(r => setTimeout(r, 25));
                      res.writeHead(201, { 'Content-Type': 'text/plain; charset=utf-8', 'X-Custom': 'async-ok' });
                      res.write('chunk1-');
                      await new Promise(r => setTimeout(r, 15));
                      res.write(Buffer.from('chunk2-'));
                      res.end('chunk3:' + req.url);
                    });

                    await new Promise((resolve, reject) => {
                      srv.listen(0, () => {
                        const port = srv.address().port;
                        http.get('http://127.0.0.1:' + port + '/async-test?ok=1', (res) => {
                          const bufs = [];
                          res.on('data', (d) => bufs.push(Buffer.isBuffer(d) ? d : Buffer.from(d)));
                          res.on('end', () => {
                            try {
                              const body = Buffer.concat(bufs).toString('utf8');
                              assert.strictEqual(res.statusCode, 201);
                              assert.strictEqual(res.headers['x-custom'], 'async-ok');
                              assert.strictEqual(body, 'chunk1-chunk2-chunk3:/async-test?ok=1');
                              srv.close();
                              resolve();
                            } catch (e) {
                              srv.close();
                              reject(e);
                            }
                          });
                        }).on('error', (e) => {
                          srv.close();
                          reject(e);
                        });
                      });
                    });
                    results.push('PASS: 5_http_async_res_end_and_client_get');
                  } catch (err) {
                    results.push('FAIL: 5_http_async_res_end_and_client_get -> ' + (err && err.message ? err.message : String(err)));
                  }

                  for (const line of results) console.log(line);
                  const failed = results.filter(r => r.startsWith('FAIL:'));
                  if (failed.length > 0) process.exit(1);
                })();
                """.trimIndent()
            )

            // 4. Emit the EXACT JS generated by NodeJsBootstrapShim.build(...)
            val shimFile = File(projectDir, "__shim_generated.js")
            val argvJson = """["node",${NodeJsBootstrapShim.jsQuote(testScript.canonicalPath)}]"""
            val envJson = """{"NODE_ENV":"test"}"""
            shimFile.writeText(NodeJsBootstrapShim.build(argvJson, envJson, NodeJsRuntimeEngine.NODE_COMPAT_VERSION))

            // 5. Run the exact shim in an isolated vm.Context with ONLY the exact __cp Kotlin bridge API
            val harnessFile = File(projectDir, "__run_in_sandbox.js")
            harnessFile.writeText(
                """
                const vm = require('vm');
                const hostFs = require('fs');
                const hostPath = require('path');
                const hostCrypto = require('crypto');
                const hostHttp = require('http');

                const projectDir = process.argv[2];
                const shimPath = process.argv[3];
                const mainScript = process.argv[4];
                let cwd = hostFs.realpathSync(projectDir);
                const resolveP = (p) => hostPath.isAbsolute(p) ? p : hostPath.resolve(cwd, p);

                const activeServers = new Map();
                const pendingHttp = new Map();
                let reqSeq = 1;
                let exitCode = 0;

                const sandbox = {};
                sandbox.globalThis = sandbox;
                // Deliberately supply a broken minimal URL to verify shim ALWAYS overrides it
                sandbox.URL = function BrokenMinimalURL() {};

                sandbox.__cp = {
                  out: (s) => process.stdout.write(String(s) + '\n'),
                  err: (s) => process.stderr.write(String(s) + '\n'),
                  exit: (code) => { exitCode = Number(code) || 0; process.exitCode = exitCode; },
                  cwd: () => cwd,
                  chdir: (d) => { cwd = hostFs.realpathSync(resolveP(d)); return cwd; },
                  exists: (p) => hostFs.existsSync(resolveP(p)),
                  isDir: (p) => { try { return hostFs.statSync(resolveP(p)).isDirectory(); } catch { return false; } },
                  isFile: (p) => { try { return hostFs.statSync(resolveP(p)).isFile(); } catch { return false; } },
                  statJson: (p) => {
                    const fp = resolveP(p);
                    if (!hostFs.existsSync(fp)) return JSON.stringify({ exists: false });
                    const st = hostFs.statSync(fp);
                    return JSON.stringify({ exists: true, isFile: st.isFile(), isDirectory: st.isDirectory(), size: st.size, mtimeMs: st.mtimeMs });
                  },
                  readFile: (p) => hostFs.readFileSync(resolveP(p), 'utf8'),
                  readFileBase64: (p) => hostFs.readFileSync(resolveP(p)).toString('base64'),
                  writeFile: (p, d) => { hostFs.mkdirSync(hostPath.dirname(resolveP(p)), { recursive: true }); hostFs.writeFileSync(resolveP(p), String(d), 'utf8'); return true; },
                  writeFileBase64: (p, b64) => { hostFs.mkdirSync(hostPath.dirname(resolveP(p)), { recursive: true }); hostFs.writeFileSync(resolveP(p), Buffer.from(b64, 'base64')); return true; },
                  appendFile: (p, d) => { hostFs.mkdirSync(hostPath.dirname(resolveP(p)), { recursive: true }); hostFs.appendFileSync(resolveP(p), String(d), 'utf8'); return true; },
                  appendFileBase64: (p, b64) => { hostFs.mkdirSync(hostPath.dirname(resolveP(p)), { recursive: true }); hostFs.appendFileSync(resolveP(p), Buffer.from(b64, 'base64')); return true; },
                  mkdir: (p, rec) => { hostFs.mkdirSync(resolveP(p), { recursive: Boolean(rec) }); return true; },
                  readdir: (p) => JSON.stringify(hostFs.readdirSync(resolveP(p)).sort()),
                  unlink: (p) => { const fp = resolveP(p); if (hostFs.existsSync(fp)) { hostFs.unlinkSync(fp); return true; } return false; },
                  rm: (p, rec) => { hostFs.rmSync(resolveP(p), { recursive: Boolean(rec), force: true }); return true; },
                  copyFile: (s, d) => { hostFs.mkdirSync(hostPath.dirname(resolveP(d)), { recursive: true }); hostFs.copyFileSync(resolveP(s), resolveP(d)); return true; },
                  rename: (s, d) => { hostFs.mkdirSync(hostPath.dirname(resolveP(d)), { recursive: true }); hostFs.renameSync(resolveP(s), resolveP(d)); return true; },
                  realpath: (p) => hostFs.realpathSync(resolveP(p)),
                  hashBase64: (algo, b64) => hostCrypto.createHash(algo.toLowerCase().replace('-', '')).update(Buffer.from(b64, 'base64')).digest('base64'),
                  hmacBase64: (algo, keyB64, dataB64) => hostCrypto.createHmac(algo.toLowerCase().replace('-', ''), Buffer.from(keyB64, 'base64')).update(Buffer.from(dataB64, 'base64')).digest('base64'),
                  randomBytesBase64: (n) => hostCrypto.randomBytes(n).toString('base64'),
                  randomUUID: () => hostCrypto.randomUUID(),
                  nowMs: () => Date.now(),
                  sleep: (ms) => new Promise((r) => setTimeout(() => r(true), ms)),
                  httpFetch: async (url, method, headersJson, bodyStr) => {
                    const headers = headersJson ? JSON.parse(headersJson) : {};
                    const init = { method: method || 'GET', headers };
                    if (bodyStr !== null && bodyStr !== undefined && !['GET', 'HEAD'].includes(init.method)) init.body = bodyStr;
                    const resp = await fetch(url, init);
                    const ab = await resp.arrayBuffer();
                    const buf = Buffer.from(ab);
                    const outH = {};
                    resp.headers.forEach((v, k) => { outH[k.toLowerCase()] = v; });
                    return JSON.stringify({
                      status: resp.status,
                      statusText: resp.statusText,
                      ok: resp.ok,
                      headers: outH,
                      bodyBase64: buf.toString('base64'),
                      body: buf.toString('utf8')
                    });
                  },
                  finishHttpResponse: (reqId, respJson) => {
                    const resolver = pendingHttp.get(reqId);
                    if (resolver) { pendingHttp.delete(reqId); resolver(respJson); }
                    return true;
                  },
                  startHttpServer: (serverId, requestedPort) => {
                    const srv = hostHttp.createServer((req, res) => {
                      const chunks = [];
                      req.on('data', (c) => chunks.push(c));
                      req.on('end', async () => {
                        const reqId = reqSeq++;
                        const payload = JSON.stringify({
                          method: req.method,
                          url: req.url,
                          headers: req.headers,
                          body: Buffer.concat(chunks).toString('utf8')
                        });
                        const waitResp = new Promise((resolve) => pendingHttp.set(reqId, resolve));
                        sandbox.__cpDispatchHttpRequest(serverId, reqId, payload);
                        const respJson = await waitResp;
                        const parsed = JSON.parse(respJson);
                        const bodyBuf = parsed.bodyBase64 !== undefined
                          ? Buffer.from(parsed.bodyBase64, 'base64')
                          : Buffer.from(parsed.body || '', 'utf8');
                        res.writeHead(parsed.status || 200, parsed.statusMessage || '', parsed.headers || {});
                        res.end(bodyBuf);
                      });
                    });
                    // Bind synchronously via net.ServerSocket-like listen on ephemeral port isn't sync in Node,
                    // so use an explicit port picker or wait — wait: let's find a free port synchronously via child?
                    // Even simpler: bind on 127.0.0.1 with an ephemeral high port or retry.
                    let chosen = Number(requestedPort) || (38000 + Math.floor(Math.random() * 10000));
                    srv.listen(chosen, '127.0.0.1');
                    activeServers.set(serverId, srv);
                    return chosen;
                  },
                  stopHttpServer: (serverId) => {
                    const srv = activeServers.get(serverId);
                    if (srv) { srv.close(); activeServers.delete(serverId); }
                    return true;
                  }
                };

                const ctx = vm.createContext(sandbox);
                const shimCode = hostFs.readFileSync(shimPath, 'utf8');
                vm.runInContext(shimCode, ctx, { filename: 'NodeJsBootstrapShim.js' });
                vm.runInContext('globalThis.__cpRunMain(' + JSON.stringify(mainScript) + ');', ctx, { filename: 'entry.js' });
                """.trimIndent()
            )

            val proc = ProcessBuilder(
                "node",
                harnessFile.absolutePath,
                projectDir.canonicalPath,
                shimFile.absolutePath,
                testScript.canonicalPath
            )
                .directory(projectDir)
                .redirectErrorStream(false)
                .start()

            val stdout = proc.inputStream.bufferedReader().readLines()
            val stderr = proc.errorStream.bufferedReader().readLines()
            val exitCode = proc.waitFor()

            val summary = "EXIT=$exitCode\nSTDOUT:\n${stdout.joinToString("\n")}\nSTDERR:\n${stderr.joinToString("\n")}"
            assertEquals("Node shim verification script failed!\n$summary", 0, exitCode)
            assertTrue("Missing 1_fs_binary_png_roundtrip PASS\n$summary", stdout.any { it == "PASS: 1_fs_binary_png_roundtrip" })
            assertTrue("Missing 1b_fs_streams_binary_copy PASS\n$summary", stdout.any { it == "PASS: 1b_fs_streams_binary_copy" })
            assertTrue("Missing 2_crypto_hash_hmac_randomBytes PASS\n$summary", stdout.any { it == "PASS: 2_crypto_hash_hmac_randomBytes" })
            assertTrue("Missing 3_https_not_http_alias PASS\n$summary", stdout.any { it == "PASS: 3_https_not_http_alias" })
            assertTrue("Missing 4_url_and_searchParams PASS\n$summary", stdout.any { it == "PASS: 4_url_and_searchParams" })
            assertTrue("Missing 5_http_async_res_end_and_client_get PASS\n$summary", stdout.any { it == "PASS: 5_http_async_res_end_and_client_get" })
            assertTrue("Missing 6_package_json_exports PASS\n$summary", stdout.any { it == "PASS: 6_package_json_exports" })
            assertTrue("Missing 7_unsupported_module_stubs PASS\n$summary", stdout.any { it == "PASS: 7_unsupported_module_stubs" })
        } finally {
            projectDir.deleteRecursively()
        }
    }
}
