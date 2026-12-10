import type { NestFastifyApplication } from '@nestjs/platform-fastify';
import { createApp } from '../../src/app.factory';

describe('errors raised by Fastify itself', () => {
  let app: NestFastifyApplication;

  beforeAll(async () => {
    app = await createApp();
    // Test-only route: the app has no POST route yet.
    app.getHttpAdapter().getInstance().post('/__test/echo', async (req) => req.body ?? {});
    await app.init();
    await app.getHttpAdapter().getInstance().ready();
  });

  afterAll(async () => {
    await app.close();
  });

  const post = (payload: string, contentType = 'application/json') =>
    app.inject({ method: 'POST', url: '/__test/echo', headers: { 'content-type': contentType }, payload });

  it('malformed JSON -> 400 problem+json INVALID_JSON', async () => {
    const res = await post('{"a":');
    expect(res.statusCode).toBe(400);
    expect(res.headers['content-type']).toContain('application/problem+json');
    expect(res.json()).toMatchObject({ status: 400, code: 'INVALID_JSON' });
  });

  it('body over the default 1 MB limit -> 413 PAYLOAD_TOO_LARGE', async () => {
    const res = await post(JSON.stringify({ x: 'a'.repeat(1024 * 1024 + 10) }));
    expect(res.statusCode).toBe(413);
    expect(res.json()).toMatchObject({ status: 413, code: 'PAYLOAD_TOO_LARGE' });
  });

  it('unsupported media type -> 415 UNSUPPORTED_MEDIA_TYPE', async () => {
    const res = await post('hi', 'application/x-weird');
    expect(res.statusCode).toBe(415);
    expect(res.json()).toMatchObject({ status: 415, code: 'UNSUPPORTED_MEDIA_TYPE' });
  });
});
