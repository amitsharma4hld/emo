import { DynamicModule, Global, Module } from '@nestjs/common';
import { APP_FILTER } from '@nestjs/core';
import { FirebaseAdminClient, FirebaseAdminVerifier } from './auth/firebase-app';
import type { FirebaseAdmin, FirebaseVerifier } from './auth/firebase-verifier';
import { BigQueryUsageWarehouse, type UsageWarehouse } from './bigquery/bigquery';
import { ProblemDetailsFilter } from './common/problem-details.filter';
import {
  BIGQUERY,
  CLOCK,
  type Clock,
  FIREBASE_ADMIN,
  FIREBASE_VERIFIER,
  PLAY_CLIENT,
  RTDN_VERIFIER,
  systemClock,
} from './common/tokens';
import { ENV, type Env, loadEnv } from './config/env';
import { DatabaseModule } from './database/database.module';
import { HealthController } from './health/health.controller';
import { PlayModule } from './play/play.module';
import { GooglePlayClient, type PlayClient } from './play/play-client';
import { GoogleRtdnVerifier, type RtdnVerifier } from './play/rtdn-verifier';
import { PlansModule } from './plans/plans.module';
import { SyncModule } from './sync/sync.module';
import { UsersModule } from './users/users.module';

/** Replaceable providers. Tests pass fakes through createApp(overrides); later tasks bind real defaults below. */
export interface Providers {
  [FIREBASE_VERIFIER]: FirebaseVerifier;
  [PLAY_CLIENT]: PlayClient;
  [RTDN_VERIFIER]: RtdnVerifier;
  [BIGQUERY]: UsageWarehouse;
  [FIREBASE_ADMIN]: FirebaseAdmin;
  [CLOCK]: Clock;
}

/** Real defaults. Each implementation loads its Google library and credentials on first use, never at boot. */
function defaultProviders(env: Env): Providers {
  return {
    [FIREBASE_VERIFIER]: new FirebaseAdminVerifier(env),
    [PLAY_CLIENT]: new GooglePlayClient(env),
    [RTDN_VERIFIER]: new GoogleRtdnVerifier(env),
    [BIGQUERY]: new BigQueryUsageWarehouse(env),
    [FIREBASE_ADMIN]: new FirebaseAdminClient(env),
    [CLOCK]: systemClock,
  };
}

@Global()
@Module({})
export class ProvidersModule {
  static register(env: Env, overrides: Partial<Providers> = {}): DynamicModule {
    const merged = { ...defaultProviders(env), ...overrides };
    const tokens = [FIREBASE_VERIFIER, PLAY_CLIENT, RTDN_VERIFIER, BIGQUERY, FIREBASE_ADMIN, CLOCK] as const;
    const providers = [
      { provide: ENV, useValue: env },
      ...tokens.map((token) => ({ provide: token, useValue: merged[token] })),
    ];
    return { module: ProvidersModule, providers, exports: providers.map((p) => p.provide) };
  }
}

@Module({})
export class AppModule {
  static register(overrides: Partial<Providers> = {}): DynamicModule {
    const env = loadEnv();
    return {
      module: AppModule,
      imports: [ProvidersModule.register(env, overrides), DatabaseModule, PlansModule, UsersModule, PlayModule, SyncModule],
      controllers: [HealthController],
      providers: [{ provide: APP_FILTER, useClass: ProblemDetailsFilter }],
    };
  }
}
