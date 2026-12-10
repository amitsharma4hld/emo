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

/** Keys that suggest face data. Checked at every depth of a non-cabin payload, so faces can't ride along in another kind. */
const FACE_KEY = /embedding|thumbnail|face/i;

function faceKeyPath(value: unknown, path: Array<string | number> = []): Array<string | number> | null {
  if (Array.isArray(value)) {
    for (let i = 0; i < value.length; i++) {
      const found = faceKeyPath(value[i], [...path, i]);
      if (found) return found;
    }
  } else if (value !== null && typeof value === 'object') {
    for (const [key, child] of Object.entries(value)) {
      if (FACE_KEY.test(key)) return [...path, key];
      const found = faceKeyPath(child, [...path, key]);
      if (found) return found;
    }
  }
  return null;
}

const genericPayload = z
  .record(z.string(), z.unknown())
  .refine((p) => Buffer.byteLength(JSON.stringify(p), 'utf8') <= MAX_PAYLOAD_BYTES, {
    message: `payload must be at most ${MAX_PAYLOAD_BYTES} bytes`,
  })
  .superRefine((p, ctx) => {
    const path = faceKeyPath(p);
    if (path) ctx.addIssue({ code: 'custom', path, message: 'face data (embedding, thumbnail, face*) is never synced' });
  });

/** Payload schema for a live (non-tombstone) record of this kind. */
export function payloadSchemaFor(kind: SyncKind): z.ZodType<Record<string, unknown>> {
  return kind === 'cabin_member' ? cabinMemberPayload : genericPayload;
}
