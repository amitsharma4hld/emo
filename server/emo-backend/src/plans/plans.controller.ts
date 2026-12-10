import { Controller, Get } from '@nestjs/common';
import type { PlanName } from './effective-plan';
import { type PlanLimits, PlanLimitsService } from './plan-limits.service';

@Controller('v1/plan-limits')
export class PlansController {
  constructor(private readonly limits: PlanLimitsService) {}

  /** Public: the app and the proxy fetch it unauthenticated. */
  @Get()
  all(): Promise<Record<PlanName, PlanLimits>> {
    return this.limits.all();
  }
}
