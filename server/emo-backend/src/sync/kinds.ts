import { z } from 'zod';

export const SYNC_KINDS = ['profile', 'pet', 'relationship', 'memory_fact', 'person', 'place', 'car', 'setting', 'cabin_member', 'onboarding'] as const;
export type SyncKind = (typeof SYNC_KINDS)[number];

export const MAX_PAYLOAD_BYTES = 8 * 1024;

/** Faces never reach the server: no embeddings, thumbnails or paths. `.strict()` rejects them by name. */
export const cabinMemberPayload = z
  .object({
    name: z.string().min(1).max(80),
    relationship: z.string().max(40).nullable(),
    faceRegistered: z.boolean(),
  })
  .strict();

const genericPayload = z.record(z.string(), z.unknown()).refine((p) => Buffer.byteLength(JSON.stringify(p), 'utf8') <= MAX_PAYLOAD_BYTES, {
  message: `payload must be at most ${MAX_PAYLOAD_BYTES} bytes`,
});

/** Payload schema for a live (non-tombstone) record of this kind. */
export function payloadSchemaFor(kind: SyncKind): z.ZodType<Record<string, unknown>> {
  return kind === 'cabin_member' ? cabinMemberPayload : genericPayload;
}
