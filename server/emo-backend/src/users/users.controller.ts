import { Body, Controller, Delete, HttpCode, Patch, Post, Put, UseGuards } from '@nestjs/common';
import { z } from 'zod';
import { CurrentUser } from '../auth/current-user';
import { FirebaseAuthGuard } from '../auth/firebase-auth.guard';
import type { VerifiedIdentity } from '../auth/firebase-verifier';
import { ZodValidationPipe } from '../common/zod-validation.pipe';
import { type MeResponse, UsersService } from './users.service';

const profileSchema = z
  .object({
    preferredName: z.string().trim().min(1).max(60).nullable().optional(),
    addressForm: z.enum(['masculine', 'feminine', 'neutral']).optional(),
    language: z.enum(['hindi', 'hinglish', 'english']).nullable().optional(),
  })
  .strict();

/** State and city text only. Coordinates are rejected by .strict(): the server never learns where the car is. */
const regionSchema = z.object({ state: z.string().trim().min(1).max(100), city: z.string().trim().min(1).max(100) }).strict();

const deviceSchema = z.object({ fcmToken: z.string().min(1).max(4096), appVersion: z.string().trim().min(1).max(40) }).strict();
const forgetDeviceSchema = z.object({ fcmToken: z.string().min(1).max(4096) }).strict();

@Controller('v1/me')
@UseGuards(FirebaseAuthGuard)
export class UsersController {
  constructor(private readonly users: UsersService) {}

  @Post()
  @HttpCode(200)
  signIn(@CurrentUser() user: VerifiedIdentity): Promise<MeResponse> {
    return this.users.signIn(user);
  }

  @Patch()
  profile(@CurrentUser() user: VerifiedIdentity, @Body(new ZodValidationPipe(profileSchema)) body: z.infer<typeof profileSchema>): Promise<MeResponse> {
    return this.users.profile(user.uid, body);
  }

  @Put('region')
  @HttpCode(204)
  async region(@CurrentUser() user: VerifiedIdentity, @Body(new ZodValidationPipe(regionSchema)) body: z.infer<typeof regionSchema>): Promise<void> {
    await this.users.setRegion(user.uid, body);
  }

  @Put('device')
  @HttpCode(204)
  async device(@CurrentUser() user: VerifiedIdentity, @Body(new ZodValidationPipe(deviceSchema)) body: z.infer<typeof deviceSchema>): Promise<void> {
    await this.users.registerDevice(user.uid, body);
  }

  /** Sign-out: this phone stops receiving pushes for the account. Allowed while suspended; unknown tokens are fine. */
  @Delete('device')
  @HttpCode(204)
  async forgetDevice(@CurrentUser() user: VerifiedIdentity, @Body(new ZodValidationPipe(forgetDeviceSchema)) body: z.infer<typeof forgetDeviceSchema>): Promise<void> {
    await this.users.forgetDevice(user.uid, body.fcmToken);
  }

  @Delete()
  @HttpCode(204)
  async remove(@CurrentUser() user: VerifiedIdentity): Promise<void> {
    await this.users.deleteAccount(user.uid);
  }
}
