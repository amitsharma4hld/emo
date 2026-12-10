import { HttpStatus, Inject, Injectable } from '@nestjs/common';
import { and, asc, eq, gt, sql } from 'drizzle-orm';
import { AppError } from '../common/errors';
import { CLOCK, type Clock } from '../common/tokens';
import { DB, type Database } from '../database/database.module';
import { syncRecords } from '../database/schema';
import { UsersService } from '../users/users.service';
import type { SyncKind } from './kinds';

export interface SyncRecord {
  kind: SyncKind;
  id: string;
  payload: Record<string, unknown>;
  updatedAt: string;
  deleted: boolean;
}

export interface PushResult {
  accepted: string[];
  rejected: SyncRecord[];
}

export interface PullResult {
  records: SyncRecord[];
  serverTime: string;
  more: boolean;
  /** Pass this as `since` for the next page; null when there is nothing newer than the request's `since`. */
  nextSince: string | null;
}

export const PULL_PAGE_SIZE = 1000;
export const MAX_FUTURE_SKEW_MS = 5 * 60 * 1000;

/** Microsecond-precision ISO text of a timestamptz column (JS Date would truncate to ms and break exclusive paging). */
const isoMicros = (col: unknown) => sql<string>`to_char(${col} at time zone 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"')`;

@Injectable()
export class SyncService {
  constructor(
    @Inject(DB) private readonly db: Database,
    @Inject(CLOCK) private readonly clock: Clock,
    private readonly users: UsersService,
  ) {}

  /**
   * Last write wins: an incoming record is applied only if its updatedAt is strictly newer than the stored one;
   * equal or older is rejected and the server's copy is returned. One transaction per push.
   * Each accepted row gets server_updated_at = max(now, user's latest) + (i+1) microseconds so rows are distinct and
   * increasing per user, which keeps exclusive `since` paging from skipping any of them.
   */
  async push(uid: string, records: SyncRecord[]): Promise<PushResult> {
    await this.users.requireActive(uid);
    const now = this.clock.now();
    const limit = now.getTime() + MAX_FUTURE_SKEW_MS;
    for (const r of records) {
      if (new Date(r.updatedAt).getTime() > limit) {
        throw new AppError(HttpStatus.BAD_REQUEST, 'CLOCK_SKEW', 'A record is dated too far in the future; check the phone clock.', { id: r.id });
      }
    }
    const nowIso = now.toISOString();
    return this.db.transaction(async (tx) => {
      // Serialise this user's pushes and start above their highest server_updated_at, so the sequence is strictly
      // increasing across pushes too (two pushes in the same millisecond, or a clock that stepped back, cannot tie).
      await tx.execute(sql`SELECT 1 FROM emo.users WHERE id = ${uid} FOR UPDATE`);
      const base = sql`greatest(${nowIso}::timestamptz, coalesce((SELECT max(server_updated_at) FROM emo.sync_records WHERE user_id = ${uid}), ${nowIso}::timestamptz))`;
      const accepted: string[] = [];
      const rejected: SyncRecord[] = [];
      for (const [i, r] of records.entries()) {
        const serverTs = sql`${base} + (${i + 1}::int * interval '1 microsecond')`;
        const written = await tx
          .insert(syncRecords)
          .values({ userId: uid, kind: r.kind, id: r.id, payload: r.payload, updatedAt: new Date(r.updatedAt), deleted: r.deleted, serverUpdatedAt: serverTs as never })
          .onConflictDoUpdate({
            target: [syncRecords.userId, syncRecords.kind, syncRecords.id],
            set: { payload: r.payload, updatedAt: new Date(r.updatedAt), deleted: r.deleted, serverUpdatedAt: serverTs },
            setWhere: sql`${syncRecords.updatedAt} < excluded.updated_at`,
          })
          .returning({ id: syncRecords.id });
        if (written.length > 0) {
          accepted.push(r.id);
          continue;
        }
        const [server] = await tx
          .select()
          .from(syncRecords)
          .where(and(eq(syncRecords.userId, uid), eq(syncRecords.kind, r.kind), eq(syncRecords.id, r.id)));
        rejected.push(toRecord(server!));
      }
      return { accepted, rejected };
    });
  }

  /**
   * Paging: records come ordered by server_updated_at, then (kind, id). `since` is exclusive. The client stores the
   * returned `nextSince` (the last row's server_updated_at, microsecond precision) and passes it as `since` for the
   * next page while `more` is true. Because every row written by one push has a distinct server_updated_at, an
   * exclusive cursor on that column alone cannot skip rows across a page boundary.
   * `serverTime` is the clock at the start of the query, for the client's own bookkeeping.
   */
  async pull(uid: string, since: string | undefined): Promise<PullResult> {
    await this.users.requireActive(uid);
    const serverTime = this.clock.now().toISOString();
    const rows = await this.db
      .select({
        kind: syncRecords.kind,
        id: syncRecords.id,
        payload: syncRecords.payload,
        updatedAt: syncRecords.updatedAt,
        deleted: syncRecords.deleted,
        cursor: isoMicros(syncRecords.serverUpdatedAt),
      })
      .from(syncRecords)
      .where(and(eq(syncRecords.userId, uid), since ? gt(syncRecords.serverUpdatedAt, sql`${since}::timestamptz`) : undefined))
      .orderBy(asc(syncRecords.serverUpdatedAt), asc(syncRecords.kind), asc(syncRecords.id))
      .limit(PULL_PAGE_SIZE + 1);
    const more = rows.length > PULL_PAGE_SIZE;
    const page = more ? rows.slice(0, PULL_PAGE_SIZE) : rows;
    return {
      records: page.map((r) => toRecord(r)),
      serverTime,
      more,
      nextSince: page.length > 0 ? page[page.length - 1]!.cursor : (since ?? null),
    };
  }
}

function toRecord(r: { kind: string; id: string; payload: unknown; updatedAt: Date; deleted: boolean }): SyncRecord {
  return { kind: r.kind as SyncKind, id: r.id, payload: r.payload as Record<string, unknown>, updatedAt: r.updatedAt.toISOString(), deleted: r.deleted };
}
