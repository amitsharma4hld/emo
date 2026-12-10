import helmet from '@fastify/helmet';
import { NestFactory } from '@nestjs/core';
import { FastifyAdapter, type NestFastifyApplication } from '@nestjs/platform-fastify';
import { randomUUID } from 'node:crypto';
import type { IncomingMessage } from 'node:http';
import { AppModule, type Providers } from './app.module';

export type { Providers } from './app.module';

/** Builds the app exactly as production does; tests pass fakes for the external-service tokens. */
export async function createApp(overrides: Partial<Providers> = {}): Promise<NestFastifyApplication> {
  const adapter = new FastifyAdapter({
    bodyLimit: 5 * 1024 * 1024, // a sync push is up to 500 records of up to 8 KB each
    genReqId: (req: IncomingMessage) => {
      const incoming = req.headers['x-request-id'];
      return typeof incoming === 'string' && /^[\w-]{8,64}$/.test(incoming) ? incoming : randomUUID();
    },
  });
  const app = await NestFactory.create<NestFastifyApplication>(AppModule.register(overrides), adapter, {
    logger: process.env.LOG_LEVEL === 'silent' ? false : undefined,
  });
  await app.register(helmet, { contentSecurityPolicy: false }); // JSON API, no HTML to protect
  app.enableShutdownHooks();
  return app;
}
