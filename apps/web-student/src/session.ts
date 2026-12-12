import { ref } from "vue";
import { defineStore } from "pinia";
import { request, RequestError } from "./api";
import type { RequestOptions } from "./api";

interface Login {
  accessToken: string;
  refreshToken: string;
  user: { username: string; displayName: string; authorities: string[] };
}

export const useSession = defineStore("session", () => {
  const user = ref<Login["user"]>();
  let credentials: Login | undefined;
  let generation = 0;
  let refreshing: Promise<Login> | undefined;

  function clear() {
    generation++;
    credentials = undefined;
    user.value = undefined;
    refreshing = undefined;
  }

  function adopt(data: Login) {
    if (!data?.accessToken || !data.refreshToken || !Array.isArray(data.user?.authorities)) {
      throw new Error("会话响应不完整");
    }
    credentials = data;
    user.value = data.user;
    return data;
  }

  async function login(username: string, password: string) {
    clear();
    const current = generation;
    const { data } = await request<Login>("/api/v1/auth/login", { method: "POST", body: { username, password } });
    if (generation === current) adopt(data);
  }

  function refresh(previous: Login) {
    if (credentials && previous !== credentials) return Promise.resolve(credentials);
    if (refreshing) return refreshing;
    const current = generation;
    refreshing = request<Login>("/api/v1/auth/refresh", { method: "POST", body: { refreshToken: previous.refreshToken } })
      .then(({ data }) => {
        if (generation === current) adopt(data);
        return data;
      })
      .catch(error => {
        if (generation === current && error instanceof RequestError && error.status === 401) clear();
        throw error;
      })
      .finally(() => {
        if (generation === current) refreshing = undefined;
      });
    return refreshing;
  }

  async function api<T>(path: string, options?: RequestOptions) {
    const previous = credentials;
    if (!previous) throw new RequestError(401, "AUTH_401", "请登录");
    const current = generation;
    try {
      return await request<T>(path, options, previous.accessToken);
    } catch (error) {
      if (!(error instanceof RequestError) || error.status !== 401 || current !== generation) throw error;
      const next = await refresh(previous);
      if (generation !== current) throw new Error("会话已切换");
      try {
        return await request<T>(path, options, next.accessToken);
      } catch (retryError) {
        if (generation === current && retryError instanceof RequestError && retryError.status === 401) clear();
        throw retryError;
      }
    }
  }

  async function logout() {
    const pending = refreshing;
    const previous = credentials;
    clear();
    if (!previous) return;
    const rotated = await pending?.catch(() => undefined);
    await request("/api/v1/auth/logout", {
      method: "POST", body: { refreshToken: rotated?.refreshToken ?? previous.refreshToken }
    });
  }

  function has(...authorities: string[]) {
    return authorities.every(authority => user.value?.authorities.includes(authority));
  }

  return { user, has, api, login, logout };
});
