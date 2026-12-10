CREATE TYPE "emo"."plan" AS ENUM('FREE', 'PLUS', 'PRO', 'MAX');--> statement-breakpoint
CREATE TYPE "emo"."sub_state" AS ENUM('ACTIVE', 'IN_GRACE_PERIOD', 'ON_HOLD', 'PAUSED', 'CANCELED', 'EXPIRED', 'REVOKED', 'PENDING');--> statement-breakpoint
CREATE TABLE "emo"."plan_grants" (
	"id" integer PRIMARY KEY GENERATED ALWAYS AS IDENTITY (sequence name "emo"."plan_grants_id_seq" INCREMENT BY 1 MINVALUE 1 MAXVALUE 2147483647 START WITH 1 CACHE 1),
	"user_id" text NOT NULL,
	"plan" "emo"."plan" NOT NULL,
	"starts_at" timestamp with time zone DEFAULT now() NOT NULL,
	"expires_at" timestamp with time zone,
	"reason" text,
	"granted_by" text,
	"revoked_at" timestamp with time zone
);
--> statement-breakpoint
CREATE TABLE "emo"."plan_limits" (
	"plan" "emo"."plan" PRIMARY KEY NOT NULL,
	"limits" jsonb NOT NULL,
	"updated_at" timestamp with time zone DEFAULT now() NOT NULL,
	"updated_by" text
);
--> statement-breakpoint
CREATE TABLE "emo"."subscriptions" (
	"id" integer PRIMARY KEY GENERATED ALWAYS AS IDENTITY (sequence name "emo"."subscriptions_id_seq" INCREMENT BY 1 MINVALUE 1 MAXVALUE 2147483647 START WITH 1 CACHE 1),
	"user_id" text NOT NULL,
	"product_id" text NOT NULL,
	"base_plan_id" text,
	"purchase_token" text NOT NULL,
	"state" "emo"."sub_state" NOT NULL,
	"expires_at" timestamp with time zone,
	"auto_renewing" boolean DEFAULT false NOT NULL,
	"linked_at" timestamp with time zone DEFAULT now() NOT NULL,
	"updated_at" timestamp with time zone DEFAULT now() NOT NULL,
	CONSTRAINT "subscriptions_purchase_token_unique" UNIQUE("purchase_token")
);
--> statement-breakpoint
ALTER TABLE "emo"."plan_grants" ADD CONSTRAINT "plan_grants_user_id_users_id_fk" FOREIGN KEY ("user_id") REFERENCES "emo"."users"("id") ON DELETE cascade ON UPDATE no action;--> statement-breakpoint
ALTER TABLE "emo"."subscriptions" ADD CONSTRAINT "subscriptions_user_id_users_id_fk" FOREIGN KEY ("user_id") REFERENCES "emo"."users"("id") ON DELETE cascade ON UPDATE no action;--> statement-breakpoint
INSERT INTO "emo"."plan_limits" ("plan", "limits") VALUES
	('FREE', '{"dailyTurns":10,"liveTurnsPerDay":0,"monthlyBudgetInr":50,"webAnswersPerDay":0,"cabinMembers":1,"savedPlaces":2,"fullMemory":false,"priority":false,"allTools":false}'),
	('PLUS', '{"dailyTurns":40,"liveTurnsPerDay":2,"monthlyBudgetInr":110,"webAnswersPerDay":5,"cabinMembers":4,"savedPlaces":2147483647,"fullMemory":true,"priority":false,"allTools":true}'),
	('PRO', '{"dailyTurns":150,"liveTurnsPerDay":8,"monthlyBudgetInr":360,"webAnswersPerDay":30,"cabinMembers":8,"savedPlaces":2147483647,"fullMemory":true,"priority":true,"allTools":true}'),
	('MAX', '{"dailyTurns":400,"liveTurnsPerDay":400,"monthlyBudgetInr":1400,"webAnswersPerDay":100,"cabinMembers":2147483647,"savedPlaces":2147483647,"fullMemory":true,"priority":true,"allTools":true}');
