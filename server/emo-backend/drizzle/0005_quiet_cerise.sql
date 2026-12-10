CREATE TABLE "emo"."job_runs" (
	"id" integer PRIMARY KEY GENERATED ALWAYS AS IDENTITY (sequence name "emo"."job_runs_id_seq" INCREMENT BY 1 MINVALUE 1 MAXVALUE 2147483647 START WITH 1 CACHE 1),
	"name" text NOT NULL,
	"started_at" timestamp with time zone NOT NULL,
	"finished_at" timestamp with time zone,
	"ok" boolean NOT NULL,
	"detail" text
);
--> statement-breakpoint
CREATE TABLE "emo"."usage_rollups" (
	"user_id" text NOT NULL,
	"month" text NOT NULL,
	"turns" integer DEFAULT 0 NOT NULL,
	"live_turns" integer DEFAULT 0 NOT NULL,
	"cost_inr" numeric(12, 4) DEFAULT 0 NOT NULL,
	"updated_at" timestamp with time zone DEFAULT now() NOT NULL,
	CONSTRAINT "usage_rollups_user_id_month_pk" PRIMARY KEY("user_id","month")
);
