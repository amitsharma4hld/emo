CREATE TABLE "emo"."sync_records" (
	"user_id" text NOT NULL,
	"kind" text NOT NULL,
	"id" uuid NOT NULL,
	"payload" jsonb NOT NULL,
	"updated_at" timestamp with time zone NOT NULL,
	"deleted" boolean DEFAULT false NOT NULL,
	"server_updated_at" timestamp with time zone NOT NULL,
	CONSTRAINT "sync_records_user_id_kind_id_pk" PRIMARY KEY("user_id","kind","id")
);
--> statement-breakpoint
ALTER TABLE "emo"."sync_records" ADD CONSTRAINT "sync_records_user_id_users_id_fk" FOREIGN KEY ("user_id") REFERENCES "emo"."users"("id") ON DELETE cascade ON UPDATE no action;--> statement-breakpoint
CREATE INDEX "sync_records_user_server_updated_idx" ON "emo"."sync_records" USING btree ("user_id","server_updated_at");