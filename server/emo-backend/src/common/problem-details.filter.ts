import { ArgumentsHost, Catch, ExceptionFilter, HttpException, HttpStatus, Logger } from '@nestjs/common';
import type { FastifyReply, FastifyRequest } from 'fastify';
import { AppError } from './errors';

/** Every error leaves the API as RFC 7807 problem details with a stable `code`. No stack traces or internals leak. */
@Catch()
export class ProblemDetailsFilter implements ExceptionFilter {
  private readonly logger = new Logger('Error');

  catch(exception: unknown, host: ArgumentsHost): void {
    const ctx = host.switchToHttp();
    const reply = ctx.getResponse<FastifyReply>();
    const request = ctx.getRequest<FastifyRequest>();

    let status = HttpStatus.INTERNAL_SERVER_ERROR;
    let code = 'INTERNAL_ERROR';
    let detail = 'Something went wrong on our side.';
    let extra: Record<string, unknown> = {};

    if (exception instanceof AppError) {
      status = exception.status;
      code = exception.code;
      detail = exception.message;
      extra = exception.extra;
    } else if (exception instanceof HttpException) {
      status = exception.getStatus();
      code = status === HttpStatus.NOT_FOUND ? 'NOT_FOUND' : `HTTP_${status}`;
      detail = exception.message;
    } else {
      this.logger.error(`Unhandled error on ${request.id}: ${exception instanceof Error ? exception.stack : String(exception)}`);
    }

    void reply
      .status(status)
      .header('content-type', 'application/problem+json')
      .send({ type: `https://errors.emo.app/${code.toLowerCase()}`, title: code, status, code, detail, requestId: String(request.id ?? ''), ...extra });
  }
}
