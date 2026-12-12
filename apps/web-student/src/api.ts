import { parse, parseNumberAndBigInt, stringify } from "lossless-json";

export { stringify as formatJson };

export function parseJson(text: string) {
  return parse(text, null, value => {
    const exact = parseNumberAndBigInt(value);
    const numeric = Number(exact);
    return typeof exact === "bigint" && Number.isSafeInteger(numeric) ? numeric : exact;
  });
}

export class RequestError extends Error {
  readonly status: number;
  readonly code: string;
  readonly traceId: string;
  readonly data?: unknown;

  constructor(status: number, code: string, message: string, traceId = "", data?: unknown) {
    super(message);
    this.status = status;
    this.code = code;
    this.traceId = traceId;
    this.data = data;
  }
}

interface Envelope<T> { code: string; data: T; message: string; traceId: string }
export interface RequestOptions extends Omit<RequestInit, "body"> { body?: unknown }

export async function request<T>(path: string, options: RequestOptions = {}, token?: string) {
  const { body, ...init } = options;
  const headers = new Headers(init.headers);
  if (body !== undefined) headers.set("Content-Type", "application/json");
  if (token) headers.set("Authorization", "Bearer " + token);
  let response: Response;
  let raw: string;
  try {
    response = await fetch(path, { ...init, headers, body: body === undefined ? undefined : stringify(body),
      signal: init.signal ?? AbortSignal.timeout(15000) });
    raw = await response.text();
  } catch {
    throw new RequestError(0, "NETWORK", "连接中断或请求超时。可以重试原请求。");
  }
  let envelope: Envelope<T> | undefined;
  try {
    envelope = parseJson(raw) as Envelope<T>;
  } catch {
    // Gateways can reply without a JSON envelope.
  }
  const traceId = envelope?.traceId || response.headers.get("X-Trace-Id") || "";
  if (!response.ok || envelope?.code !== "OK") {
    const fallback = response.status === 429 ? "请求过于频繁，请稍后重试。" :
      response.status === 503 ? "服务暂不可用，请稍后重试。" : `请求失败（HTTP ${response.status}）`;
    throw new RequestError(response.status, envelope?.code ?? "HTTP_ERROR", envelope?.message || fallback, traceId, envelope?.data);
  }
  return { data: envelope.data, traceId };
}

export function errorMessage(error: unknown): string {
  if (!(error instanceof RequestError)) return error instanceof Error ? error.message : "操作失败";
  return error.traceId ? `${error.message}（追踪号 ${error.traceId}）` : error.message;
}
