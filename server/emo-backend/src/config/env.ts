import { z } from 'zod';

/** Empty strings from a shell or compose file count as "not set". */
const optional = <T extends z.ZodType>(schema: T) => z.preprocess((v) => (v === '' ? undefined : v), schema.optional());

const envSchema = z
  .object({
    APP_ENV: z.enum(['dev', 'prod', 'test']).default('dev'),
    PORT: z.coerce.number().int().positive().default(3000),
    LOG_LEVEL: z.enum(['fatal', 'error', 'warn', 'info', 'debug', 'trace', 'silent']).default('info'),

    // One of the two is required; DATABASE_URL_UNPOOLED (direct or session-pooler URL) wins when both are set.
    DATABASE_URL: optional(z.string().url()),
    DATABASE_URL_UNPOOLED: optional(z.string().url()),
    DATABASE_CA_CERT_B64: optional(z.string()),
    DATABASE_POOL_MAX: z.coerce.number().int().positive().default(10),

    FIREBASE_PROJECT_ID: z.string().min(1),
    GOOGLE_SERVICE_ACCOUNT_B64: optional(z.string()),
    PLAY_PACKAGE_NAME: z.string().min(1).default('com.amit.emopal'),
    RTDN_AUDIENCE: optional(z.string()),
    RTDN_SERVICE_ACCOUNT_EMAIL: optional(z.string().email()),
    INTERNAL_SECRET: z.string().min(32),
    BQ_PROJECT: z.string().min(1),
    BQ_DATASET: z.string().min(1),
    BQ_TABLE: z.string().min(1),
    BACKUP_DIR: z.string().min(1).default('/backups'),
    SUPER_ADMIN_EMAIL: optional(z.string().email()),
  })
  .superRefine((env, ctx) => {
    if (!env.DATABASE_URL && !env.DATABASE_URL_UNPOOLED) {
      ctx.addIssue({ code: 'custom', path: ['DATABASE_URL'], message: 'set DATABASE_URL or DATABASE_URL_UNPOOLED' });
    }
  });

export type Env = z.infer<typeof envSchema>;

export function loadEnv(source: NodeJS.ProcessEnv = process.env): Env {
  const parsed = envSchema.safeParse(source);
  if (!parsed.success) {
    const lines = parsed.error.issues.map((i) => `  - ${i.path.join('.')}: ${i.message}`).join('\n');
    throw new Error(`Invalid environment configuration:\n${lines}`);
  }
  return parsed.data;
}

export const ENV = Symbol('ENV');
