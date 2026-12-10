import { ArgumentsHost, Catch, ExceptionFilter, HttpException, HttpStatus, Logger } from '@nestjs/common';
import type { FastifyReply, FastifyRequest } from 'fastify';
import { AppError } from './errors';

interface FastifyClientError extends Error {
  statusCode: number;
  code?: string;
}

function isFastifyClientError(e: unknown): e is FastifyClientError {
  const status = (e as { statusCode?: unknown } | null)?.statusCode;
  return e instanceof Error && typeof status === 'number' && status >= 400 && status < 500;
}

function knownClientCode(status: number, e: Error & { code?: string }): string | undefined {
  if (status === 413) return 'PAYLOAD_TOO_LARGE';
  if (status === 415) return 'UNSUPPORTED_MEDIA_TYPE';
  if (status === 400 && (e.code === 'FST_ERR_CTP_INVALID_JSON_BODY' || e instanceof SyntaxError || /json/i.test(e.message))) return 'INVALID_JSON';
  return undefined;
}

function fastifyErrorCode(e: FastifyClientError): string {
  return knownClientCode(e.statusCode, e) ?? `HTTP_${e.statusCode}`;
}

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
      code = status === HttpStatus.NOT_FOUND ? 'NOT_FOUND' : knownClientCode(status, exception) ?? `HTTP_${status}`;
      detail = exception.message;
    } else if (isFastifyClientError(exception)) {
      // Raised by Fastify itself (bad JSON, oversize body, wrong media type): a client error, not a bug.
      status = exception.statusCode;
      code = fastifyErrorCode(exception);
      detail = status === HttpStatus.PAYLOAD_TOO_LARGE ? 'Request body is too large.' : 'The request could not be processed.';
    } else {
      this.logger.error(`Unhandled error on ${request.id}: ${exception instanceof Error ? exception.stack : String(exception)}`);
    }

    void reply
      .status(status)
      .header('content-type', 'application/problem+json')
      .send({ type: `https://errors.emo.app/${code.toLowerCase()}`, title: code, status, code, detail, requestId: String(request.id ?? ''), ...extra });
  }
}
