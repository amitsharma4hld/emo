import { Module } from '@nestjs/common';
import { FirebaseAuthGuard } from '../auth/firebase-auth.guard';
import { UsersModule } from '../users/users.module';
import { SyncController } from './sync.controller';
import { SyncService } from './sync.service';

@Module({
  imports: [UsersModule],
  controllers: [SyncController],
  providers: [SyncService, FirebaseAuthGuard],
})
export class SyncModule {}
