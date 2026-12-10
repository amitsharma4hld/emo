import { Module } from '@nestjs/common';
import { PlansModule } from '../plans/plans.module';
import { InternalController } from './internal.controller';
import { InternalSecretGuard } from './internal-secret.guard';

@Module({
  imports: [PlansModule],
  controllers: [InternalController],
  providers: [InternalSecretGuard],
})
export class InternalModule {}
