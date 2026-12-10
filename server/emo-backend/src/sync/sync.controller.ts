import { Body, Controller, Get, HttpCode, Post, Query, UseGuards } from '@nestjs/common';
import { z } from 'zod';
import { CurrentUser } from '../auth/current-user';
import { FirebaseAuthGuard } from '../auth/firebase-auth.guard';
import type { VerifiedIdentity } from '../auth/firebase-verifier';
import { ZodValidationPipe } from '../common/zod-validation.pipe';
import { SYNC_KINDS, payloadSchemaFor } from './kinds';
import { type PullResult, type PushResult, SyncService } from './sync.service';

const iso = z.iso.datetime({ offset: true });

const recordSchema = z
  .object({
    kind: z.enum(SYNC_KINDS),
    id: z.uuid(),
    payload: z.record(z.string(), z.unknown()),
    updatedAt: iso,
    deleted: z.boolean(),
  })
  .superRefine((r, ctx) => {
    if (r.deleted) {
      // A tombstone carries nothing: any content (e.g. a face embedding) is rejected, so {} is all that is ever stored.
      if (Object.keys(r.payload).length > 0) ctx.addIssue({ code: 'custom', path: ['payload'], message: 'a deleted record must have an empty payload' });
      return;
    }
    const parsed = payloadSchemaFor(r.kind).safeParse(r.payload);
    if (!parsed.success) for (const issue of parsed.error.issues) ctx.addIssue({ code: 'custom', path: ['payload', ...issue.path], message: issue.message });
  });

const pushSchema = z.object({ records: z.array(recordSchema).max(500) });
const pullSchema = z.object({ since: iso.optional() });

@Controller('v1/sync')
@UseGuards(FirebaseAuthGuard)
export class SyncController {
  constructor(private readonly sync: SyncService) {}

  @Post('push')
  @HttpCode(200)
  push(@CurrentUser() user: VerifiedIdentity, @Body(new ZodValidationPipe(pushSchema)) body: z.infer<typeof pushSchema>): Promise<PushResult> {
    return this.sync.push(user.uid, body.records);
  }

  @Get('pull')
  pull(@CurrentUser() user: VerifiedIdentity, @Query(new ZodValidationPipe(pullSchema)) query: z.infer<typeof pullSchema>): Promise<PullResult> {
    return this.sync.pull(user.uid, query.since);
  }
}
