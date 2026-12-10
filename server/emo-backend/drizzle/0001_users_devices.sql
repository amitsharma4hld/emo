CREATE TYPE "emo"."address_form" AS ENUM('masculine', 'feminine', 'neutral');--> statement-breakpoint
CREATE TYPE "emo"."language" AS ENUM('hindi', 'hinglish', 'english');--> statement-breakpoint
CREATE TABLE "emo"."devices" (
	"id" integer PRIMARY KEY GENERATED ALWAYS AS IDENTITY (sequence name "emo"."devices_id_seq" INCREMENT BY 1 MINVALUE 1 MAXVALUE 2147483647 START WITH 1 CACHE 1),
	"user_id" text NOT NULL,
	"fcm_token" text NOT NULL,
	"app_version" text,
	"last_seen_at" timestamp with time zone DEFAULT now() NOT NULL,
	CONSTRAINT "devices_fcm_token_unique" UNIQUE("fcm_token")
);
--> statement-breakpoint
CREATE TABLE "emo"."users" (
	"id" text PRIMARY KEY NOT NULL,
	"email" text,
	"display_name" text,
	"preferred_name" text,
	"address_form" "emo"."address_form" DEFAULT 'neutral' NOT NULL,
	"language" "emo"."language",
	"state" text,
	"city" text,
	"region_updated_at" timestamp with time zone,
	"banned_at" timestamp with time zone,
	"ban_reason" text,
	"created_at" timestamp with time zone DEFAULT now() NOT NULL,
	"last_seen_at" timestamp with time zone DEFAULT now() NOT NULL
);
--> statement-breakpoint
ALTER TABLE "emo"."devices" ADD CONSTRAINT "devices_user_id_users_id_fk" FOREIGN KEY ("user_id") REFERENCES "emo"."users"("id") ON DELETE cascade ON UPDATE no action;