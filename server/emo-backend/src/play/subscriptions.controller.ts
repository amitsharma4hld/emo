import { Body, Controller, HttpCode, Post, UseGuards } from '@nestjs/common';
import { z } from 'zod';
import { CurrentUser } from '../auth/current-user';
import { FirebaseAuthGuard } from '../auth/firebase-auth.guard';
import type { VerifiedIdentity } from '../auth/firebase-verifier';
import { ZodValidationPipe } from '../common/zod-validation.pipe';
import type { MeResponse } from '../users/users.service';
import { SubscriptionsService } from './subscriptions.service';

const verifySchema = z.object({ purchaseToken: z.string().min(1).max(4096) }).strict();

@Controller('v1/subscriptions')
@UseGuards(FirebaseAuthGuard)
export class SubscriptionsController {
  constructor(private readonly subscriptions: SubscriptionsService) {}

  @Post('verify')
  @HttpCode(200)
  verify(@CurrentUser() user: VerifiedIdentity, @Body(new ZodValidationPipe(verifySchema)) body: z.infer<typeof verifySchema>): Promise<MeResponse> {
    return this.subscriptions.verify(user.uid, body.purchaseToken);
  }
}
