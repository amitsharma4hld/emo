import type { Env } from '../config/env';
import type { SubState } from '../plans/effective-plan';

export interface PlaySubscription {
  productId: string;
  basePlanId: string;
  state: SubState;
  expiresAt: Date | null;
  autoRenewing: boolean;
  acknowledged: boolean;
  linkedPurchaseToken: string | null;
}

export interface PlayClient {
  getSubscription(token: string): Promise<PlaySubscription>;
  acknowledge(productId: string, token: string): Promise<void>;
}

/** Play says the purchase token does not exist or is unusable (HTTP 400, 404 or 410). */
export class InvalidPurchaseError extends Error {}

const STATES: Record<string, SubState> = {
  SUBSCRIPTION_STATE_ACTIVE: 'ACTIVE',
  SUBSCRIPTION_STATE_IN_GRACE_PERIOD: 'IN_GRACE_PERIOD',
  SUBSCRIPTION_STATE_ON_HOLD: 'ON_HOLD',
  SUBSCRIPTION_STATE_PAUSED: 'PAUSED',
  SUBSCRIPTION_STATE_CANCELED: 'CANCELED',
  SUBSCRIPTION_STATE_EXPIRED: 'EXPIRED',
  SUBSCRIPTION_STATE_PENDING: 'PENDING',
  SUBSCRIPTION_STATE_PENDING_PURCHASE_CANCELED: 'EXPIRED',
};

/** Unknown or unspecified states map to PENDING, which grants nothing. */
export function mapPlayState(state: string | null | undefined): SubState {
  return (state && STATES[state]) || 'PENDING';
}

const INVALID_STATUSES = new Set([400, 404, 410]);

function toInvalidPurchase(err: unknown): unknown {
  const e = err as { code?: unknown; status?: unknown; response?: { status?: unknown } } | null;
  const status = Number(e?.response?.status ?? e?.status ?? e?.code);
  return INVALID_STATUSES.has(status) ? new InvalidPurchaseError((err as Error).message) : err;
}

type AndroidPublisher = import('googleapis').androidpublisher_v3.Androidpublisher;

/** Play Developer API through googleapis, loaded on first use so boot and tests need neither credentials nor the library. */
export class GooglePlayClient implements PlayClient {
  private api: Promise<AndroidPublisher> | null = null;

  constructor(private readonly env: Env) {}

  private publisher(): Promise<AndroidPublisher> {
    this.api ??= (async () => {
      const { google } = await import('googleapis');
      const credentials = this.env.GOOGLE_SERVICE_ACCOUNT_B64
        ? JSON.parse(Buffer.from(this.env.GOOGLE_SERVICE_ACCOUNT_B64, 'base64').toString('utf8'))
        : undefined;
      const auth = new google.auth.GoogleAuth({ ...(credentials ? { credentials } : {}), scopes: ['https://www.googleapis.com/auth/androidpublisher'] });
      return google.androidpublisher({ version: 'v3', auth });
    })();
    this.api.catch(() => (this.api = null)); // retry initialisation on the next call
    return this.api;
  }

  async getSubscription(token: string): Promise<PlaySubscription> {
    const api = await this.publisher();
    try {
      const { data } = await api.purchases.subscriptionsv2.get({ packageName: this.env.PLAY_PACKAGE_NAME, token });
      const items = data.lineItems ?? [];
      // A purchase can carry several line items (add-ons); the one that expires last is the plan the user holds.
      const item = [...items].sort((a, b) => Date.parse(b.expiryTime ?? '') - Date.parse(a.expiryTime ?? ''))[0];
      if (!item?.productId) throw new InvalidPurchaseError('Purchase has no line items.');
      return {
        productId: item.productId,
        basePlanId: item.offerDetails?.basePlanId ?? '',
        state: mapPlayState(data.subscriptionState),
        expiresAt: item.expiryTime ? new Date(item.expiryTime) : null,
        autoRenewing: item.autoRenewingPlan?.autoRenewEnabled ?? false,
        acknowledged: data.acknowledgementState === 'ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED',
        linkedPurchaseToken: data.linkedPurchaseToken ?? null,
      };
    } catch (err) {
      throw toInvalidPurchase(err);
    }
  }

  async acknowledge(productId: string, token: string): Promise<void> {
    const api = await this.publisher();
    try {
      await api.purchases.subscriptions.acknowledge({ packageName: this.env.PLAY_PACKAGE_NAME, subscriptionId: productId, token, requestBody: {} });
    } catch (err) {
      throw toInvalidPurchase(err);
    }
  }
}
