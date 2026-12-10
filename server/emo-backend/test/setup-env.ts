/** Test environment: the throwaway Postgres from docker-compose.test.yml (host port 5434). Throwaway values only. */
Object.assign(process.env, {
  APP_ENV: 'test',
  LOG_LEVEL: 'silent',
  DATABASE_URL: process.env.TEST_DATABASE_URL ?? 'postgres://emo:emo_test@localhost:5434/emo_test',
  FIREBASE_PROJECT_ID: 'emo-test',
  INTERNAL_SECRET: 'test-internal-secret-0123456789abcdef',
  BQ_PROJECT: 'emo-test',
  BQ_DATASET: 'emo_test',
  BQ_TABLE: 'usage_test',
  RTDN_SERVICE_ACCOUNT_EMAIL: 'pubsub-push@emo-test.iam.gserviceaccount.com',
});
delete process.env.DATABASE_URL_UNPOOLED;
