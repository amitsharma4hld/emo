import type { UsageRow, UsageWarehouse } from '../../src/bigquery/bigquery';

export class FakeUsageWarehouse implements UsageWarehouse {
  anonymised: string[] = [];
  rows: UsageRow[] = [];
  async anonymiseUser(uid: string): Promise<void> {
    this.anonymised.push(uid);
  }
  async monthToDate(uids?: string[]): Promise<UsageRow[]> {
    return uids ? this.rows.filter((r) => uids.includes(r.uid)) : this.rows;
  }
}
