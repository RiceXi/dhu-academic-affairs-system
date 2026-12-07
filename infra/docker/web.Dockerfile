# syntax=docker/dockerfile:1.7

FROM node:24-alpine AS build
WORKDIR /workspace

RUN npm install --global pnpm@11.25.0

COPY package.json pnpm-lock.yaml pnpm-workspace.yaml ./
COPY apps/web-admin/package.json apps/web-admin/package.json
COPY apps/web-student/package.json apps/web-student/package.json

RUN pnpm install --frozen-lockfile

COPY apps apps

RUN pnpm --filter @dhu/web-admin exec vue-tsc --noEmit \
    && pnpm --filter @dhu/web-admin exec vite build --base=/admin/ \
    && pnpm --filter @dhu/web-student exec vue-tsc --noEmit \
    && pnpm --filter @dhu/web-student exec vite build

FROM nginx:1.27-alpine

RUN apk add --no-cache curl

COPY infra/nginx/nginx.conf /etc/nginx/nginx.conf
COPY --from=build /workspace/apps/web-student/dist /usr/share/nginx/html
COPY --from=build /workspace/apps/web-admin/dist /usr/share/nginx/html/admin

EXPOSE 8080
