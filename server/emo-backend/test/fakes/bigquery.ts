import type { UsageRow, UsageWarehouse } from '../../src/bigquery/bigquery';

export class FakeUsageWarehouse implements UsageWarehouse {
  anonymised: string[] = [];
  failWith: Error | null = null;
  rows: UsageRow[] = [];
  async anonymiseUser(uid: string): Promise<void> {
    if (this.failWith) throw this.failWith;
    this.anonymised.push(uid);
  }
  async monthToDate(uids?: string[]): Promise<UsageRow[]> {
    return uids ? this.rows.filter((r) => uids.includes(r.uid)) : this.rows;
  }
}
