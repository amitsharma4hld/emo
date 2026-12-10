import { DynamicModule, Global, Module } from '@nestjs/common';
import { APP_FILTER } from '@nestjs/core';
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

/** Replaceable providers. Tests pass fakes through createApp(overrides); later tasks bind real defaults below. */
export interface Providers {
  [FIREBASE_VERIFIER]: unknown;
  [PLAY_CLIENT]: unknown;
  [RTDN_VERIFIER]: unknown;
  [BIGQUERY]: unknown;
  [FIREBASE_ADMIN]: unknown;
  [CLOCK]: Clock;
}

/** Real defaults; the external-service tokens get their implementations in later tasks (null until then). */
function defaultProviders(env: Env): Providers {
  void env;
  return {
    [FIREBASE_VERIFIER]: null,
    [PLAY_CLIENT]: null,
    [RTDN_VERIFIER]: null,
    [BIGQUERY]: null,
    [FIREBASE_ADMIN]: null,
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
      imports: [ProvidersModule.register(env, overrides), DatabaseModule],
      controllers: [HealthController],
      providers: [{ provide: APP_FILTER, useClass: ProblemDetailsFilter }],
    };
  }
}
