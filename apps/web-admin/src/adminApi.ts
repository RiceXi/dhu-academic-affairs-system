import { parse, parseNumberAndBigInt, stringify } from "lossless-json";

export type Id = number | bigint;
export type AdminRequest = <T>(url: string, options?: RequestInit) => Promise<T>;
export interface Page<T> { items: T[]; total: number | bigint; page: number; size: number }
export const academic = "/api/v1/admin/academic";

export class AdminError extends Error {
  constructor(readonly status: number, message: string, readonly data: unknown) { super(message); }
}
export const readJson = (text: string) => parse(text, null, parseNumberAndBigInt);
export const formatJson = (data: unknown) => stringify(data, null, 2) ?? "";
export const json = (method: string, data: unknown): RequestInit => ({ method, body: stringify(data) });

export function integer(text: string, allowZero = false): bigint {
  if (!/^(0|[1-9][0-9]{0,18})$/.test(text)) throw new Error("请输入有效的整数编号或版本。");
  const value = BigInt(text);
  if ((!allowZero && value === 0n) || value > 9223372036854775807n) throw new Error("编号或版本超出允许范围。");
  return value;
}
export function splitCodes(text: string) {
  return [...new Set(text.trim().split(/[\s,，]+/).filter(Boolean))];
}
