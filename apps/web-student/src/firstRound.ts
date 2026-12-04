import { parse, parseNumberAndBigInt } from "lossless-json";

export interface Session {
  accessToken: string;
  refreshToken: string;
  username: string;
  canSubmit: boolean;
}

export interface Receipt {
  roundId: string;
  teachingClassId: string;
  ruleVersion: string;
  submittedAt: string;
  traceId: string;
}

interface Envelope {
  code?: string;
  message?: string;
  traceId?: string;
  data?: any;
}

const errorHints: Record<string, string> = {
  COMMON_400: "请核对轮次编号和教学班编号。",
  AUTH_401: "请重新登录后再提交。",
  AUTH_403: "当前账号没有学生选课权限。",
  COMMON_404: "请核对最新轮次和教学班编号。",
  ENROLLMENT_ROUND_CLOSED: "请确认轮次开放时间。",
  ENROLLMENT_INELIGIBLE: "请检查本轮选课资格。",
  ENROLLMENT_ACADEMIC_DATA_UNAVAILABLE: "已保留选择，可稍后重试。",
  COMMON_500: "结果尚未确认，可使用相同编号重试。"
};

export class ApiError extends Error {
  readonly code: string;
  readonly traceId: string;
  readonly status: number;

  constructor(code: string, status: number, message: string, traceId = "") {
    super([message, errorHints[code]].filter(Boolean).join(" "));
    this.code = code;
    this.status = status;
    this.traceId = traceId;
  }
}

export function validId(value: string): boolean {
  return /^[1-9][0-9]{0,18}$/.test(value) && BigInt(value) <= 9223372036854775807n;
}

function integerString(value: unknown): string {
  if (typeof value === "bigint") return value.toString();
  if (typeof value === "number" && Number.isSafeInteger(value)) return String(value);
  throw new Error("回执编号格式异常");
}

async function post(path: string, body: string, token?: string) {
  let response: Response;
  let raw: string;
  try {
    response = await fetch(path, {
      method: "POST",
      headers: { "Content-Type": "application/json", ...(token ? { Authorization: "Bearer " + token } : {}) },
      body,
      signal: AbortSignal.timeout(15000)
    });
    raw = await response.text();
  } catch {
    throw new ApiError("NETWORK", 0, "服务连接中断或超时，请检查连接后重试。");
  }
  let envelope: Envelope | undefined;
  try {
    envelope = parse(raw, null, parseNumberAndBigInt) as Envelope;
  } catch {
    // Gateways may send an empty body or HTML. Preserve HTTP status and trace below.
  }
  const trace = envelope?.traceId || response.headers.get("X-Trace-Id") || "";
  if (!response.ok || envelope?.code !== "OK") {
    throw new ApiError(envelope?.code ?? "INVALID_RESPONSE", response.status,
      envelope?.message || (response.ok ? "服务响应异常，请重试。" : `请求失败（HTTP ${response.status}）。`), trace);
  }
  return { data: envelope.data, trace };
}

export async function signIn(username: string, password: string): Promise<Session> {
  const { data } = await post("/api/v1/auth/login", JSON.stringify({ username, password }));
  if (!data?.accessToken || !data.refreshToken || !data.user?.username || !Array.isArray(data.user.authorities)) {
    throw new Error("登录响应不完整，请重新登录。");
  }
  return {
    accessToken: data.accessToken, refreshToken: data.refreshToken, username: data.user.username,
    canSubmit: ["ROLE_STUDENT", "enrollment:write"].every(role => data.user.authorities.includes(role))
  };
}

export async function signOut(refreshToken: string) {
  await post("/api/v1/auth/logout", JSON.stringify({ refreshToken }));
}

export async function submitIntent(token: string, roundId: string, teachingClassId: string): Promise<Receipt> {
  if (!validId(roundId) || !validId(teachingClassId)) throw new Error("请输入有效的正整数编号。");
  // Both literals are validated decimal digits. JSON.stringify(Number(...)) would lose int64 precision.
  const body = `{"roundId":${roundId},"teachingClassId":${teachingClassId}}`;
  const { data, trace } = await post("/api/v1/enrollment/intents", body, token);
  let receiptRound: string;
  let receiptClass: string;
  let ruleVersion: string;
  try {
    receiptRound = integerString(data?.roundId);
    receiptClass = integerString(data?.teachingClassId);
    ruleVersion = integerString(data?.ruleVersion);
  } catch {
    throw new ApiError("INVALID_RECEIPT", 200, "回执未能核实，请使用相同编号重试。", trace);
  }
  if (data?.status !== "SUBMITTED" || receiptRound !== roundId || receiptClass !== teachingClassId ||
      !validId(ruleVersion) || !trace || typeof data.submittedAt !== "string" ||
      !Number.isFinite(Date.parse(data.submittedAt))) {
    throw new ApiError("INVALID_RECEIPT", 200, "回执未能核实，请使用相同编号重试。", trace);
  }
  return { roundId, teachingClassId, ruleVersion, submittedAt: data.submittedAt, traceId: trace };
}
