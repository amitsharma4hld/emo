import { Module } from '@nestjs/common';
import { FirebaseAuthGuard } from '../auth/firebase-auth.guard';
import { UsersModule } from '../users/users.module';
import { RtdnController } from './rtdn.controller';
import { SubscriptionsController } from './subscriptions.controller';
import { SubscriptionsService } from './subscriptions.service';

@Module({
  imports: [UsersModule],
  controllers: [SubscriptionsController, RtdnController],
  providers: [SubscriptionsService, FirebaseAuthGuard],
})
export class PlayModule {}
