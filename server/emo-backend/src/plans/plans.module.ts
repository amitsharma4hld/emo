import { Module } from '@nestjs/common';
import { EffectivePlanService } from './effective-plan.service';
import { PlanLimitsService } from './plan-limits.service';
import { PlansController } from './plans.controller';

@Module({
  controllers: [PlansController],
  providers: [PlanLimitsService, EffectivePlanService],
  exports: [PlanLimitsService, EffectivePlanService],
})
export class PlansModule {}
