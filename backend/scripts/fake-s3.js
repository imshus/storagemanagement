// A small stand-in for Amazon S3 for the tests: one bucket in memory, spoken to by the real AWS library.
import { createHash } from 'node:crypto';
import http from 'node:http';

export async function fakeS3({ bucket = 'test-bucket', region = 'ap-south-1' } = {}) {
  /** key -> { body, sha } */
  const objects = new Map();
  const seen = [];
  const sha = (b) => createHash('sha256').update(b).digest('base64');
  const s3 = {
    objects, seen,
    /** (what, key) => undefined | [status, code] | 'cut' | 'lose'; for tests of what goes wrong. */
    fault: () => undefined,
    put: (key, body) => objects.set(key, { body, sha: sha(body) }),
  };

  const server = http.createServer(async (req, res) => {
    const chunks = [];
    for await (const c of req) chunks.push(c);
    const body = Buffer.concat(chunks);
    const url = new URL(req.url, 'http://s3');
    const [, b, ...rest] = decodeURIComponent(url.pathname).split('/');
    const key = rest.join('/');
    const what = url.searchParams.has('list-type') ? 'LIST' : url.searchParams.has('delete') ? 'DELETE' : req.method;
    seen.push({ what, key, headers: req.headers });
    const answer = (status, xml, headers = {}) => { res.writeHead(status, { 'content-type': 'application/xml', ...headers }); res.end(req.method === 'HEAD' ? undefined : xml); };
    const no = (status, code) => answer(status, `<?xml version="1.0"?><Error><Code>${code}</Code><Message>${code}</Message></Error>`);

    const f = s3.fault(what, key);
    if (f === 'cut' && what !== 'GET') return req.socket.destroy();
    if (Array.isArray(f)) return no(...f);
    if (!new RegExp(`^AWS4-HMAC-SHA256 Credential=[^/]+/\\d{8}/${region}/s3/aws4_request`).test(req.headers.authorization ?? '')) return no(400, 'AuthorizationHeaderMalformed');
    if (b !== bucket) return no(404, 'NoSuchBucket');

    if (what === 'PUT') {
      const want = req.headers['x-amz-checksum-sha256'];
      if (want && want !== sha(body)) return no(400, 'BadDigest');
      if (Number(req.headers['content-length']) !== body.length) return no(400, 'IncompleteBody');
      if (f !== 'lose') objects.set(key, { body, sha: want });
      return answer(200, '');
    }
    if (what === 'LIST') {
      const keys = [...objects.keys()].filter((k) => k.startsWith(url.searchParams.get('prefix') ?? '')).sort();
      return answer(200, `<?xml version="1.0"?><ListBucketResult><IsTruncated>${keys.length > 2}</IsTruncated>${keys.slice(0, 2).map((k) => `<Contents><Key>${k}</Key></Contents>`).join('')}</ListBucketResult>`);
    }
    if (what === 'DELETE') {
      for (const m of body.toString().matchAll(/<Key>([^<]*)<\/Key>/g)) objects.delete(m[1]);
      return answer(200, '<?xml version="1.0"?><DeleteResult></DeleteResult>');
    }
    const o = objects.get(key);
    if (!o) return no(404, 'NoSuchKey');
    const m = /^bytes=(\d+)-(\d+)$/.exec(req.headers.range ?? '');
    const part = m ? o.body.subarray(Number(m[1]), Number(m[2]) + 1) : o.body;
    const head = { 'content-type': 'application/octet-stream', 'content-length': part.length };
    if (req.headers['x-amz-checksum-mode'] === 'ENABLED' && o.sha) head['x-amz-checksum-sha256'] = o.sha;
    res.writeHead(m ? 206 : 200, head);
    if (f === 'cut') { res.write(part.subarray(0, part.length >> 1)); return setTimeout(() => res.destroy(), 50); }
    return res.end(req.method === 'HEAD' ? undefined : part);
  });
  await new Promise((r) => { server.listen(0, '127.0.0.1', r); });
  s3.settings = { bucket, region, endpoint: `http://127.0.0.1:${server.address().port}`, credentials: { accessKeyId: 'TEST', secretAccessKey: 'test' } };
  s3.close = () => new Promise((r) => { server.close(r); server.closeAllConnections(); });
  return s3;
}
