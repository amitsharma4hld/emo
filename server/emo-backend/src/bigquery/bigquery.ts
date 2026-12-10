import { BigQuery } from '@google-cloud/bigquery';
import type { Env } from '../config/env';

export interface UsageRow {
  uid: string;
  month: string;
  turns: number;
  liveTurns: number;
  costInr: number;
}

export interface UsageWarehouse {
  /** Detaches a user's telemetry rows (user_id -> NULL); costs stay for accounting. */
  anonymiseUser(uid: string): Promise<void>;
  /** Month-to-date usage per user, optionally restricted to the given uids. */
  monthToDate(uids?: string[]): Promise<UsageRow[]>;
}


/** Reads and updates the proxy's telemetry table. The client is created on first use (no credentials at import or boot). */
export class BigQueryUsageWarehouse implements UsageWarehouse {
  private client?: BigQuery;

  constructor(private readonly env: Env) {}

  private bq(): BigQuery {
    this.client ??= new BigQuery({
      projectId: this.env.BQ_PROJECT,
      ...(this.env.GOOGLE_SERVICE_ACCOUNT_B64
        ? { credentials: JSON.parse(Buffer.from(this.env.GOOGLE_SERVICE_ACCOUNT_B64, 'base64').toString('utf8')) }
        : {}),
    });
    return this.client;
  }

  private get table(): string {
    const { BQ_PROJECT, BQ_DATASET, BQ_TABLE } = this.env;
    return `\`${BQ_PROJECT}.${BQ_DATASET}.${BQ_TABLE}\``;
  }

  async anonymiseUser(uid: string): Promise<void> {
    await this.bq().query({ query: `UPDATE ${this.table} SET user_id = NULL WHERE user_id = @uid AND received_at IS NOT NULL`, params: { uid } });
  }

  async monthToDate(uids?: string[]): Promise<UsageRow[]> {
    const filter = uids ? 'AND user_id IN UNNEST(@uids)' : '';
    const [rows] = await this.bq().query({
      query: `SELECT user_id AS uid, FORMAT_TIMESTAMP('%Y-%m', received_at, 'Asia/Kolkata') AS month,
                     SUM(IFNULL(turns, 0)) AS turns, SUM(IFNULL(live_turns, 0)) AS liveTurns, SUM(IFNULL(cost_inr, 0)) AS costInr
              FROM ${this.table}
              WHERE received_at >= TIMESTAMP_TRUNC(CURRENT_TIMESTAMP(), MONTH, 'Asia/Kolkata')
                AND user_id IS NOT NULL ${filter}
              GROUP BY uid, month`,
      params: uids ? { uids } : {},
      ...(uids ? { types: { uids: ['STRING'] } } : {}),
    });
    return (rows as Array<Record<string, unknown>>).map((r) => ({
      uid: String(r.uid),
      month: String(r.month),
      turns: Number(r.turns),
      liveTurns: Number(r.liveTurns),
      costInr: Number(r.costInr),
    }));
  }
}
