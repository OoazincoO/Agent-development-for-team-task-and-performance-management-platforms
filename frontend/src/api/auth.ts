import { request } from './http';
import type { CaptchaResult, LoginResult, PublicUser } from './types';

export interface LoginInput {
  tenantCode: string;
  email: string;
  password: string;
  captchaId?: string;
  captchaCode?: string;
  otp?: string;
}

export function loginRequest(input: LoginInput): Promise<LoginResult> {
  return request<LoginResult>('/auth/login', {
    method: 'POST',
    body: input,
    auth: false,
    retryOnUnauthorized: false,
  });
}

export function refreshRequest(): Promise<LoginResult> {
  return request<LoginResult>('/auth/refresh', {
    method: 'POST',
    auth: false,
    csrf: true,
    retryOnUnauthorized: false,
  });
}

export function logoutRequest(): Promise<void> {
  return request<void>('/auth/logout', {
    method: 'POST',
    auth: false,
    csrf: true,
    retryOnUnauthorized: false,
  });
}

export function fetchCaptcha(): Promise<CaptchaResult> {
  return request<CaptchaResult>('/auth/captcha', {
    auth: false,
    retryOnUnauthorized: false,
  });
}

export function fetchMe(): Promise<PublicUser> {
  return request<PublicUser>('/auth/me');
}
