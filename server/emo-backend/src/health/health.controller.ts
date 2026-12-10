import { Controller, Get, Inject, Res } from '@nestjs/common';
import type { FastifyReply } from 'fastify';
import { Pool } from 'pg';
import { PG_POOL } from '../database/database.module';

@Controller('health')
export class HealthController {
  constructor(@Inject(PG_POOL) private readonly pool: Pool) {}

  @Get()
  async check(@Res({ passthrough: true }) reply: FastifyReply): Promise<{ status: string; db: string }> {
    try {
      await this.pool.query('select 1');
      return { status: 'ok', db: 'ok' };
    } catch {
      void reply.status(503);
      return { status: 'degraded', db: 'down' };
    }
  }
}
