import { HttpStatus } from '@nestjs/common';

/** Application error with a stable machine-readable `code`; clients branch on `code`, never on the message. */
export class AppError extends Error {
  constructor(
    public readonly status: HttpStatus,
    public readonly code: string,
    message: string,
    public readonly extra: Record<string, unknown> = {},
  ) {
    super(message);
  }
}

export const Errors = {
  validation: (detail: string, issues: unknown) =>
    new AppError(HttpStatus.BAD_REQUEST, 'VALIDATION_FAILED', detail, { issues }),
  unauthorized: (code = 'UNAUTHORIZED', message = 'Sign in again to continue.') =>
    new AppError(HttpStatus.UNAUTHORIZED, code, message),
  forbidden: (code: string, message: string) => new AppError(HttpStatus.FORBIDDEN, code, message),
  notFound: (code = 'NOT_FOUND', message = 'Not found.') => new AppError(HttpStatus.NOT_FOUND, code, message),
  conflict: (code: string, message: string) => new AppError(HttpStatus.CONFLICT, code, message),
};
